# Collection and row bindings (APP)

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
## Stored participant collections

A local JDBC project can add one role to two arrays in a transaction. For example, a customer can have
`Hold[] holds ordered by eventNo unique` and a schedule can have `Hold[] queue ordered by expiresAt`.
The compiler stores one member row, plus one link per owning array. The links carry the order key and a
tie breaker. An equality lookup on the unique member key followed by `.first` reads just the requested link
and member. Removing the final link retires the row at commit. A rollback restores all the links and balances.

An APP table overrides the member table name and key. Without one the default is `SPP_<ROLE>`, keyed by
the declared primary key or a unique ordering field. For a built-in CRUD owner of members with quantum
positions, a declared primary key or a single unambiguous scalar `id`, `code`, `…Id` or `…Code` also allows the
owner table to default to the upper-case entity name. A key from `ordered by K unique` is unique within that array of one owner, as a price level is unique within one side of one book: two owners, or two arrays of one owner, may use the same key. The key is unique within every array instance that holds the member, whether or not that array declares `unique`. The default member table is then keyed by the owning array and owner (column `SPP_OWNER`) plus the key. A member that is in two arrays at once (for example `holds += h; queue += h;`) has no single owner and needs a system-wide key: `number(T.k, "P")` on the service that appends it, or an APP key; otherwise the build fails with `SHARED_MEMBER_GLOBAL_KEY_REQUIRED`, and a case the compiler cannot see fails at commit with `MEMBER_SHARED_WITHOUT_GLOBAL_KEY`. Removing a member from one array and adding it to another in one transaction moves it (its quantum values must be zero, as for any removal). A second member with the same key in one array is `MEMBER_KEY_NOT_UNIQUE`. `SPP_OWNER` names the links table and the owner key; one longer than the column (512 characters) is refused with `MEMBER_OWNER_TOO_LONG`. Renaming the array field changes that identity: rebuild development databases. Upgrading changes the default member table of a collection whose key is unique per owner; rebuild development databases (drop the `SPP_<ROLE>` table and its links tables). The native target stops at startup with `MEMBER_TABLE_LAYOUT_CHANGED` when it finds such a table of the other key layout, in either direction (also after adding `number(...)`); the Spring and TypeScript targets leave creating tables to their `schema.sql`, so there the old table must be dropped by hand. A collection owned by a member that is itself keyed by owner (a level in `levels` holding `items`) is not supported yet: `STORED_COLLECTION_NESTED_OWNER_UNSUPPORTED`; give the outer member a system-wide key or an APP table. With a system-wide key the row is identified by that key alone: attaching a different member whose key is already linked under another owner of the collection, when it is not the same member (the object already stored under that key), fails with `MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS` (the code is the whole message; the collection, the key and the owner holding it are in the failure reason; a member read from storage in the same call, including by its own find, is never refused). Native, Spring and TypeScript check this the same way. That check comes first for each member, in array order: a key held by another owner is refused with `MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS` even when the same member also repeats an order key in this array. When an earlier member of the array already repeats an order key, `MEMBER_WRITE_FAILED` is answered first. A second member with the same member key or order key in one system-key array, with no other owner involved, is refused with `MEMBER_WRITE_FAILED` on all three targets. The check is within one collection: when a system-wide key is stored under an owner of another collection of the same member type, the row exists, so the insert is skipped (the new object's values are dropped) and the link is added; both owners then read and write the one stored row, and a later built-in update of the owner never writes the new object over it.
The owner's built-in update also stores changed ordinary fields of existing members loaded in the same call: only members whose row differs from what was read (or last written) are updated, by their key and under the existing version check, right after the owner row. Quantum fields are never written this way, a changed member key fails with `MEMBER_KEY_CHANGED` (when the key is also the collection's order key, the assignment is already a compile error, `ORDER_KEY_ASSIGNED`), and a rollback writes nothing. On a member table with APP `concurrency: snapshot` (no version column) the write takes the row lock and checks the row against what was read, and it deletes the row's revision mirror, so a later repository update of the member checks its own read image as a first writer instead of a stale mirror. A remote member store does not store such changes yet. Resident arrays use the log described below. An APP explicit persistence `upsert` that inserts the owner stores the members the request carries exactly like the built-in insert (same transaction; a member without its key is `MEMBER_KEY_REQUIRED` and rolls the owner back). One that hits an existing owner row writes only the changed members this call read from storage, exactly like the built-in update (same transaction, same checks); the members the request carries are accepted but not written. An `insertIfAbsent` that hits an existing owner row writes nothing, members included. On the TypeScript target the upsert of an owner with stored collections and ordinary columns learns whether it inserted the row from PostgreSQL's `xmax` system column in the same statement (`RETURNING (xmax = 0)`): this is a PostgreSQL implementation detail, not a documented guarantee, and a partitioned owner table refuses it (`cannot retrieve a system column in this context`), so such an owner table must not be partitioned. There is no save at commit: a member changed after the owner's last built-in update in the transaction keeps its stored value. An owner created in the call (its built-in `insert`) stores the members it already holds, from the request or appended before the insert, with it; members appended after the insert are stored by the `+=`, and their later changes by a built-in update of the owner in the same transaction, as for a found owner.
A member joins a collection (the owner's built-in insert, `+=`) only with its key: a member without it, or with a text key
that is the empty string, is refused with `MEMBER_KEY_REQUIRED` and the owner row rolls back, on every target. Keys are not
trimmed (a key of spaces is a key), and a `-=` of an empty key goes through.
An APP explicit persistence `upsert` that finds the owner stored adds no member the request carries (it writes back only
members loaded in the call), so it neither stores nor refuses such a member, whatever its key.
When the owner's primary key is a foreign key to another participant (`primarykey(Shelf.rack); foreignkey(Shelf.rack)
references Rack;`), the links are keyed by that participant's own primary key facts only, never by its other facts: the
fact as text for a one-fact key, the composite object id of the facts in key order for a key of several (`spp-composite:`
followed by each part in base64url without padding, joined by `.`, as the transfer journal names such a row). An owner whose
referenced participant or a key part is missing reads no members. A referenced key that is itself a foreign key is refused
at compile time.
Use `number(Hold.eventNo, "EV") place;` in local scope to allocate a missing string key at insertion.
The same member in the response carries the assigned number. Existing numbers are preserved.

### Upgrade note for projected Roles

Native generation now fails with `STORED_COLLECTION_OWNER_UNSUPPORTED` when a scenario can pass request members through a projected Role to an APP `persist … insert`, `persist … insertIfAbsent` or `persist … upsert`. Earlier native builds could save the owner row and silently discard those members. Spring and TypeScript now report the same diagnostic for this case.

For example, if `Slot.blocks` maps to the stored collection `Shelf.blocks`, sending a `Slot` straight to `persist slot upsert` fails at build time. Omitting `blocks` from an individual request cannot change that result. To create a shelf with members, insert the `Shelf` itself. To add members to an existing shelf, use `+=` on the owner parameter. Native upserts can still write back changes to existing members loaded by a preceding `find` in the same call.

An optional binding selects a collection implementation when reading the ordered members. The JDBC link
index continues to serve keyed reads. For example, equal expiry times retain insertion order with this binding.

```app
bind Schedule.queue implementation "spp.lib.LinkedOrderedQueue" { };
```

An edition can keep bound stored collections resident (`TargetEmitExtension#residentBoundCollections`;
Community and the plain Spring target return `false`, so their output is unchanged). A resident array keeps each
owner's members in an instance of the bound class inside the application process. The edition's own durable
log records each change, and the members are rebuilt from that log at start. No member row or link row is written.
Residency follows the binding alone: an unbound array stays in its tables. The member key is the identity, and a
duplicate key fails like the database insert does. Removing an absent member is silent, as it is with rows. Reads
return deep copies, so a scenario never changes a shared member.

