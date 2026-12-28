# Performance keys (hosted push)

**Rule.** APP selects hosted-push optimisations through documented settings and implementation bindings. The compiler applies nothing that is not selected here,
and it applies only what the business declarations already allow. With a key
omitted or set to its default, the generator output is byte-identical to the
output without the key.

This page lists every hosted-performance key: its effect, its preconditions and
its semantic guarantee. It reflects Basic `main` 8acf5691 plus the binding-hygiene branch, and QService `main`
85a5891b. Key names were checked against `HostedPushJava.java` and `App.g4` on
Basic `main`, and against the `spp.push.*` properties of the QService runtime.

**SPI 2.** Since hosted SPI version 2 the space holds every quantum
value; a row keeps only its ordinals, and every quantum move is one transfer by
ordinal into the command's leg buffer. The keys that chose how a quantum value
moved inside the rows (`hosted.atomic.typedTransfers`,
`hosted.atomic.coalesceCredits`, `hosted.entry.cells`, the quantum half of
`hosted.rollback = reverse`, quantum columns of a row binding, and static-book
slot words for quantum fields) are still read and their preconditions still
checked, but they select nothing for quantum fields: each one that is set warns
`PUSH_APP_KEY_NO_EFFECT` at generation. Performance figures quoted for them
are void until they are measured again.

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
bind Position rows implementation "spp.lib.LongColumnStore" { columns: "balance"; capacity: "1048576"; };

// report tuples
hosted.reports = tuples;

