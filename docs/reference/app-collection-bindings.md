# Collection bindings (APP)

Each S++ collection declaration, for example `BookQueue[] bids ordered by price unique;`, has a default implementation
(`com.servpp.calc.RingList`, an ordered FIFO ring). APP may bind a collection to another implementation class. The
business `.spp` is unchanged; results must be identical for valid input.

```app
bind MarketAccount.bids implementation "spp.lib.SteppedOrderedMap" { step: "0.01"; low: "50.00"; slots: "10000"; };
bind BookQueue.items    implementation "spp.lib.MonotonicFifoRing" { capacity: "64"; };
bind MarketAccount.fresh : ring;        // the default ring, spelled as before
```

- `implementation` is spelled like the PHY technical-service key. The class needs a public no-argument constructor and
  implements `spp.lib.SppCollection<E>`; the `{ key: "value"; }` block is passed, uninterpreted, to `configure(Map)`.
- For every bound collection the compiler generates `<package>.<domain>.collection.<Owner><Field>Collection`, an interface
  that extends `SppCollection<Element>` (ordered iteration, `findByKey`, `insertOrdered`, `removeIdentity`, `best`/`worst`,
  `checkpoint`, `copy`) and carries the binding. A hand-written class may implement it.
- Unbound collections generate nothing new: output is byte-identical to before.

## System library (`spp.lib`, module calc-engine)

| Class | Use | Parameters |
| --- | --- | --- |
| `MonotonicFifoRing` | order key only grows; every insert is an append; a lower key fails with `SPP_COLLECTION_NOT_MONOTONIC` | `capacity` (hint) |
| `SteppedOrderedMap` | unique decimal key; keys on the grid `low + n*step` are addressed directly, any other key goes to a sorted fallback; correct for any keys | `step`, `low`, `slots` (hints) |
| `LongColumnStore` | fixed-capacity columns of `long` fields; fails closed with `COLUMN_STORE_FULL` | constructor |

Each has property tests against the default ring (`appframe` `SppLibCollectionsTest`).

## Hosted lane: the static book from bindings

For the hosted push lane, a collection bound to a class with the capability `spp.lib.HotBookCapability.Ladder` (the ladder;
`spp.lib.SteppedOrderedMap` has it) whose elements hold a collection bound to a class with `spp.lib.HotBookCapability.Queue`
(the queue; `spp.lib.MonotonicFifoRing` has it) is stored as per-level rings of record words. The compiler selects by capability, never by class name, so a third-party class that
implements the marker (and is on the compiler classpath) gets the same path; a class the compiler cannot load has no hot-book capability. The storage is the general
library: `spp.lib.RecordLadder` (a grid-indexed directory of levels with a live-level bitmap and band growth) holding one
`spp.lib.RecordRing` per level (a FIFO of 8-word records with an object reference, an auxiliary long and optional cold
values per record, growth, and exact undo primitives). Neither class knows what the words mean; both are property-tested
against a `TreeMap` of `ArrayDeque` including rollback (`RecordLadderTest`, `RecordRingTest`). The geometry comes from the
bindings. There are no `hosted.book.*` keys in APP; an explicit one is a compile error.

| Binding parameter | Meaning |
| --- | --- |
| ladder `step`, `low`, `slots` | tick and band: the level grid is `low + n * step`, `slots` levels at first; a price outside the band grows it |
| queue `capacity` | initial slots per ring |
| queue `layoutCold`, `layoutColdArrays`, `layoutOrderIndex`, `layoutOrderIndexCapacity`, `layoutRingGrowth` | hints for the record layout (fields kept on the stable row, cold column positions, entry-side order index, ring growth mode). Object-based implementations ignore every `layoutXxx` parameter |

All bound ladders must share `step`, `low` and `slots`.

### Record mapping rule (general, type-based)

The record of a queue element has 8 words. Fields map to words by type, the same for any element type:
1. quantum fields first;
2. the queue's order key next;
3. small enums and booleans packed as codes in one word;
4. compact decimals (at most 9 digits) as int halves;
5. every other field in declaration order;
6. a field that does not fit, or is named in `layoutCold`, stays on the item's stable row.

Decimals use their 64-bit storage (`decimal ... as long(P,S)`). The rule never refers to a field or business name; `layoutCold`
is the only per-field hint and is an opaque parameter.

Columnar rows (`hosted.rows.*`) have no binding yet.

### Entry order (cross-caller round order)

The order in which entries from different callers are applied in one round is not configured anywhere. It is the
S++ declaration of the bound FIFO: `QueueItem[] items ordered by acceptNo`. The compiler maps that `ordered by` key
to the request input of the same name (generated unit method `laneAcceptNumber()`), and the host sorts a round by
that number, then by ticket. There is no accept-time key and no `hosted.lanes.*` field-name key. Lanes are a
static-book feature; a ring book takes the ordinary path.
