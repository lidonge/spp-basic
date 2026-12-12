# Performance keys (hosted push)

**Rule.** Every optimisation of generated hosted-push code is an explicit,
documented APP key. The compiler applies nothing that is not selected here,
and it applies only what the business declarations already allow. With a key
omitted or set to its default, the generator output is byte-identical to the
output without the key.

This page lists every A-241 performance key: its effect, its preconditions and
its semantic guarantee. It reflects Basic `main` 8acf5691 plus the A-402 binding-hygiene branch, and QService `main`
85a5891b. Key names were checked against `HostedPushJava.java` and `App.g4` on
Basic `main`, and against the `spp.push.*` properties of the QService runtime.

## Status labels

| Label | Meaning |
| --- | --- |
| **APP (main)** | Parsed from APP by the Basic generator on `main`. An unknown key under the same prefix is a generation error. |
| **Property (main)** | Merged on `main`, but still selected with a JVM property. The APP key name is reserved. Wiring it into APP is open work under the rule above. |
| **Runtime (main)** | Fixed behaviour of the QService runtime on `main`. It needs no selection and has no off mode. |
| **Experimental** | Not part of the supported set. It may be on a branch only, or merged but not recommended. It may change or be removed. |

## Syntax

A hosted setting is one line in APP: `hosted.` followed by a dotted name, `=`,
a value and `;`. The value is the joined token text (`App.g4`, rule
`hostedSetting`).

```app
// 64-bit storage (declaration, not a hosted key)
decimal Position.balance, MarketAccount.cash as long(19,10);

// static book: bind the collections (see app-collection-bindings.md); there are no hosted.book.* keys
bind MarketAccount.bids implementation "spp.lib.SteppedOrderedMap" { step: "0.01"; low: "50.00"; slots: "10000"; };
bind MarketAccount.asks implementation "spp.lib.SteppedOrderedMap" { step: "0.01"; low: "50.00"; slots: "10000"; };
bind BookQueue.items implementation "spp.lib.MonotonicFifoRing" { capacity: "64"; layoutCold: "QueueItem.price"; layoutColdArrays: "true"; };
hosted.reconcile.fresh = single;

// columnar quantum rows and cold arrays
hosted.atomic.typedTransfers = true;
hosted.rows.layout = columnar;
hosted.rows.columns = Position.balance;
hosted.rows.capacity = Position : 1048576;

// report tuples
hosted.reports = tuples;

// rollback and lane records (A-241 hot2)
hosted.rollback = reverse;
hosted.lanes.fused = true;
```

The type and field names come from the OPEX exchange model and are examples
only.

## 64-bit decimal storage

| Declaration | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `decimal Type.field, … as long(P,S);` | Per field. Omitted: the declared (128-bit) representation. `P ≤ 18`, or `P = 19` for the full signed long range. | Stores each named field in one 64-bit word at scale `S`. Quantum moves between two selected fields use one word update per side (CAS under concurrent entry). Rows with selected quantum fields get constant `VarHandle` word accessors. When every operand is a 64-bit value at one scale, expressions run in checked `long` arithmetic. | `S` must not exceed the declared scale. Integer digits must not exceed the declared digits. A transfer between a 64-bit side and a wide side is a generation error. | The business declaration is unchanged. A value that needs more than `S` places or more than `P` digits raises `DECIMAL_OVERFLOW`. It is never rounded. Output is presented at the declared scale. Without the declaration the output is byte-identical. | APP (main) |

The 64-bit declaration is the base for most keys below. Columnar rows,
typed transfers and static-book slot words all need 64-bit quantum fields.

