# Performance keys (hosted push)

Select each optional optimization explicitly in APP. The A-241 names below
also cover settings still exposed through JVM properties and names awaiting
APP wiring. The **Status** column identifies the interface available today.
A JVM property is the current interface wherever the `-D` name is shown.
Runtime entries refer to QService. Branch-only generation requires the
corresponding hosted runtime.

Byte identity for **generated Java** refers to the generator with the setting
off or omitted. Byte identity for **replies**, round records or snapshots
refers to running the same commands in the same acceptance order. The tables
state which comparison was reported and where a setting narrows accepted input.

## Matcher and reports

| Key | Values and default | Effect | Preconditions and when to use | Semantics | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.quantum.transferMode` | `onePass` is the only mode | Applies debits immediately with precision and bound checks, settles shared credits before results, and writes matcher-owned credits immediately for reconcile. Rollback reverses applied debits newest first. | All current hosted atomic transfers. A debit cannot spend a deferred credit from its own update. | Rollback restores state. Injected debit failures produced byte-identical snapshots. The former pending mode has been removed, so an off comparison is unavailable. | Merged in QService `main`. Fixed runtime behavior, APP key pending. |
| `hosted.quantum.casFastPath` | Proposed `true` or `false`. Runtime uses it when eligible. | Uses low-word compare-and-set without taking the row guard, while still checking the guard and applying precision and bound checks. | For split high/low fields when the high word needs no carry or borrow. Other updates use the guarded path. | Preserves the checked transfer result. No off-mode byte comparison is available. | Merged in QService `main`. Automatic runtime path, APP key pending. |
| `hosted.book.relocateItems` | `true` (default) or `false` | Clones caller-built book items on the matcher at activation. | Use for matcher-local placement when each item stays private until activation. | Changes object placement only. Committed values and replies follow the same path. | Merged in QService `main` as `-Dspp.push.relocateItems`. |
| `hosted.round.sortKeys` | Proposed `flat` or `objects`. Runtime uses flat keys for the built-in sort. | Copies ticket, acceptance time and acceptance number to primitive arrays for sorting. | Applies to the built-in round ordering. | Preserves stable acceptance ordering within ticket boundaries. No off-mode byte comparison is available. | Merged in QService `main`. APP selector pending. |
| `hosted.arrays.reuseCleared` | Proposed `true` or `false`. Runtime reuses eligible arrays. | Keeps arrays emptied by a committed `clear()` for a later command on the same owner. | For repeatedly cleared arrays that have no aliases. Arrays assigned by value are excluded. | Preserves the logical clear, array contents and rollback behavior. No off-mode byte comparison is available. | Merged in QService `main`. APP selector pending. |
| `hosted.arrays.eqIndex` | Proposed `openAddressing`. Other values are unspecified. Runtime uses open addressing for eligible lookups. | Uses an open-addressing equality index on typed arrays. | Applies to typed array equality lookups. | Returns the first live entry for a key. No off-mode byte comparison is available. | Merged in QService `main`. APP selector pending. |
| `hosted.reports.async` | `false` (default) or `true` | Commits on the matcher and moves encoding and reply completion to a report thread. That thread completes orders in round order, then calls the round listener. | Use to move encoding off the matcher when report rows are fresh per order and immutable after commit. Callbacks must support the report thread. | Sync and async runs produced byte-identical replies, round records and snapshots. | Merged in QService `main` as `-Dspp.push.asyncReports`. |
| `hosted.reports.chunk` | Positive integer, default `256` | Sets the number of orders per report-thread task. | Tune task granularity with async reports enabled. | Changes task boundaries while preserving encoding and completion order. | Merged in QService `main` as `-Dspp.push.reportChunk`. |

## Static book and reconcile

The APP declarations in this example select a static book with a starting
price band of `[50.00, 150.00)`.

```app
hosted.book.layout = static;
hosted.book.items = BookQueue.items;
hosted.book.band = 50.00 : 150.00;
hosted.book.tick = 0.01;
hosted.book.ringCapacity = 64;
hosted.book.cold = QueueItem.price;
```

For eligible inputs, the static and dynamic layouts are intended to preserve
logical order, committed state and reply bytes. The static-book prototype
produced byte-identical snapshots. Omitting the static layout on the book
branch was reported to produce byte-identical generated Java.

| Key | Values and default | Effect | Preconditions and when to use | Semantics | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.book.layout` | `dynamic` (default) or `static` | Uses a tick-indexed level array, a live-level bitmap and per-level rings with eight-word item slots. Generated reconcile loops read the slot words directly. | Use `static` for tick-aligned books with known initial geometry. Set `items`, `band` and `tick`. Stored amounts must fit their slot representation exactly. | Preserves price and item order on valid inputs. Off-tick prices raise `PUSH_STATIC_BOOK_OFF_TICK`. Inexact or overflowing amounts raise `DECIMAL_OVERFLOW`. | APP on Basic and QService `fix/a241-book`. |
| `hosted.book.items` | `Type.field`, unset by default | Selects the ordered, non-unique item array whose elements become slot rows. | Required for `static`. Use a `long` or compact-decimal item order key. Level arrays use a shared unique compact-decimal key. | Preserves the declared item and level ordering. | APP on Basic `fix/a241-book`. |
| `hosted.book.band` | `low : high`, unset by default | Sets the initial price-level directory bounds. | Required for `static`. Use increasing endpoints exact at the level-key scale, spanning a whole number of ticks. | On-grid prices beyond the initial band grow the directory. | APP on Basic `fix/a241-book`. |
| `hosted.book.tick` | Positive decimal, unset by default | Sets the spacing between level indices. | Required for `static`. Use the market's price increment, exact at the level-key scale. | Grid alignment is relative to the low endpoint. Off-grid prices are rejected. | APP on Basic `fix/a241-book`. |
| `hosted.book.ringCapacity` | Integer from `1` to `16777216`, default `64` | Sets initial slots per level, rounded up to a power of two. A full ring grows by copying. | Size for expected items per price level when using `static`. | Capacity affects allocation only. Growth preserves item order. | APP on Basic `fix/a241-book`. |
| `hosted.book.cold` | Comma-separated `Type.field` list, empty by default | Keeps named item fields on the stable row outside the slot words. | Use for existing fields of the configured item type that the matching loop seldom reads. | Reads retain the original field values. | APP on Basic `fix/a241-book`. |
| `hosted.reconcile.fresh` | `array` (default) or `single` | Replaces the unordered fresh-item array with one generated row field. Clear writes null and iteration visits at most one item. | Use `single` with the static book when there is exactly one eligible unordered array and at most one append between clears, such as one order per reconcile. | Preserves empty and singleton behavior. A second append before clear raises `PUSH_FRESH_NOT_SINGLE`. | APP on Basic `fix/a241-book`. |
| `hosted.book.handles` | `true` (default with a static book) or `false` | Uses per-owner integer handles for resident item undo and retirement. | Use with the static book. Handles are freed on committed retirement or append rollback. Restored items without handles use row-based bookkeeping. | Preserves rollback and retirement results. | QService `fix/a241-handles` as `-Dspp.push.book.handles`. |