// rollback and lane records (hosted-performance hot2)
hosted.rollback = reverse;
hosted.lanes.fused = true;
```

The type and field names come from the OPEX exchange model and are examples
only.

## 64-bit decimal storage

| Declaration | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `decimal Type.field, … as long(P,S);` | Per field. Omitted: the declared (128-bit) representation. `P ≤ 18`, or `P = 19` for the full signed long range. | Stores each named non-quantum field in one 64-bit word at scale `S`. For a quantum field it selects the position in the space: one 64-bit word at scale `S`, limit `10^P` (the full signed long range for `P = 19`); every move is one transfer by ordinal (SPI 2). When every operand is a 64-bit value at one scale, expressions run in checked `long` arithmetic. | `S` must not exceed the declared scale. Integer digits must not exceed the declared digits. A transfer between a 64-bit side and a wide side is a generation error. | The business declaration is unchanged. A value that needs more than `S` places or more than `P` digits raises `DECIMAL_OVERFLOW`. It is never rounded. Output is presented at the declared scale. Without the declaration the output is byte-identical. | APP (main) |

Without the declaration, a quantum decimal is a 128-bit position with limit
`10^P`. With or without it, a quantum move is one `quantumTransfer` by ordinal
into the command's legs, with no pre-read of a decimal side: the host checks
each leg against the same precision, with the same refusal
(`DECIMAL_OVERFLOW`), before any leg of the group is sent. Generation refuses
with `PUSH_GROUP_CODEGEN_UNSUPPORTED` a move between two scales (in every
unit: the space conserves unscaled units), and in a unit with split entry an
`int` or `short` quantum field moved at entry (the space checks a 64-bit
position against digits, not the `int` range). A `quantum long` field is a
64-bit word position of 19 digits; the space refuses three long values as
positions: −2^63 and ±(2^63−1). Without the push group the same S++ runs
locally as before.

## Static book

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| (was `hosted.book.layout`) | Now set by the presence of the ladder and queue bindings. | `static`: the book items keep their hot fields in eight-word slots of per-level `long[]` rings. Levels form a per-tick array with a live-level bitmap. Reconcile loops walk the bitmap and read slot words through per-item locals, with no level-iterator objects and no accessor calls. | Needs `items`, `band` and `tick`. The levels must be the unique arrays of the level type, keyed by one compact decimal. Prices must lie on the tick grid. | Same price and time order, committed state and replies as `dynamic` for valid input. A price off the grid raises `PUSH_STATIC_BOOK_OFF_TICK`. A price outside the band grows the band. An amount that is not exact in its slot word raises `DECIMAL_OVERFLOW`. | APP (main) |
| (was `hosted.book.items`) | Now set by the binding of the item array (`bind BookQueue.items`). | Names the ordered, non-unique item array whose element type becomes slot rows. | The array has an order key and is not unique. | The declared item order is preserved. | APP (main) |
| (was `hosted.book.band`) | Now set by ladder `low`, `step`, `slots`. | Sets the initial level directory, in price units. | `low < high`, both exact at the level key scale, spanning a whole number of ticks. | Geometry only. Prices outside the band grow it. | APP (main) |
| (was `hosted.book.tick`) | Now set by ladder `step`. | Sets the spacing between levels. | Exact at the level key scale. | Prices off the grid are rejected, never rounded. | APP (main) |
| (was `hosted.book.ringCapacity`) | Now set by queue `capacity`. | Sets the initial slots per level ring, rounded up to a power of two. A full ring grows by copying. | — | Allocation only. Growth keeps item order. | APP (main) |
| (was `hosted.book.cold`) | Now set by queue `layoutCold`. | Keeps the listed item fields on the stable row instead of in slot words. Example: `QueueItem.price` equals the level price and is not read in the matching loop. | Fields of the item type. | Reads return the same values. | APP (main) |
| (was `hosted.book.coldArrays`) | Now set by queue `layoutColdArrays` (default false). | Keeps the column positions of the item's cold references to columnar rows (OPEX `QueueItem.pay` and `receive`) in a ring-parallel array. A typed fill then credits slot → position → column, with no row dereference. On the lane round path the runtime makes no stable row per order (a *lean item*). A stable row is made only for generic paths: a cancel lookup hit, a snapshot, or a write to a cold field. | Needs a bound static ladder, a row binding for the referenced words and `hosted.atomic.typedTransfers = true`. Lean items apply only to typed lane templates whose first other cold reference is the lean key. Per order, the key must be non-null and not a row; otherwise the order takes the ordinary path. Runtime off switch: `-Dspp.push.book.lean=false`. | Same committed state and replies. The undo journal works by ring and position and runs in reverse order, so positions stay valid on rollback. | APP (main) |
| (was `hosted.book.orderIndex`) | Now set by queue `layoutOrderIndex`. | `entry`: the caller (entry) thread resolves the static book item's cold String order key (OPEX `QueueItem.orderId`) to a dense int handle. Lean lane records and cancel requests carry the handle, and the matching thread addresses resident items by int (ring, position) instead of hashing the String key. **Default ON when the book qualifies; `matcher` is the explicit opt-out.** A book without a String lean key silently keeps the matcher index; an explicit `entry` on such a book is rejected. Entry indexing reduced matching time on deep books. | Static book with `hosted.book.coldArrays = true` and a String lean key. The cancel input must name the key field unambiguously. | Same committed state and replies (SHA-256 identical at 200k and 1M). Restored or ordinary resident rows, key writes, duplicates, shifted slots and rollback of a lean retirement fall back to the existing ordered lookup. | APP (main) |
| (was `hosted.book.orderIndexCapacity`) | Now set by queue `layoutOrderIndexCapacity`. | Bounds the distinct entry handles per executor, including staged cancels. Handles and key names stay allocated for the executor lifetime. | Only with `orderIndex = entry`. | Assignments above capacity use the ordinary lookup: same results. | APP (main) |
| (was `hosted.book.ringGrowth`) | Now set by queue `layoutRingGrowth`. | `bulk`: when a level ring doubles, the retained span of every ring-parallel array is copied with at most two bulk copies instead of slot by slot. | Static book. | Same item order and positions; stable rows rebind to the grown storage. | APP (main). **No measured gain** (hosted-performance n1: neutral within noise, also with `ringCapacity = 512`); leave off. |
| `hosted.reconcile.fresh` | `array` (default) or `single` | `single`: the unordered "fresh" item array (OPEX `MarketAccount.fresh`) becomes one hidden slot field on the owner row. Append places the item in the slot, clear writes null, and loops over it run at most once. | Static book. Exactly one unordered item array. At most one append between clears, such as one order per command with a clear on every reconcile. | Same empty and one-item behaviour. A second append before a clear raises `PUSH_FRESH_NOT_SINGLE`. | APP (main) |

**Slot layout (a generator rule, not a key).** Since SPI 2 a quantum field of
a book item is not in a slot word: its ordinal is on the item's stable row. The
ring order key is at word 3. Enum codes (with no unknown wire values) and
Boolean codes are in word 7, bits 0–7. Compact decimals of up to 9 digits are
paired as 32-bit halves. Other compact, 64-bit and long fields follow in
declaration order. Overflow fields, text and references stay cold. With
`as long(P,S)`, a slot word holds the value itself at scale `S`.

## Columnar quantum rows

APP can bind a participant's hosted rows to `spp.lib.LongColumnStore`. Unbound
rows use object fields. Since SPI 2 a quantum column keeps no value (the space
holds it): its binding warns `PUSH_APP_KEY_NO_EFFECT` and no column is kept. See [hosted row bindings](app-collection-bindings.md#hosted-row-bindings)
for syntax, field eligibility, capacity and migration.

## Atomic transfers (typed one-pass)

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.atomic.typedTransfers` | `false` (default) or `true` | Emits typed code for 64-bit quantum moves on the matching thread. Matcher-private items are written in place (undo is the old word). A shared row debits with one CAS on a constant word handle and settles deferred credits with the generated `settleWord`. | Matching thread only, for commands without request-frame bounds. Shared rows are only provisioned and have no 128-bit quantum field. Otherwise the general path runs. | Same one-pass settlement, rollback and replies. Both atomic keys off: byte-identical output. | APP (main). **No effect since SPI 2** (`PUSH_APP_KEY_NO_EFFECT`): quantum moves are transfers by ordinal; the earlier measurements are void. |
| `hosted.atomic.coalesceCredits` | `false` (default) or `true` | Sums the deferred typed credits of one command per (row, field), looking among the last 8, and settles each sum with one CAS. | Needs `typedTransfers = true`; otherwise it is a generation error. | Credits stay invisible until commit. Each credit is precision-checked, and the sum is checked at settle. Same committed state and replies. | APP (main). **No effect since SPI 2** (`PUSH_APP_KEY_NO_EFFECT`); the precondition is still checked. |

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
| `hosted.calls.typed` | `true` (default) or `false` | Generates `laneEntry` per service: int dispatch, bind rows reused per caller thread (`laneReset`), the entry part on a reused item, and bound participants passed straight to the lane slot. No `Object[]` arguments or carry. | Lanes on. The round part never reads bind rows created at entry. This is checked per service at generation, and an ineligible service gets no typed lane. | `false` is the explicit opt-out: byte-identical to the earlier generator output. On: same entry results and replies. | APP (main); default ON; the former generator property `spp.hostedPush.typedCalls` is removed. Runtime `-Dspp.push.calls.typed` is on by default when the unit has typed lanes. |
| `hosted.entry.cells` | `Type.field, …`. Default empty. | Debits and credits each selected clearing field through per-caller signed cells, which the matcher folds. The field is no longer one write point for every caller. | Only fields that no entry code reads and that no request frame bounds. | Same folded balance and replies under those conditions. Empty: byte-identical output. | APP. **No effect since SPI 2** (`PUSH_APP_KEY_NO_EFFECT`); the name checks stay. Replaces the generator property `-Dspp.hostedPush.entryCells`. Each item must be `Type.field`; another `hosted.entry.*` key is an error. A field-level binding was not chosen: it needs new APP grammar, while this is one list of existing field names with no behaviour of its own. |