## Static book

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| (was `hosted.book.layout`) | Now set by the presence of the ladder and queue bindings. | `static`: the book items keep their hot fields in eight-word slots of per-level `long[]` rings. Levels form a per-tick array with a live-level bitmap. Reconcile loops walk the bitmap and read slot words through per-item locals, with no level-iterator objects and no accessor calls. | Needs `items`, `band` and `tick`. The levels must be the unique arrays of the level type, keyed by one compact decimal. Prices must lie on the tick grid. | Same price and time order, committed state and replies as `dynamic` for valid input. A price off the grid raises `PUSH_STATIC_BOOK_OFF_TICK`. A price outside the band grows the band. An amount that is not exact in its slot word raises `DECIMAL_OVERFLOW`. | APP (main) |
| (was `hosted.book.items`) | Now set by the binding of the item array (`bind BookQueue.items`). | Names the ordered, non-unique item array whose element type becomes slot rows. | The array has an order key and is not unique. | The declared item order is preserved. | APP (main) |
| (was `hosted.book.band`) | Now set by ladder `low`, `step`, `slots`. | Sets the initial level directory, in price units. | `low < high`, both exact at the level key scale, spanning a whole number of ticks. | Geometry only. Prices outside the band grow it. | APP (main) |
| (was `hosted.book.tick`) | Now set by ladder `step`. | Sets the spacing between levels. | Exact at the level key scale. | Prices off the grid are rejected, never rounded. | APP (main) |
| (was `hosted.book.ringCapacity`) | Now set by queue `capacity`. | Sets the initial slots per level ring, rounded up to a power of two. A full ring grows by copying. | — | Allocation only. Growth keeps item order. | APP (main) |
| (was `hosted.book.cold`) | Now set by queue `layoutCold`. | Keeps the listed item fields on the stable row instead of in slot words. Example: `QueueItem.price` equals the level price and is not read in the matching loop. | Fields of the item type. | Reads return the same values. | APP (main) |
| (was `hosted.book.coldArrays`) | Now set by queue `layoutColdArrays` (default false). | Keeps the column positions of the item's cold references to columnar rows (OPEX `QueueItem.pay` and `receive`) in a ring-parallel array. A typed fill then credits slot → position → column, with no row dereference. On the lane round path the runtime makes no stable row per order (a *lean item*). A stable row is made only for generic paths: a cancel lookup hit, a snapshot, or a write to a cold field. | Needs `hosted.book.layout = static`, `hosted.rows.layout = columnar` and `hosted.atomic.typedTransfers = true`. Lean items apply only to typed lane templates whose first other cold reference is the lean key. Per order, the key must be non-null and not a row; otherwise the order takes the ordinary path. Runtime off switch: `-Dspp.push.book.lean=false`. | Same committed state and replies. The undo journal works by ring and position and runs in reverse order, so positions stay valid on rollback. | APP (main) |
| (was `hosted.book.orderIndex`) | Now set by queue `layoutOrderIndex`. | `entry`: the caller (entry) thread resolves the static book item's cold String order key (OPEX `QueueItem.orderId`) to a dense int handle. Lean lane records and cancel requests carry the handle, and the matching thread addresses resident items by int (ring, position) instead of hashing the String key. **Default ON since A-389 when the book qualifies; `matcher` is the explicit opt-out.** A book without a String lean key silently keeps the matcher index; an explicit `entry` on such a book is rejected. Measured -144 ns/order at 200k and -503 ns/order at 1M (matcherRoundAlone, 1 caller, A-241 n1, 2x AMD EPYC 7571 (Zen 1, 2.2 GHz), load 50-88). | Static book with `hosted.book.coldArrays = true` and a String lean key. The cancel input must name the key field unambiguously. | Same committed state and replies (SHA-256 identical at 200k and 1M). Restored or ordinary resident rows, key writes, duplicates, shifted slots and rollback of a lean retirement fall back to the existing ordered lookup. | APP (main) |
| (was `hosted.book.orderIndexCapacity`) | Now set by queue `layoutOrderIndexCapacity`. | Bounds the distinct entry handles per executor, including staged cancels. Handles and key names stay allocated for the executor lifetime. | Only with `orderIndex = entry`. | Assignments above capacity use the ordinary lookup: same results. | APP (main) |
| (was `hosted.book.ringGrowth`) | Now set by queue `layoutRingGrowth`. | `bulk`: when a level ring doubles, the retained span of every ring-parallel array is copied with at most two bulk copies instead of slot by slot. | Static book. | Same item order and positions; stable rows rebind to the grown storage. | APP (main). **No measured gain** (A-241 n1: neutral within noise, also with `ringCapacity = 512`); leave off. |
| `hosted.reconcile.fresh` | `array` (default) or `single` | `single`: the unordered "fresh" item array (OPEX `MarketAccount.fresh`) becomes one hidden slot field on the owner row. Append places the item in the slot, clear writes null, and loops over it run at most once. | Static book. Exactly one unordered item array. At most one append between clears, such as one order per command with a clear on every reconcile. | Same empty and one-item behaviour. A second append before a clear raises `PUSH_FRESH_NOT_SINGLE`. | APP (main) |

