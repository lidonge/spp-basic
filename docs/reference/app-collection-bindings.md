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

For the hosted push lane, a collection bound to `spp.lib.SteppedOrderedMap` (the ladder) whose elements hold a collection
bound to `spp.lib.MonotonicFifoRing` (the queue) is stored as per-level rings of record words. The geometry comes from the
bindings, not from `hosted.book.*` keys:

| Binding parameter | Meaning |
| --- | --- |
| ladder `step`, `low`, `slots` | tick and band: `hosted.book.tick = step`, `hosted.book.band = low : low + step * slots` |
| queue `capacity` | initial slots per ring (`hosted.book.ringCapacity`) |
| queue `layoutCold`, `layoutColdArrays`, `layoutOrderIndex`, ... | hints for the record layout: `hosted.book.cold` etc. Object-based implementations ignore every `layoutXxx` parameter |

The generated unit is byte-identical to the one the `hosted.book.*` keys produced. An explicit `hosted.book.layout`,
`items`, `band`, `tick`, `ringCapacity` or `cold` key together with such bindings is an error. All bound ladders must share
`step`, `low` and `slots`.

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

The hosted lane still uses the QService ring runtime for this layout. Columnar rows (`hosted.rows.*`) have no binding yet.

### Entry order (cross-caller round order)

The order in which entries from different callers are applied in one round is not configured anywhere. It is the
S++ declaration of the bound FIFO: `QueueItem[] items ordered by acceptNo`. The compiler maps that `ordered by` key
to the request input of the same name (generated unit method `laneAcceptNumber()`), and the host sorts a round by
that number, then by ticket. There is no accept-time key and no `hosted.lanes.*` field-name key. Lanes are a
static-book feature; a ring book takes the ordinary path.