Only the built-in owner update captures changes to ordinary fields of loaded resident members.
An explicit `upsert` does not capture those edits, and commit does not rescan the collection.
If only resident members changed, the transaction writes a book frame and leaves the owner row and its
revision unchanged. The frame checks each edited member against the image that the scenario read.
A concurrent edit, removal or replacement invalidates that copy. Order and position ordinals stay fixed.
Changing a member key fails with `MEMBER_KEY_CHANGED`. A transaction that also writes ordinary rows,
including changes to the owner itself, fails with `TWO_WITNESSES`.
For non-unique ordering, editing a member scans the entire slot under the write lock and reinserts
the later members with the same order key to preserve their sequence.

### Upgrade notes: member keys and member storage

- **Empty member key.** A stored-collection member whose text key is the empty string used to be accepted and stored; it
  could not be read back by key. It is now rejected with `MEMBER_KEY_REQUIRED` on the owner's insert and on `+=` on all
  targets, and the owner row rolls back. Check requests that default a missing key to `""`. Rows already stored with an
  empty key are left as they are (they are read, and a `-=` removes them). Keys of spaces are still valid; numeric keys are
  not affected.
- **An owner whose primary key is a foreign key.** Native used to key the links by the text of the whole referenced
  participant (all of its facts, on several lines), so they were not found again once a fact of that participant differed;
  links stored before the upgrade are not found: recompute `owner_key` of each link row from its owner row (one-fact key:
  the fact; several: their composite object id) to keep them. TypeScript keyed every such link `[object Object]`: those
  links cannot be assigned to their owners and the members must be added again. Spring stored no member for a two-part
  key (and a read of such an owner did not generate); its links of a one-fact key are unchanged.