**Slot layout (a generator rule, not a key).** Quantum words come first. The
ring order key is at word 3. Enum codes (with no unknown wire values) and
Boolean codes are in word 7, bits 0–7. Compact decimals of up to 9 digits are
paired as 32-bit halves. Other compact, 64-bit and long fields follow in
declaration order. Overflow fields, text and references stay cold. With
`as long(P,S)`, a slot word holds the value itself at scale `S`.

## Columnar quantum rows

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.rows.layout` | `object` (default) or `columnar` | `columnar`: each listed field lives in a preallocated `long[]` column per row type, and the row keeps only its position. Every access goes through the column: entry CAS, matcher debit and credit, bounds, snapshot and restore. The undo journal logs column moves as primitives (column, position, amount) with no row references. | Needs `columns` and `capacity`. `columns` or `capacity` without `columnar` is a generation error. | Same committed state, replies and snapshots. Positions of unreachable rows are reused. | APP (main) |
| `hosted.rows.columns` | `Type.field, …` | Selects the column fields. | Each field is a 64-bit quantum field (`decimal … as long`) and not a static-book slot field. | — | APP (main) |
| `hosted.rows.capacity` | `Type : n, …`, with `1 ≤ n ≤ 2147483647` | Sets the column length per row type. Positions are `char` when the capacity is at most 65536, otherwise `int`. | One entry for every type with a column, and no entry for a type without one. Capacity must cover the live rows of that type. | **Fails closed**: creating a row beyond capacity raises `PUSH_ROW_COLUMNS_FULL`. Columns never grow silently. | APP (main) |

## Reports

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.reports` | `rows` (default) or `tuples` | `tuples`: in the lane round of a typed static-book service, report rows (OPEX `MatchReport.fills`, `canceled` and `killed`) are written as fixed tuples into per-round buffers instead of rows in arrays. A tuple holds up to 4 decimal words and up to 2 strings. Report row locals are reused per create site. The report thread encodes the reply with the generated `laneEncode`. Outside the lane round, the generated code uses the row path. Runtime switch: `-Dspp.push.reports.tuples=false` forces rows. | Report element types have only `String` fields and 64-bit decimal words (at most 4 words and 2 strings), plain field names and a `laneReset`. Their locals are only created, written, read and appended to the result frame. The result frame arrays are read only by the results part. All of this is checked at generation. Otherwise the generator refuses with `PUSH_GROUP_CODEGEN_UNSUPPORTED`. | Reply bytes and snapshot SHA-256 are identical to `rows`: keys in canonical order, the same null and ABSENT skipping, and the same decimal text and precision check. | APP (main) |
| `hosted.reports.async` | `false` (default) or `true` | The matcher commits without encoding. A report thread encodes the same bytes from the committed outputs and completes orders in round order, then calls the round listener. | Report rows are fresh per order and never written after commit. Completion callbacks must accept the report thread. | Sync and async runs gave identical replies, round records and snapshots. | Property (main): `-Dspp.push.asyncReports` |
| `hosted.reports.chunk` | Positive integer, default `256` | Orders per report-thread task. | Async reports on. | Task boundaries only. Encoding and completion order are unchanged. | Property (main): `-Dspp.push.reportChunk` |