**Typed lane entry (a generator rule, not a key).** A nullable integer input
that is copied whole into an integer slot word (OPEX `acceptNo`, `acceptTs`)
is read with `inputPresent` and `inputLong` into lane fields, with no boxed
`Long`. An absent value raises the same `NullPointerException` as before, and
the word is the same.

## Matcher thread

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.matcher.idle` | `spinThenPark` (default) or `spin` | `spin`: the market thread polls its task queue continuously and never parks (one busy core per active market). `spinThenPark`: spins 20000 times, then parks. The report thread always uses `spinThenPark`. | - | Scheduling only; same results. | APP (main). Continuous spinning showed no clear gain with a single caller. |

## Rollback and lane records (hosted-performance hot2)

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `hosted.rollback` | `journal` (default) or `reverse` | `reverse`: on the typed matching path, a move of a matcher-private slot word (OPEX `QueueItem.qty`, `claim`, `improvement`) is written in place and the host keeps the move itself (`call.moved`: slot, signed amount), not the old word. A rollback applies the reverse transfer, newest first, in the same journal as the structural entries, so ring positions are the ones at logging. A move on the order slot that the same command appended keeps nothing: undoing the append removes the slot. Shared rows are unchanged: a debit is one CAS logged for re-credit, a credit is deferred. With `hosted.reports = tuples`, a report row local (created by the same command, type without retirement, tuple-checked) is written directly, with no host write call: a rollback drops the row, so there was nothing to record (for OPEX this also drops a header load of each fill's order id). | Needs `hosted.atomic.typedTransfers = true`; otherwise a generation error. Moves only (quantum fields change only by transfers); plain field writes keep their old value. | Owner rule 12-09: rollback = reverse transfers, one pass, debits first, no pending credits. A first move into a null word keeps the null (the reverse transfer alone would leave 0). A second slot append into a ring in the same command switches the fresh-slot rule off for the rest of that command. Same committed state, replies and rollback state as `journal`. `journal`: byte-identical generator output. | APP (main). **Quantum half: no effect since SPI 2** (`PUSH_APP_KEY_NO_EFFECT`): a quantum move is a leg of the command and a rollback drops the legs. |
| `hosted.lanes.fused` | `false` (default) or `true` | The round part of each typed lane service casts only the lane participants it reads: a participant read only in the unpublished-book branch (the ordinary path) is cast inside that branch. For OPEX this drops a cache miss per order on the trader's `Position` header. The unit reports `laneFused()`, and the host runs its fused lane-record path: per-service data resolved once, `laneResults` skipped for tuple services (a no-op there), the completion kept untyped until the report thread completes it (no header load on the matching thread), and command generations taken from one block reserved per round instead of one atomic increment per order. The round also reads one word of each cache line of the same lane's next record before it runs the current one, so the lane lines (written by the caller long before) load in parallel with the current record's work. | Typed lane rounds (`hosted.calls.typed`, lanes on). A unit without lane rounds is unchanged. | Same round order, results, replies and snapshots. Generations stay unique (the block comes from the shared counter). `false`: byte-identical generator output. | APP (main) |

## Same-row updates

Spring MyBatis local JDBC applies each storage update at its source position
by default. An APP can select physical tables for update merging with the
domain-level annotation below. Omit the annotation to disable it.

```app
@updateMerge(tableNames="STOCK, BALANCES") { }
```

The named tables must be declared in the same APP domain. The Spring target
combines checked scalar ordinary updates and quantum deltas for a locked
physical row until the next mapper statement or transaction commit. Each
logical ordinary write still checks its own revision. Each quantum command
still checks its bounds. Explicit APP MyBatis queries flush pending writes
before reading. The key applies only to local Spring JDBC: on a distributed
target (the enterprise and QService editions), and on an owner table whose
quantum values are in an external quantum store, it is ignored with a warning
at generation, and the same S++ compiles as without it.

Enable it only after verifying the deployed schema and its consumers.
Every intermediate value must satisfy the database's type and precision
rules and its constraints. A cross-column `CHECK`, foreign key, uniqueness
rule, trigger, generated value, or statement-level observer can make
intermediate updates observable. An immediate `CHECK (low <= high)`, for
example, can reject increasing `low` first even when applying both changes
would pass. Keep such tables on the default path. Code accessing the same
transaction through raw JDBC can only observe writes already flushed.

## Concurrency control of APP-mapped tables (`concurrency`)

Default: every APP-mapped table carries a version column `spp_version` (`bigint not null default 0`,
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
version column. Use it only for such tables; it costs more statements per written row: an update reads the row under lock
and its snapshot and rewrites the snapshot (3 more); an insert writes the snapshot (1 more on PostgreSQL, one upsert;
elsewhere 2, a rewrite that matches nothing and an insert). The snapshot read under the lock is reused by the rest of the
same update, and an inserted snapshot is not read back.

Targets: native (this key); Spring keeps its revision column `SPP_REVISION`; the TypeScript target uses `spp_version`
and, for `concurrency: snapshot` tables, PostgreSQL's own `xmin`, which every writer advances.

### Upgrading PostgreSQL schemas

Before upgrading, back up the database, stop writers and compare the objects
in the application schema with the newly generated SQL. Use `ddl.sql` for
native and `schema.sql` for Spring and TypeScript. Treat these scripts as
references on an existing database. The export includes `DROP TABLE`.

**Existing runtime columns.** Native and TypeScript keep the unquoted
`spp_version` counter. Spring keeps its separate `"SPP_REVISION"` token.
All three keep `role_type`, `role_id`, `performer_type` and `performer_key`
unquoted in performer-link tables. PostgreSQL stores these unquoted names
in lower case and H2 normally stores them in upper case. Leave these columns
and existing native indexes in place.

**Spring and TypeScript indexes.** Startup stops on a legacy APP index.
Check the table, uniqueness and ordered columns against the new definition.
Rename each matching index in the application schema before restarting.
For example, a named index now uses the table name and declared suffix.
An anonymous index uses the paths, replacing the former declaration number.

```sql
BEGIN;
ALTER INDEX "IDX_COUNTER_BYOPEN" RENAME TO "COUNTER_BYOPEN";
ALTER INDEX "IDX_PRODUCT_2" RENAME TO "PRODUCT_IDX_KIND_LABEL";
COMMIT;
```

For persistent H2 deployments use the corresponding `ALTER INDEX` renames.
Check the generated names even when the columns already have the right case.

**Older unquoted exports.** PostgreSQL may have folded table, business column,
constraint and index names to lower case. Rename only the affected objects
to the exact spellings in the new export before starting native. For example,
a table created by an older export may need these changes.

```sql
BEGIN;
ALTER TABLE pocket RENAME TO "POCKET";
ALTER TABLE "POCKET" RENAME COLUMN account TO "ACCOUNT";
ALTER TABLE "POCKET" RENAME CONSTRAINT pk_pocket TO "PK_POCKET";
ALTER INDEX idx_pocket_byaccount RENAME TO "POCKET_BYACCOUNT";
COMMIT;
```

If both old and new names exist, stop and reconcile the data and definitions
before any rename. Native also refuses an unexpected quoted `"SPP_VERSION"`
counter on PostgreSQL. If that is the only version column, confirm it holds
the correct revisions and rename it to `spp_version`. If both columns exist,
verify the authoritative revision for each row before resolving the duplicate.

## Row caches of APP-mapped tables (`readCache`)

Default: off. Every read of a row by primary key is one statement, as before. The key is an
explicit per-table setting; nothing is cached on a table that does not name it, and with the key omitted the generator
output is byte-identical to the output without the feature. The value names which cache serves the table:

| Value | Cache | Scope |
| --- | --- | --- |
| `invocation` | built in | the rows one scenario invocation has read |
| `caffeine` | [Caffeine](https://github.com/ben-manes/caffeine) (Apache-2.0), in this process | all invocations of the process |
| `valkey` | [Valkey](https://valkey.io) (BSD-3-Clause; any Redis-compatible server) through the Lettuce client (Apache-2.0) | all invocations of all processes that use the same server |

```app
tables entities {
    table CASH_SETTLEMENT_ACCOUNTS(CashSettlementAccount) {
        readCache: invocation;          // optional; default is no cache. Or caffeine, or valkey
        primarykey(CashSettlementAccount.accountNumber);
    }
}
```

APP only binds the implementation to the table. Sizes, time-to-live, hosts and credentials are the component's own
native configuration, which the adapter loads when it starts:

| Component | Native configuration | Default |
| --- | --- | --- |
| Caffeine | `caffeine.spec` system property, else the file named by `caffeine.config`, else `caffeine.properties` on the classpath; one key `spec` in Caffeine's `CaffeineSpec` syntax | `maximumSize=10000,expireAfterWrite=10m` |
| Valkey | the file named by `valkey.config`, else `valkey.properties` on the classpath (system properties `valkey.uri`, `valkey.ttl`, `valkey.prefix` override single keys): `uri` (a Lettuce `RedisURI`; `rediss://` for TLS, credentials in the URI), `ttl` (ISO-8601), `prefix`. Memory limit and eviction are the server's own settings | `redis://localhost:6379`, `PT10M`, `spp:rc:` |