## System library (`spp.lib`, module calc-engine)

| Class | Use | Parameters |
| --- | --- | --- |
| `LinkedOrderedQueue` | doubly linked queue with stable ordering, tail insertion, unlink by identity and a key index for `findByKey` (keys do not change while an element is a member) | none |
| `MonotonicFifoRing` | order key only grows; every insert is an append; a lower key fails with `SPP_COLLECTION_NOT_MONOTONIC` | `capacity` (hint) |
| `SteppedOrderedMap` | unique decimal key; keys on the grid `low + n*step` are addressed directly, any other key goes to a sorted fallback; correct for any keys | `step`, `low`, `slots` (hints) |
| `LongColumnStore` | fixed-capacity 64-bit fields with reusable row positions (a `LongRowStore`) | `columns`, `capacity` for hosted rows (below) |

`LinkedOrderedQueue` keeps a key index so `findByKey` is O(1) on average. It relies on the language rule that an element's order key is not assigned while the element is a member (`ORDER_KEY_ASSIGNED`). `findByKey` falls back to linear scanning after a keyless member was ever added, until the queue empties, and for a key type the index cannot hash exactly. A lookup that hits a member whose key changed while it was a member (possible only for an element that is also in another owner's collection) fails with `ORDER_KEY_CHANGED`; this is partial detection, since a lookup by the new key simply misses.

`SppLibCollectionsTest` checks the collection implementations against the default ring and the column store against a row model.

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

### Hosted lane: any other bound class

The static book is the default implementation for the ladder and queue classes above; they are selected by the
capability marker `spp.lib.HotBookCapability` and nothing else. A collection bound to any other class (a class
that implements `spp.lib.SppCollection` and has no hot-book marker, or a marked class in a group that has no static
book) is stored in an instance of that class:

- the generated hosted unit names the binding (`HostedPushUnit.collectionBinding(type, field)`, the descriptor
  `class;key=value;...`) and the host builds the array from it (`spp.lib.CollectionBinding`), exactly as the normal
  generation path does;
- members are ordered by the declared key, first in first out among equal keys; one checkpoint per command
  (`SppCollection.checkpoint`) makes a failed command roll the collection back;
- the class serves no key lookup, so generated range reads fall back to their filter. This costs speed, never
  results; a class that wants the speed of the static book implements the capability markers above;
- a unit with such a binding runs on the host's generic engine (`fastStorage()` is false).

The compiler fails with `PUSH_COLLECTION_BINDING_UNSUPPORTED` (never a silent default) when the class is not on the
compiler classpath, does not implement `SppCollection`, has no public no-argument constructor or rejects its
parameters, or when the group also needs the host's fast engine: a static book, `hosted.atomic.typedTransfers`,
`hosted.lanes.fused`, `hosted.rollback = reverse`, `hosted.reports = tuples` or a bound row store.
With no such binding the generated unit is byte-identical to before.

### Record mapping rule (general, type-based)

The record of a queue element has 8 words. Fields map to words by type, the same for any element type:
1. the queue's order key first (quantum fields are not record words since SPI 2: their ordinals stay on the item's stable row);
2. small enums and booleans packed as codes in one word;
3. compact decimals (at most 9 digits) as int halves;
4. every other field in declaration order;
5. a field that does not fit, or is named in `layoutCold`, stays on the item's stable row.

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

**SPI 2.** Since hosted SPI version 2 the space holds every quantum value and a row keeps only its ordinals,
so a quantum column keeps nothing: the binding is still read and checked as above, but no column is kept for a quantum
field, a binding of quantum columns only creates no store, and each such binding warns `PUSH_APP_KEY_NO_EFFECT` at
generation. The unit is byte-identical to the unit without the binding. The text below describes the store contract for
non-quantum columns when they are admitted; any performance figure quoted for quantum columns is void until measured again.

The row holds a `char` position up to capacity 65536 and an `int` above that. A full store fails with
`PUSH_ROW_COLUMNS_FULL`. Unreachable rows release their positions through the hosted cleaner. A reused position starts
with every word absent.

Install the provider alongside the row-store API on the host. The class must be admitted by the host's bytecode policy.
The generated unit carries only the descriptor string `cls;key=value;...`; the host builds the store with `LongRowStore.create(descriptor)`. A key must not contain `;` or `=`, a value must not contain `;`. The unit gets a column handle for each field.
The host uses those handles for rollback, snapshot and restore (quantum moves are transfers by ordinal in the space since SPI 2).

Existing APP files must replace `hosted.rows.layout`, `hosted.rows.columns` and
`hosted.rows.capacity` with one binding per type. For the former object layout,
remove the settings and omit the binding.