## Entry: lanes, typed calls and entry cells

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.lanes.capacity` | `0` (off, default) or a positive integer, rounded up to a power of two | Gives each caller thread a static single-producer, single-consumer lane per market: a preallocated ring of 64-byte records and a parallel reference ring. The caller writes a slot and releases the tail. The matcher drains the lane in acceptance order. Entry API: `HostedPushExecutor.enter(Request, Completion)`. `prepareLane()` preallocates outside timed code. | When rounds are manual, capacity must cover a staged batch. A custom `roundOrder` comparator uses the ordinary path. | A full lane spins, then parks and asks for a round. It never drops an order or allocates. Acceptance order and replies are preserved. | **Not an APP-file key.** QService runtime key (`QServiceKeys.HOSTED_LANES_CAPACITY`, `-Dspp.push.lanes.capacity`): a deployment sizing number. The Basic generator rejects every `hosted.lanes.*` in APP except `hosted.lanes.fused`. |
| `hosted.lanes.record` | Eight word specifications, then `;` and reference names. Default: `qty,claim,price,acceptNo,acceptTs,budget,makerRate\|takerRate,side:1\|tif:3;orderId,pay,receive` | Maps the book item to eight words. A plain name is one 64-bit word, `a\|b` is two 32-bit halves, and `x:n\|y:m` is enum codes in bits. With the static book, the lane record *is* the item slot, with the level price in word 2 and lane bits in word 7, bits 8–20. | The level key and the item order key must be record words, and acceptance inputs must equal their record words. Static book: at most 3 other cold fields, and the bound book owner equals the one captured at entry. Checked on the first entry per service. Per order with `-Dspp.push.lanes.check=true`. | An order that does not fit is rolled back and takes the ordinary path. Entry values are unchanged. | Property (main): `-Dspp.push.lanes.record` |
| `hosted.lanes.round` | `true` (default when lanes are on) or `false` | The round processes typed static-book lane records in place, with no staging or round sort. It merges lanes by (acceptTs, acceptNo, ticket), with ordinary commands as ticket boundaries. Callers note round order as they publish, so the round loop checks each lane in O(1). | Lanes on and a unit with generated lane rounds. Each lane in ticket and acceptance order. No entered or failed command waiting in the round queue. No `roundOrder` comparator. Otherwise the round sort runs. | Same round order, results and reply bytes. | **Not an APP-file key.** QService runtime key (`QServiceKeys.HOSTED_LANES_ROUND`, `-Dspp.push.lanes.round`). The Basic generator rejects it in APP. |
| `hosted.calls.typed` | `true` (default) or `false` | Generates `laneEntry` per service: int dispatch, bind rows reused per caller thread (`laneReset`), the entry part on a reused item, and bound participants passed straight to the lane slot. No `Object[]` arguments or carry. | Lanes on. The round part never reads bind rows created at entry. This is checked per service at generation, and an ineligible service gets no typed lane. | `false` is the explicit opt-out: byte-identical to the pre-A-389 generator output. On: same entry results and replies. | APP (main); default ON since A-389; the former generator property `spp.hostedPush.typedCalls` is removed. Runtime `-Dspp.push.calls.typed` is on by default when the unit has typed lanes. |
| `hosted.entry.cells` | `Type.field, …`. Default empty. | Debits and credits each selected clearing field through per-caller signed cells, which the matcher folds. The field is no longer one write point for every caller. | Only fields that no entry code reads and that no request frame bounds. | Same folded balance and replies under those conditions. Empty: byte-identical output. | APP (A-402). Replaces the generator property `-Dspp.hostedPush.entryCells`. Each item must be `Type.field`; another `hosted.entry.*` key is an error. A field-level binding was not chosen: it needs new APP grammar, while this is one list of existing field names with no behaviour of its own. |

**Typed lane entry (a generator rule, not a key).** A nullable integer input
that is copied whole into an integer slot word (OPEX `acceptNo`, `acceptTs`)
is read with `inputPresent` and `inputLong` into lane fields, with no boxed
`Long`. An absent value raises the same `NullPointerException` as before, and
the word is the same.

## Matcher thread

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.matcher.idle` | `spinThenPark` (default) or `spin` | `spin`: the market thread polls its task queue continuously and never parks (one busy core per active market). `spinThenPark`: spins 20000 times, then parks. The report thread always uses `spinThenPark`. | - | Scheduling only; same results. | APP (main). **No measured gain** single-thread (A-241 n1: +/-41 ns/order, within noise); leave off. |