The adapters are the optional module `appframe-cache` (`com.servpp:appframe-cache`). It must
be on the classpath of an application whose APP names `caffeine` or `valkey`; without it the first write or read of such a
table fails with `PERSISTENCE_SHARED_CACHE_PROVIDER_MISSING`. A project generated by the Basic CLI for the native target
adds the dependency itself when any table names `caffeine` or `valkey`. The Spring Boot + MyBatis target supplies
Caffeine through `SppReadCache` and the `com.github.ben-manes.caffeine:caffeine` dependency. Spring supports
`readCache: caffeine` with eventual consistency, and `readCache: invocation` for primary-key reads of quantum-owning
rows. Valkey and agreed consistency are native target options.

With `readCache: caffeine`, both targets cache unlocked primary-key reads and single-table repository query results by
query and bound values, including empty results. Queries with a join or a lock go to the database. Query results are
cached for eligible tables with scalar columns and no stored performer links. A query whose predicates or ordering
use quantum columns reads the database directly.

On Spring, a table with a stored array of plain values (a one-dimensional `String[]`, `int[]` and the like, kept in a
snapshot column) keeps its `readCache`: the cached copy owns its arrays, so what a caller or a scenario participant
received never shares an array with the cache. A table the Spring target cannot cache is not cached, and the compiler
says so instead of dropping the key silently: it prints `warning: <domain>.<table>: APP readCache: <mode> is ignored
on the Spring target: <reason>` (an APP key never makes the same S++ fail to compile). The remaining reasons are a
table with role links, a table with inline storage, a key path with a dot, a participant-valued snapshot column (a
participant, a list or an array of participants or nested objects), a participant collection column, and `readCache:
invocation` on a table that has no quantum column.