The slot layout follows the declared field representations. Quantum words are
placed first, the order key occupies word 3, and enum and Boolean codes use
word 7. Other eligible fields are packed into the available words. Fields that do
not fit, text fields and references stay on the stable row. With `as long(P,S)`
storage, a quantum slot word holds the declared value at scale `S` directly.

## Decimal storage and typed transfers

| Key or declaration | Values and default | Effect | Preconditions and when to use | Semantics | Status |
| --- | --- | --- | --- | --- | --- |
| `decimal Type.field, … as long(P,S);` | Per-field declaration. Omit for the existing representation. `P = 19` selects the signed long range. | Stores each named field in one 64-bit word at scale `S`. Concurrent quantum moves between selected fields use word CAS. A uniform scale and a declared decimal default also let eligible expressions over word fields, compact fields, word locals and literals run in checked long arithmetic. | Use only if values and intermediates fit the selected range and scale. Scale and integer digits must fit the field declaration. A 64-bit/128-bit quantum transfer is a generation error. | Reported replay was byte-identical for representable values. Output retains its declared scale. Inexact or overflowing values raise `DECIMAL_OVERFLOW`. Omitting the declaration produced byte-identical default Java. | APP on Basic `feat/a241-word64` with QService `fix/a241-word64b`. |
| `hosted.atomic.typedTransfers` | `false` (default) or `true` | Emits typed 64-bit transfer code. It updates matcher-private item slots in place and uses a constant word handle for shared debits and deferred credit settlement. | Applies on the matching thread with atomic transfers enabled and no request-frame bound. Item slots must be matcher-private. Shared rows must be provisioned, with only 64-bit quantum fields. Other cases use the general path. | Preserves one-pass settlement, rollback and replies. Both typed-transfer keys off produced byte-identical Java. | APP on Basic and QService `fix/a241-xfer`. |
| `hosted.atomic.coalesceCredits` | `false` (default) or `true` | Combines repeated deferred credits to the same row and field when a match is found among the last eight typed credits. A combined entry settles with one CAS. | Requires `typedTransfers = true`. Use when a command repeatedly credits the same shared field. | Credits stay invisible until commit. Each credit is precision-checked and the sum is checked at settlement. Preserves committed state and replies. | APP on Basic and QService `fix/a241-xfer`. |
| `spp.hostedPush.entryCells` | Comma-separated `Type.field` list, empty by default | Generates signed per-caller debit and credit cells for selected clearing fields, folded by the matcher. | Use only for clearing fields that entry never reads and that no request frame bounds. | Preserves the folded balance and replies under those conditions. | Merged in Basic `main` as a generator JVM property. |