## Rollback and lane records (A-241 hot2)

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.rollback` | `journal` (default) or `reverse` | `reverse`: on the typed matching path, a move of a matcher-private slot word (OPEX `QueueItem.qty`, `claim`, `improvement`) is written in place and the host keeps the move itself (`call.moved`: slot, signed amount), not the old word. A rollback applies the reverse transfer, newest first, in the same journal as the structural entries, so ring positions are the ones at logging. A move on the order slot that the same command appended keeps nothing: undoing the append removes the slot. Shared rows are unchanged: a debit is one CAS logged for re-credit, a credit is deferred. With `hosted.reports = tuples`, a report row local (created by the same command, type without retirement, tuple-checked) is written directly, with no host write call: a rollback drops the row, so there was nothing to record (for OPEX this also drops a header load of each fill's order id). | Needs `hosted.atomic.typedTransfers = true`; otherwise a generation error. Moves only (quantum fields change only by transfers); plain field writes keep their old value. | Owner rule 12-09: rollback = reverse transfers, one pass, debits first, no pending credits. A first move into a null word keeps the null (the reverse transfer alone would leave 0). A second slot append into a ring in the same command switches the fresh-slot rule off for the rest of that command. Same committed state, replies and rollback state as `journal`. `journal`: byte-identical generator output. | APP (main) |
| `hosted.lanes.fused` | `false` (default) or `true` | The round part of each typed lane service casts only the lane participants it reads: a participant read only in the unpublished-book branch (the ordinary path) is cast inside that branch. For OPEX this drops a cache miss per order on the trader's `Position` header. The unit reports `laneFused()`, and the host runs its fused lane-record path: per-service data resolved once, `laneResults` skipped for tuple services (a no-op there), the completion kept untyped until the report thread completes it (no header load on the matching thread), and command generations taken from one block reserved per round instead of one atomic increment per order. The round also reads one word of each cache line of the same lane's next record before it runs the current one, so the lane lines (written by the caller long before) load in parallel with the current record's work. | Typed lane rounds (`hosted.calls.typed`, lanes on). A unit without lane rounds is unchanged. | Same round order, results, replies and snapshots. Generations stay unique (the block comes from the shared counter). `false`: byte-identical generator output. | APP (main) |

## Concurrency control of APP-mapped tables (`concurrency`)

Default (owner decision A-370): every APP-mapped table carries a version column `spp_version` (`bigint not null default 0`,
created with the table). A write is one statement, `UPDATE ... SET ..., spp_version = spp_version + 1 WHERE key AND spp_version = ?`;
zero rows gives `PERSISTENCE_VERSION_CONFLICT` (or `PERSISTENCE_NOT_FOUND` when the row is gone). An upsert of an object that
was not read overwrites under the row lock without the version condition. The lock read no longer joins `spp_object_snapshot`
and no snapshot image is written for the row: a locked read-modify-write is lock read, versioned update, commit.

```app
tables entities {
    table CARD_ACCOUNT_MASTER(CardAccountUpdateRow) {
        concurrency: snapshot;          // optional; default is the version column
        primarykey(CardAccountUpdateRow.id);
    }
}
```

`concurrency: snapshot` keeps the previous behaviour for tables that other systems also write: the snapshot image in
`spp_object_snapshot` is compared with the row, so a write by any other system is detected even when it does not touch a
version column. Use it only for such tables; it costs 4 more statements per written row.

Targets: native (this key); Spring keeps its revision column `SPP_REVISION`; the TypeScript target uses `spp_version`
and, for `concurrency: snapshot` tables, PostgreSQL's own `xmin`, which every writer advances.

## Scenario path (`scenarioPath`)

`scenarioPath: straight;` at domain level (default `generic`, which is also the kill switch) generates a straight-line path for
declared LOCAL transactions of a scenario. A transaction qualifies when every step is a lock read of a typed APP table, a plain
calculate, or a versioned upsert of another object of such a table, optionally under `if`. The generator then emits per table a
typed helper (`<Entity>Straight`: read/lock, versioned upsert, copy/restore) and per calculate a `$sppStraight` method with the
business body only; the scenario runs: open one JDBC transaction, typed lock reads, business code, versioned writes, commit.
No per-call role binding, saga plan, snapshot copies or tracing spans. Tables qualify when they use the version column and all
columns are plain scalar facts (String, Long, Integer, Short, Boolean, BigDecimal, Double). Anything else, and a run inside an
enclosing transaction, with fault-injection or remote wrappers, runs the generic body of the same transaction. Same failure
codes, origin, outcome and rollback restore of the locked participants as the generic path.

### `scenarioPath: direct;` (direct scenario body)

`direct` includes everything `straight` does and adds a direct body for a whole scenario. The scenario qualifies when every
step is one of these:

- a check of the domain;
- a plain calculate of the domain;
- a key read of a typed APP table, in the domain, or served by another domain of the same deployment through a `Reference`
  (the provider domain must also be `direct`);
- an `if` or a serial block over such steps;
- a declared LOCAL transaction of inserts of typed tables and at most one fixed-amount quantum update (`bind` to the
  providing domain, with bounds of the call site).

The generator then emits a direct body at the head of the scenario method. It runs on one connection:

- The reads run in auto-commit, as the generic hydration reads do. A cross-domain read copies the listed facts to a provider
  view and back (enums by wire value), with the participant identity.
- Each transaction block is one JDBC transaction.
- The quantum update (`$sppDirect` in the provider) locks the positions of a participant in one statement, in the declared
  order. It opens absent positions at the value the participant holds, runs the transfer body, and checks the call-site
  bounds on the locked values in record order (the first violation is `QUANTUM_BOUND_REJECTED`). It writes the positions
  in one batch.
- Inserts are typed. A duplicate key is `PERSISTENCE_ALREADY_EXISTS`.
- At commit, conservation is checked and the journal is written in one batch (status `COMMITTED`).
- Participants get the provider's results only after the commit, so a rollback leaves them as they were.

The tables use the `straight` helpers and also map `Date` and plain enums (stored by wire value). Quantum facts of a read
row come from the quantum store, and an absent position reads as null.

The generic body runs instead when any of these holds:

- the scenario has a step of any other kind;
- an enclosing transaction or JDBC scope is active;
- a step is routed remote;
- a role performer is attached to a cross-domain participant;
- a service is wrapped by anything but the hydration and participant wrappers;
- reads, writes and quantum store do not share one data source, or the quantum store is not the local JDBC journal.

Tracing and tests do not turn the direct body off. With tracing on, the body records the same decisions, branches and key
reads (query steps) as the generic body, and the coverage probes of every step and of the called checks and calculates run
(`spp test` coverage of a `direct` domain equals the generic coverage); a quantum update shows as its provider's journal rows,
not as a transfer step. A cross-domain call that a native test fakes (`fake <domain>.<service> returns { ... }`) is served by
the fake inside the direct body: a faked read fills the provider view, a faked transfer list is applied to the provider views
inside the provider's own lock, record and settle steps. So `spp test` exercises the direct body of a `direct` domain.

Rows, journal, participants, outcomes and failure codes are the same as on the generic path. This is checked by a difftest of
`cardauth.authorize` on PostgreSQL that covers declines, failed checks, a failing insert after the hold, an opened position
and a bound rejection race. The only difference: the trace frames of a failure log name the scenario, not the provider
service. Off (`generic` or `straight`): byte-identical generator output.

### Planned: plain direct entry for straight scenarios (design note)

Not built. The remaining cost of a straight scenario is the generated entry wrapper (trace, business checks, participant
identity and snapshots, saga context, invocation scope). A guarded direct entry may skip a layer only under these rules:

- `BusinessChecks` semantics stay, inline: rejections still become responses, and LAST/OUTCOME are still reset.
- Trace, `ServiceInvocationScope` and `BusinessTraceContext` are skipped only when tracing is off.
- Saga context and saga log rows are skipped only when the scenario has no saga/compensate.
- Participant snapshots are skipped only when nothing reads them.
- Otherwise the existing wrapper runs, so the fallback is always the current behaviour.

## Runtime behaviour on main (no key)

| Behaviour | Effect | Semantic guarantee | Status |
| --- | --- | --- | --- |
| One-pass transfers | A debit is applied at once (CAS and bound check). A shared credit is deferred and settled before results. Rollback re-credits debits, newest first. | A debit never spends a credit of its own update. Rollback is reverse transfers, with no undo log of values and no pending credits. | Runtime (main) |
| Low-word CAS fast path | For high/low split fields, a low-word CAS without the row guard when there is no carry or borrow. | Same checked transfer result. | Runtime (main) |
| Relocated book items | The matcher clones the caller-built item at activation. Off: `-Dspp.push.relocateItems=false`. | Placement only. | Runtime (main) |
| Flat round sort keys, reuse of cleared arrays, open-addressing equality index | Primitive sort keys. An array emptied by `clear()` is reused. Typed array lookups use open addressing. | Stable acceptance order. Same logical clear and rollback. The first live entry for a key. | Runtime (main) |
| Lane round lifecycle | Round arrays are reused across rounds. Lane-round commands close lean. The level factory is built once. Settle runs once per order. | Same results. | Runtime (main) |

These behaviours predate the owner rule. Each still needs an APP key with an
off mode, or a statement that it is part of the language semantics.

## JDBC resource keys (PHY)

These keys belong to a JDBC resource in PHY (`config <key> = "<value>";` on the
backend or repository adapter). They change how connections are held, never
what a transaction reads or writes.

| Key | Values and default | Effect | Semantic guarantee | Status |
| --- | --- | --- | --- | --- |
| `connectionPool` | `true` (default) or `false`; JVM `-Dspp.jdbc.pool=false` | HikariCP pool per connection identity for URL-named resources. | The pool resets auto-commit, isolation, read-only and schema when a connection returns. Private or closing H2 in-memory databases and embedded H2 files stay unpooled. | PHY (main) |
| `connectionPoolMaxSize` | integer, default 32; JVM `-Dspp.jdbc.pool.maxSize` | Upper bound of pooled connections per database. | Sizing only. | PHY (main) |
| `statementCacheSize` | integer, default 64; `0` turns it off; JVM `-Dspp.jdbc.statementCacheSize` | Each pooled physical connection keeps up to this many prepared statements (`prepareStatement(String)` only), least recently used first out. H2 re-parses every `FOR UPDATE` select without it. | A statement returned to the cache has its parameters, batch and row limit cleared and its open results closed. A statement whose fetch size, timeout or other settings were changed is closed for real. A statement already checked out is prepared afresh, never shared. | PHY (branch `perf/carddemo-cpu1`) |

## Experimental

These keys are **not** part of the supported set. Do not use them in
production APP.

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.atomic.typedTransfers` | `false` (default) or `true` | Emits typed code for 64-bit quantum moves on the matching thread. Matcher-private items are written in place (undo is the old word). A shared row debits with one CAS on a constant word handle and settles deferred credits with the generated `settleWord`. | Matching thread only, for commands without request-frame bounds. Shared rows are only provisioned and have no 128-bit quantum field. Otherwise the general path runs. | Same one-pass settlement, rollback and replies. Both atomic keys off: byte-identical output. | **Experimental.** The generator on `main` parses it, and `hosted.book.coldArrays` requires it. It measured neutral end-to-end (memory-bound) and is not yet promoted. |
| `hosted.atomic.coalesceCredits` | `false` (default) or `true` | Sums the deferred typed credits of one command per (row, field), looking among the last 8, and settles each sum with one CAS. | Needs `typedTransfers = true`; otherwise it is a generation error. | Credits stay invisible until commit. Each credit is precision-checked, and the sum is checked at settle. Same committed state and replies. | **Experimental.** Parsed on `main`, not promoted. |
| `hosted.book.handles` | Runtime `-Dspp.push.book.handles` | Gives resident items an int handle in word 7, bits 32–63, with a handle table per market owner. Undo journals are kept by handle. | Static book. | Handles are freed on retirement commit or append undo. | **Experimental, not merged.** QService branch `fix/a241-handles` only. |
| `hosted.book.staticLevels` | Prototype `low:tick:count` | Level lookup by tick in O(1). | Prices on the tick grid. | — | Dropped (neutral). Superseded by `hosted.book.layout = static`. |
| `hosted.book.slotScale` | Prototype fixed at 10 | Slot amounts as words at scale 10. | — | — | Dropped. Superseded by `as long(P,S)` and the generated slot layout. |
| `hosted.book.prefetch` | — | Early read of the pay and receive column lines. | — | — | Dropped. It measured slower. |