Spring also caches a primary-key read that finds no row (absent reference data, for example no cover for a resource,
is a normal case), under the same epoch and write-set invalidation as a row: a row this process inserts is seen as
soon as the insert commits, a rolled-back insert leaves the absent entry in place. A row inserted by another process
or by SQL by hand is seen after the time-to-live, like its other writes (before this, an insert by another process was
seen at once). Absent keys count against the same size bound as rows, so many distinct missing keys can push rows out
of the cache. The native target caches found rows only: a primary-key read of an absent key goes to the database.

**Spring: shared hits, eviction by written key.** A Spring cache hit is the cached object itself, shared by
every reader; nothing is copied per read. A participant is filled from it field by field (a generated copy, no bean
reflection), so a participant a scenario changes is always a private object and the cached row is never changed. A
table with quantum attributes is the exception: each hit is a private copy of the ordinary image, which the read then
fills with the current quantum values (quantum values never enter the cache). Nothing is written back into the cache.
Each insert, update and delete records the primary key it wrote; when the transaction commits (or ends with an unknown
outcome), exactly those keys leave the cache and the next read of such a key loads the full row; other keys of the
table stay cached. The table's cached queries by other keys are dropped at every such commit, since any write can change
a query's result. A write whose key is not known (bulk SQL, or an insert whose generated key the driver did not return)
drops the whole table, and so does any mix of the two in one transaction. A reader that loaded a row before an
invalidation never stores it after it: each table counts its invalidations and a reader stores atomically on its key only
if the count did not change while it loaded. A rollback invalidates nothing. The cache is per process: in a deployment of
several instances an invalidation reaches only the instance that wrote; consistency across instances (AgreeCache) is not
part of this key. The native target still invalidates whole tables by epoch; the TypeScript target has no read cache.