## Caller lanes and round processing

| Key | Values and default | Effect | Preconditions and when to use | Semantics | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.lanes.capacity` | `0` (off, default) or positive integer rounded up to a power of two | Preallocates a single-producer, single-consumer lane per caller thread and market. The caller publishes fixed-size records and references and the matcher drains them. | Use with `HostedPushExecutor.enter(Request, Completion)`. Capacity must cover staged batches when rounds are manual. A custom `roundOrder` uses the ordinary path. | A full lane asks for a round, spins and then parks without dropping orders. Acceptance order and completion replies are preserved. | QService `fix/a241-lanes` as `-Dspp.push.lanes.capacity`. |
| `hosted.lanes.record` | Eight comma-separated word specifications, then `;` and reference field names. See the default below. | Packs entry fields into lane words and references. The static-book round branch uses the item slot layout, with price in word 2. | The level and item order keys must map to record words, and acceptance inputs must equal their record words. Use the shipped layout for the matching item schema. The runtime validates the template per service and can verify each order with `-Dspp.push.lanes.check=true`. | Preserves entry values. Incompatible orders roll back and use the ordinary path. | QService `fix/a241-lanes` and `fix/a241-round` as `-Dspp.push.lanes.record`. |
| `hosted.calls.typed` | `false` (generator default) or `true`. Runtime defaults to enabled for units with typed lanes. | Emits integer dispatch and reuses caller-thread bind rows and item rows, passing bound participants directly to the lane. | Use with lanes for services whose round and results never read bind rows created at entry. The generator checks eligibility per service. | The generator with typed calls off produced byte-identical Java. Eligible typed calls preserve entry and completion behavior. | Basic `fix/a241-lanes` as `-Dspp.hostedPush.typedCalls`, with QService runtime `-Dspp.push.calls.typed`. |
| `hosted.lanes.round` | `true` (default) or `false` | Processes typed static-book lane records in place and merges lanes by acceptance time, acceptance number and ticket. Ordinary commands act as ticket boundaries. | Requires enabled lanes and generated lane round methods. Queued entered or failed commands, a custom `roundOrder` or a lane out of order trigger ordinary round processing. | Preserves round ordering, results and reply encoding. | Basic and QService `fix/a241-round`, selected at runtime with `-Dspp.push.lanes.round`. |

The default lane record packs the following fields.

```text
qty,claim,price,acceptNo,acceptTs,budget,makerRate|takerRate,side:1|tif:3;orderId,pay,receive
```

A word holds one 64-bit value, two 32-bit halves (`a|b`) or bit-width
specified enum codes (`x:n|y:m`). The static-book variant requires a cold
item price equal to the level key, the ring order key at word 3, entry item
codes confined to bits 0–7 of word 7, a constant entry improvement word,
at most three other cold fields, and the same bound book owner that entry
captured. The runtime uses bits 8–20 of word 7 for lane metadata.

## Experimental entries

| Key | Values and default | Effect | Preconditions and when to use | Semantics | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.book.staticLevels` | Off by default, prototype accepted `low:tick:count` | Direct level lookup by price tick. | Tick-aligned prices. Use `hosted.book.layout = static` on the book branch for the APP-controlled implementation. | The standalone prototype has no published off-mode byte guarantee. | Experimental, dropped. Prototype JVM property `-Dspp.push.staticLevels`. |
| `hosted.book.slotScale` | Prototype used fixed scale `10`. No configurable default. | Stored prototype slot amounts as 64-bit words and widened reads for scale-14 locals. | Prototype amounts had to be exact at scale 10. Use field representations to select scale on the book branch. | Inexact narrowing raises `DECIMAL_OVERFLOW`. | Experimental prototype detail, superseded by the generated slot layout. |
| `hosted.reports` | Proposed `tuples`, no default | Proposed primitive report tuples for async encoding. | No supported use. | No implementation or byte-identity guarantee. | Experimental, unimplemented. |
