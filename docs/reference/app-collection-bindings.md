# Collection and row bindings (APP)

APP selects the implementation for an S++ collection declaration such as `BookQueue[] bids ordered by price unique;`.
Ordinary generated Java copies an unbound list on update. The `: ring` binding selects `com.servpp.calc.RingList`.
The hosted push engine maintains its unbound collections on the command's rollback journal.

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
- Only fields with an explicit implementation class receive a generated collection interface.

## System library (`spp.lib`, module calc-engine)

| Class | Use | Parameters |
| --- | --- | --- |
| `MonotonicFifoRing` | order key only grows; every insert is an append; a lower key fails with `SPP_COLLECTION_NOT_MONOTONIC` | `capacity` (hint) |
| `SteppedOrderedMap` | unique decimal key; keys on the grid `low + n*step` are addressed directly, any other key goes to a sorted fallback; correct for any keys | `step`, `low`, `slots` (hints) |
| `LongColumnStore` | fixed-capacity 64-bit fields with reusable row positions (a `LongRowStore`) | `columns`, `capacity` for hosted rows (below) |

`SppLibCollectionsTest` checks the collection implementations against the default ring and the column store against a row model.

## General membership storage

Unbound collections in generated hosted rows reuse detached membership slots after commit. APP can explicitly select the same policy with `bind Type.field implementation "spp.lib.GeneralRing";` or disable reuse with `{ reuseSlots: "false"; }` on that binding. The library accepts arbitrary insertion order. After commit, the hosted array also trims retired trailing slots when no cursor has observed their positions. A cursor which still needs a member's final position keeps that slot. Rollback restores the original members and order. The ordinary Java implementation of this binding also supports identity lookup and ordered insertion.

Hosted unique-key collections build a primitive lookup index on their first exact lookup when all stored keys use the same word scale. The order of iteration still comes from the ring. A restored or mixed object-key collection uses its normal ordered lookup. Set `layoutKeyIndex: "false";` on the GeneralRing APP binding to disable the index.

## Hosted numeric order keys

`hosted.collection.wordKeys = true;` is the default for unbound hosted collections. The generated append passes an integer key, or a compact decimal with matching storage and declared scales, to the host as a scaled long. Null keys follow the ordinary object-key path. Quantum keys keep their declared read semantics. Set `hosted.collection.wordKeys = false;` to use object keys for unbound collections. Explicit ring and implementation bindings retain their own key encoding.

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

### Entry order (cross-caller round order)

The order in which entries from different callers are applied in one round is not configured anywhere. It is the
S++ declaration of the bound FIFO: `QueueItem[] items ordered by acceptNo`. The compiler maps that `ordered by` key
to the request input of the same name (generated unit method `laneAcceptNumber()`), and the host sorts a round by
that number, then by ticket. There is no accept-time key and no `hosted.lanes.*` field-name key. Lanes are a
static-book feature; a ring book takes the ordinary path.

## Hosted row bindings

```app
decimal Position.balance as long(19,10);
bind Position rows implementation "spp.lib.LongColumnStore" { columns: "balance"; capacity: "4096"; };
```

`bind Type rows implementation "cls" { key: "value"; };` binds the row store of a participant type. The grammar is the same
general form as a collection binding; the parameters are opaque to the compiler and go to the class's `configure(Map)`.
The class validates its own parameters and fails with a clear error (reported as `Row binding Type: ...`).

Omit the binding to store words directly on each row object. With the binding above, the hosted unit creates one store
for `Position` and keeps a position on each row.

The class contract is `spp.lib.LongRowStore`: a public no-argument constructor, `configure(Map)`, and `columns()`
(the unqualified row fields it stores) and `capacity()`, both valid after `configure`. The compiler instantiates and
configures the class at generation time to read those two answers, so the class must be on the compiler classpath.
Nothing in the compiler names a parameter. `spp.lib.LongColumnStore` takes `columns` (distinct, comma-separated fields)
and `capacity` (positive `int`); a missing, unknown or invalid parameter fails in its `configure`.

The compiler checks what only it can: each column is a scalar quantum decimal with explicit 64-bit storage, and the
static ladder slot type cannot also bind its rows.

The row holds a `char` position up to capacity 65536 and an `int` above that. A full store fails with
`PUSH_ROW_COLUMNS_FULL`. Unreachable rows release their positions through the hosted cleaner. A reused position starts
with every word absent.

Install the provider alongside the row-store API on the host. The class must be admitted by the host's bytecode policy.
The generated unit carries only the descriptor string `cls;key=value;...`; the host builds the store with `LongRowStore.create(descriptor)`. A key must not contain `;` or `=`, a value must not contain `;`. The unit gets a column handle for each field.
The host uses those handles for atomic transfers, rollback, snapshot and restore.

Existing APP files must replace `hosted.rows.layout`, `hosted.rows.columns` and
`hosted.rows.capacity` with one binding per type. For the former object layout,
remove the settings and omit the binding.