**Absent keys across processes (F1).** With the absent-row cache, a row inserted by another process (or by SQL by
hand) stays absent in this process until the time-to-live ends. For an owner table (for example an account opened by
another instance) a transfer from this process meanwhile fails with `PERSISTENCE_NOT_FOUND`, though the row exists. Do
not put a per-process `caffeine` cache on a table whose rows other processes insert and this process must see at once.
The TypeScript target caches nothing, absent keys included.

A table that owns quantum fields can cache its ordinary columns, including a technical space ordinal. The quantum
fields are omitted from the cached image. Every read gets their current values through the configured quantum ledger,
including on a cache hit. Native hydrates the participant from the ledger after reading the ordinary row. Spring
Community refreshes the quantum columns through MyBatis on a hit. With an external quantum store that reads the values
itself (an extension that names `TargetEmitExtension.quantumReadEntry`), Spring selects no quantum column of such a
table at all, by key, for update, in repository and unique selects and on a cache miss; each of these reads and each
hit takes the values from the store by the space ordinals kept in the row (`sppQuantum`), and the cached image holds no
quantum value. Such an owner table is cacheable with the same explicit `readCache` key as any table; the cache then
holds addresses (ordinals), never values, so a stale image cannot give a wrong balance. One window remains across
processes: an owner row deleted and created again with the same key gets new ordinals, and another process may use its
cached old ordinals until the time-to-live ends (its transfer would land on the orphaned position). With more than one
process and owner rows that are deleted and recreated, do not put a per-process `caffeine` cache on the owner table.
A transfer alone leaves the ordinary cache entries valid. Writes of ordinary state, including committed SAGA row
restores, follow the table's normal invalidation rules.