## Removed generator properties (A-402)

The generator no longer reads any `spp.hostedPush.*` JVM property. Each former
property was either a dead experimental switch or became a fixed compiler rule
or an APP key. With nothing configured, the generated output is byte-identical
to the output before the removal.

| Former property | Decision |
| --- | --- |
| `spp.hostedPush.entryCells` | Now the APP key `hosted.entry.cells`. |
| `spp.hostedPush.typedCalls` | Removed. The APP key `hosted.calls.typed` (default `true`) decides. |
| `spp.hostedPush.wideObjects` | Removed. Default off; fixed-point expressions are always lowered to word pairs. The `Int128` object path was an experimental fallback and is deleted. |
| `spp.hostedPush.inlineMultiply` | Removed. Default off; the experimental inline wide multiply was never selected. Multiplication always uses the `multiplyW` helper. |
| `spp.hostedPush.viewLoops` | Removed. Default off; array loops always use the position-based loop. |
| `spp.hostedPush.extractChars`, `spp.hostedPush.noExtract` | Removed. Loop-body extraction is a compiler rule that keeps generated methods below HotSpot's compile and inlining limits (it changes no behaviour); its threshold is the fixed value 1200 characters. |

A guard test (`HostedKeysGuardTest`) fails if compiler code reads an unregistered
`spp.*` system property or if a `hosted.*` key named in the generator is missing
from this page.

## Measured effect

All numbers come from generated code (S++ + APP + compiler, with no
hand-written server code) on 2× AMD EPYC 7571 (Zen 1, 2.2 GHz).

| Benchmark | Before | After |
| --- | --- | --- |
| Matcher alone (OPEX model) | 4.56 µs/order at the start of A-241 (200k orders) | 2079 ns/order at 1M orders on `main` |
| Multi-market, 16 markets × 4 callers | 1.84M matched orders/s with the A-241 keys off | 3.00M matched orders/s with the A-241 keys on (load 33–45) |