| Key | Values and default | Effect | Preconditions | Semantic guarantee | Status |
| --- | --- | --- | --- | --- | --- |
| `readCache` (per table) | `invocation`; omitted = off | Within one scenario invocation, a repeated read of the same row by primary key without a lock returns the row already loaded instead of another database round trip. The scope is the invocation (all its transactions), released when it ends. Each read still builds its own participant object from the cached row, so one service never sees another service's edits. | The default version-column concurrency (`concurrency: snapshot` is refused). A primary key. Only the invocation's own thread reads the cache; a worker of a `parallel` group never does. A read outside any scenario invocation is never cached. | A write the invocation makes to the table (insert, update, delete, platform column) drops that table's cached rows; a locked read (`for update`) always goes to the database and refreshes the row; the rollback of a boundary or savepoint and a SAGA restore drop everything. Other invocations have their own scope and never see these rows. A row changed by another transaction after the first read is not seen again by the same invocation (reads of cached rows are repeatable within it); writes still check the row version, so such a change is a `PERSISTENCE_VERSION_CONFLICT` at the write, as without the key. Quantum positions are loaded from the ledger for each read. | APP (ngr/main) |
| `readCache` (per table) | `caffeine` or `valkey`; omitted = off | An unlocked primary-key read uses the shared cache. Caffeine with eventual consistency also caches eligible repository query results. A miss reads the database and stores the result. Entries are shared across invocations and transactions. Each read builds fresh participant objects. | The default version-column concurrency (`concurrency: snapshot` is refused). A primary key. READ COMMITTED isolation (the default of PostgreSQL and H2). The `appframe-cache` module on the classpath. Every writer of the table is an S++ application that goes through this repository; a row changed by other means (SQL by hand, another system) is seen only after the time-to-live. | **Invalidation by write set.** Each write the repository makes to the table (insert, update, delete, platform column, role links stored in the role row, SAGA restore) records the table as written by that transaction; when the transaction commits, exactly the tables it wrote are invalidated, including rows and query results, once per table; a rollback invalidates nothing and leaves the cache as it was. The invalidation is not a delete of keys but a new epoch of the table: a row read before the commit can never be found after it, even if its store races with the invalidation. **Own writes:** until it commits, a transaction does not read a table it has written from the cache (it sees its own writes) and does not fill it. A locked read (`for update`) never uses the cache. **Window:** between the database commit and the invalidation a concurrent reader may still get the previous value; a transaction owned by the caller (`JdbcTransactionScope.withConnection`) invalidates when the S++ work in it ends, which is before the caller commits, so the caller must call `JdbcTransactionScope.afterCallerCommit(connection)` right after its own commit (it invalidates the same tables again; twice is harmless; after a rollback call `afterCallerRollback`). Without that call a reader that fills the cache between the end of the work and the commit leaves the old row in the cache until the time-to-live ends (see the example below). **Failure:** a cache that cannot be reached is a miss and is logged; a failed invalidation is logged at ERROR and the stale rows live until the time-to-live ends. **Reads:** a cached row is the committed state at the time it was stored; within one transaction two reads of the same row may differ if another transaction commits in between (the version check at the write still refuses a stale update). **Caffeine** is per process: a write by another process cannot invalidate it, so more than one process on the same database needs `valkey` or accepts the time-to-live as the bound. **Valkey** survives restarts of the application, and its epoch counter is safe against eviction or a flush (a lost counter restarts above every earlier one). **Quantum positions are never cached.** Valkey and agreed consistency cache primary-key reads. | APP (branch `feat/app-cache`) |

Caller-owned transactions (the application, not S++, opens and commits the JDBC transaction):

```java
connection.setAutoCommit(false);
JdbcTransactionScope.withConnection(dataSource, connection, c -> { /* S++ work that writes */ return null; });
connection.commit();
JdbcTransactionScope.afterCallerCommit(connection);   // reports the commit to the cache
```

### Agreed consistency for Caffeine

Use `consistency: agreed;` with `readCache: caffeine;` for small reference tables such as rates or fees that must
switch versions together across cache clients (cache-consistency amendment). The default is `consistency: eventual;`.
Omitting the setting and spelling out the default generate identical output.

```app
tables entities {
    table FEE_RATES(FeeRate) {
        primarykey(FeeRate.code);
        readCache: caffeine;
        consistency: agreed;
    }
}
```

This setting applies to native repository reads by primary key. The table needs a primary key and version-column
concurrency. Use the same primary database at READ COMMITTED for every client. Locked reads, a transaction's reads
of its own writes, other SQL queries and quantum reads follow their usual database or ledger paths.

The cache stores one committed snapshot per table. After a database commit the runtime reports each affected table
to AgreeCache. All members acknowledge prepare-dirty before the snapshot version can switch, and the first reload
publishes the next snapshot for everyone. A cached read starting after any client has completed a read of the new
version cannot see the old version. A read overlapping the switch can see either version. Each table switches
independently. Rollback leaves the version in place. With a caller-owned transaction, call `afterCallerCommit`
immediately after the actual commit or `afterCallerRollback` after rollback.

Each switch costs a round of acknowledgments and a reload of the full table, including rows that no client has
looked up yet. During preparation, a client that has acknowledged checks the center on each read. Local Caffeine
uses the same `caffeine.spec` configuration as the eventual cache, counting table snapshots as entries.

With no `agreecache.uri` system property, the center and Caffeine run in one JVM. For several processes, set
`agreecache.uri` to the same single-server Valkey URI and `agreecache.namespace` to the same dedicated namespace
on all readers and writers of that database. Preserve the Valkey center state and configure the server to avoid
evicting it. Use the logged member ID for operations. The adapter generates a unique suffix on each start.
Set `agreecache.clientName` to give the ID a recognizable prefix.

The adapter uses AgreeCache's consistency-first mode with leases off. A silent member stalls the switch and the old
snapshot remains visible while the center retries. A clean shutdown unregisters its member. After a crash, use
AgreeCache's unregister operation only once the member has stopped serving. If a center process dies while
coordinating, use AgreeCache's `resume(table)` on the shared store. Reads that require a center and cannot reach it
fail, preserving the agreed version boundary. A database commit survives a failed notification. Repair a missed
notification by reporting the committed change again after the center is available. Cache membership and database
commit are separate, so an outage or process loss between commit and notification requires reconciliation. Direct
SQL writes also need a change report. Restart all cache clients if coordinator state is lost.
[AgreeCache protocol](https://github.com/lidonge/agreecache/blob/b184ca4be37b18fcbb648021a89b248f08343ac2/docs/protocol.md)

The default SDK build uses Maven Central for external dependencies and excludes `appframe-cache-agreed`.
For agreed consistency, clone [lidonge/agreecache](https://github.com/lidonge/agreecache) and check out
the ack-executor fix on AgreeCache main. Pin that commit when reproducing the build. It provides
`0.1.0-spp-agreed-SNAPSHOT`.

```sh
git clone https://github.com/lidonge/agreecache.git
cd agreecache
# Check out the commit for the ack-executor fix on AgreeCache main.
mvn -pl agreecache-valkey -am install
cd ../spp-basic
mvn -Pagreed install
```

Use the same Maven repository for both installs. The `agreed` profile builds the adapter and includes it in the
Basic CLI. Add `com.servpp:appframe-cache-agreed:1.0-SNAPSHOT` to the generated application's dependencies.
When invoking the generator outside the Basic CLI, add the adapter to the generator's classpath as well.
Generation and runtime provider lookup report `PERSISTENCE_SHARED_CACHE_PROVIDER_MISSING` when the APP requests
`consistency: agreed` and the adapter is missing from the relevant classpath.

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
| `hosted.book.handles` | Runtime `-Dspp.push.book.handles` | Gives resident items an int handle in word 7, bits 32–63, with a handle table per market owner. Undo journals are kept by handle. | Static book. | Handles are freed on retirement commit or append undo. | **Experimental, not merged.** QService branch `fix/a241-handles` only. |
| `hosted.book.staticLevels` | Prototype `low:tick:count` | Level lookup by tick in O(1). | Prices on the tick grid. | — | Dropped (neutral). Superseded by `hosted.book.layout = static`. |
| `hosted.book.slotScale` | Prototype fixed at 10 | Slot amounts as words at scale 10. | — | — | Dropped. Superseded by `as long(P,S)` and the generated slot layout. |
| `hosted.book.prefetch` | — | Early read of the pay and receive column lines. | — | — | Dropped. It measured slower. |

## Removed generator properties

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

## Matching performance

The hosted-performance optimizations reduced standalone matcher work and improved throughput across multiple markets.
