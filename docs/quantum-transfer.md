# Quantum transfer statements

Requirement QT-1, revision 2. The statement belongs to a `quantum update`
body under [CORE-1](../EXTENSION-CONTRACTS.md#core-1-business-behavior-and-persistence).

```spp
quantum update receiveCash(CashHandover, TellerDrawer, CashReceipt) {
    CashHandover.cash -> TellerDrawer.cash : CashReceipt.amount;
}
```

The compiler evaluates the amount once, before either movement. (An amount that reads a quantum field, such as
half of a balance, is not evaluated by the scenario: the store that holds the positions evaluates it in its locked
step, in every deployment mode; see [server-side-amount.md](server-side-amount.md).) It subtracts
the amount from the source and adds the same amount to the destination. A
negative or null amount is rejected. Zero has zero effect. Endpoint conversions
use the existing exact numeric rules. Bounds and runtime conservation checks
apply to the resulting changes.

Each endpoint identifies a scalar quantum field on a participant instance. Two
parameters of the same entity or take-mapped role can move the same field
between different keys (for example, `sender.balance -> recipient.balance`).
Two APP-played roles may also select the same provider field. The runtime uses
the selected provider's full primary key, including mapped key codes. A
successful movement records the debit and credit under their respective keys.
Bounds apply to the participant named by each interval.

Every position a call can debit needs an explicit bound at the scenario call
site. The source endpoint of a `->` transfer, including the elements of a
for-each over a collection parameter, must have an entry in the call's
`bounds { ... }` block, named by the scenario argument passed to that
parameter (`givings.pieces: [0, null];`). The limit is a fact of the business
transaction, usually read from the customer contract, so it is never declared
on the account. An unlimited debit is written `[null, null]`. A missing entry is
the compile error `SPP_QUANTUM_BOUND_REQUIRED`. Credit-only positions need no
entry.

A `quantum update` is one command. It holds only transfers, the control flow that selects them (for-each, `if`,
`switch`, `break`, `continue`, picks), block-local variables and `new` rows that are transfer endpoints; any other
statement (a write to a request, report or entity fact, an appended line, a row no transfer reaches, a call) is
`QUANTUM_UPDATE_STATEMENT` (decision A-534; a migration warning until the corpus is migrated, a compile error with
`-Dspp.rule.QUANTUM_UPDATE_STATEMENT=error`): compute such facts in a calculate before the transaction or after the
update. Every read in the body (amount, condition, block-local initialiser) sees the balance the position held when the
command started, whatever the statement order; block-local variables read their own running value: an earlier transfer of the same update does not change what a later
statement reads, because the legs of the command net as one group and the bounds are checked once on that net result
(the snapshot rule of [server-side-amount.md](server-side-amount.md)). `a.cash -> b.cash : 10; b.cash -> a.hold : b.cash;`
moves the old `b.cash` into `a.hold`, and `b.cash` ends at its old value plus 10 minus its old value. To use the result of a
transfer, read it after the update. This is the intended semantics, not a limitation to work around.

A command can reach the end without executing a transfer. For example, an empty
input or a false guard can skip every leg. The net change is zero. The native
generator skips the empty booking and the scenario can continue. An independent
failed check still rejects the command.

A native top-level `check(...)` can refer to a local declared earlier in the
update. Its threshold stays in scope when the generated code evaluates the
constraint after applying staged transfers and before booking.

Writing the same endpoint on both sides is a compile error. A single transfer
whose endpoints resolve to the same stored attribute and key is rejected with
`QUANTUM_SELF_TRANSFER`, even for a zero amount. An update that aggregates
aliases across associated rows can net such a leg to zero when the same update
executes a nonzero transfer between distinct positions. Ordinary transfers
still check each statement independently. Different fields on the same object
remain distinct positions. Endpoints can also be elements bound by a participant
collection loop. An explicit APP conservation selection must include the field
of each endpoint. A shared field is listed once.

For a scalar played endpoint, native code defers a missing-player error until
a transfer needs that position. A false guard can therefore skip an absent
player. Two roles pointing at the same attribute and key share one before-value.
The ledger records their combined delta once and both views receive the result.

A transfer inside a for-each moves the amount for each element. Both endpoints
may be elements of two collections of one player (for example two roles over the
same stored position), or of one player collection. Each element is a distinct
position of the player's attribute, locked up front in attribute and key order,
and the loop's legs net as one group. Bounds are checked once on the net result of the command, not after each leg. Compile
rule `SPP_QUANTUM_LOOP_ENDPOINT` refuses endpoints that are not parameters or
elements of a loop over a participant collection parameter. A position keyed
twice is `QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED`.

### Choosing a position with `.one`

Instead of a nested loop and an `if`, a transfer names its two positions with
`coll[field == value && ...].one`. Each iteration takes exactly one element out of the
collection parameter by key, and the local is that element (an alias, not a copy).

```spp
quantum update moveSlip(Slip, Giving[], Receiving[]) {
    for (SlipLine line : slip.lines) {
        Giving source = givings[owner == slip.giver && kind == line.kind].one;
        Receiving target = receivings[owner == slip.taker && kind == line.kind].one;
        source.pieces -> target.pieces : line.units;
    }
}
```

The local may be a transfer endpoint. In a quantum update the key must hold for
exactly one element: none is `QUANTUM_MATCH_MISSING`, several is
`QUANTUM_MATCH_AMBIGUOUS`, and either rolls the whole transaction back instead
of skipping or repeating the line. A `.one` that is a transfer endpoint must key
every field that identifies one position (the table primary key, or the play key
of a role), or the compiler reports `PICK_KEY_INCOMPLETE`. Fields that every
element of the collection shares need not be keyed: when the scenario finds the
collection with a query keyed by them through a scalar argument of its APP
repository declaration (`repository held where (owner == key.owner) findHeld;`,
`findHeld(Slot key, Slot[] held)`), `givings[kind == line.kind].one` is enough.
If the compiler cannot see that, the fields must be keyed; the selection from a
collection that is not a parameter is refused by `SPP_QUANTUM_LOOP_ENDPOINT`.
`.first` and `.last` state which of several matches to take (in
collection order). A key whose value is null matches nothing. The collection is still
locked whole, sorted, before the body runs, so elements no line picks take part
in the lock order, and net bounds and `QUANTUM_SELF_TRANSFER` apply as in the
loop form. The local cannot be assigned (`PICK_REASSIGNED`). The compiler lowers `.one` to the for-each and match count it abbreviates.

Multiple statements express multiple transfers, each with its own amount.
APP chooses the conservation resource and the deployment transaction. Grouping
the calls in a scenario transaction makes the transfers commit together.

Acceptance covers the two generated movement directions, one evaluation of
the amount expression, and rejection of ordinary services, ordinary fields,
identical endpoints and a standalone state binding. The
cash-deposit application tests the generated services against a JDBC store.

The compiler change was developed from Basic `15a6db2`. The language
reactor passed 396 tests using
`mvn -o -B -f basic/pom.xml -pl lang -am test`. A freshly packaged
Basic CLI generated the cash repayment application, whose 41 tests
passed. These checks cover the Basic H2 profile.


## Compiler enforcement

P0-a rejects direct assignments and increments to quantum fields in SPP and
APP. Move the update into a quantum transfer. A scenario may call atomic
services. Calculate services may compose other calculate services. Read
collections in the scenario before iterating over them in a calculation.
Supply a scalar enum value as the rejection code of an SPP `require`.

P0-b exposes scenarios as front-end operations. Use
`GeneratedApp.execute` (tests), the generated `<App>Application` route or the transport entry
to invoke a scenario. Each invocation may enter one scenario.

For a staged migration, start the compiler JVM with
`-Dspp.rule.P0-a=warning` to report direct writes or
`-Dspp.rule.require-enum=warning` to report legacy string literals.
Each flag applies independently. Omit the flags to enforce both rules.


## Locking: hydration takes none

Finds that hydrate the participants of an updating service are plain snapshot
reads, in every transaction mode. They never issue `SELECT ... FOR UPDATE`, so
two scenarios that find the same positions in opposite order (teller A to B
and B to A, each finding the giver rows and then the receiver rows) cannot
deadlock in the database before they reach the quantum step. All locks are
taken after the finds, once per entanglement, in one sorted order:

- Quantum attributes: `QuantumConservationParticipant` re-reads and locks every
  position of the entanglement ordered by attribute and position key
  (`JdbcQuantumJournalStore`, select-for-update). The existence test of a
  played position locks its row in the same sorted pass (`lockPerformers`).
- Non-quantum facts: the write locks the row, then compares the
  `revision_token` read at hydration (`JdbcObjectRepository.prepareMappedUpdate`
  and `JdbcObjectSnapshotStore.updateRevision`). A fact changed by a
  concurrent transaction since the find is rejected with
  `PERSISTENCE_VERSION_CONFLICT`. A native serial step can repeat the read,
  calculation and transaction after rollback, subject to the
  [APP retry budget](app-query-and-persist.md).

Remaining `FOR UPDATE` sites and why they stay:

| Site | Why it stays | Deadlock |
| --- | --- | --- |
| Quantum value and journal rows (`JdbcQuantumJournalStore`) | The entanglement step itself | Sorted order |
| Played-position existence test (`QuantumConservationParticipant.lockPerformers`) | Pairs with the credit that opens a missing position | Same sorted pass |
| A repository query the APP declares `locked` | The application asked for it (`HydrationRule.readLocked`), for example find-then-assign | Possible if two scenarios declare locked finds in opposite order; declare it only on one scalar key |
| Row lock inside a write (`prepareMappedUpdate`, `JdbcObjectSnapshotStore.update`, `delete`) | Holds the row through the revision compare and the native write | Rows of one service are written in the service's order; two ordinary updaters of the same rows in opposite order can still deadlock, as quantum transfers cannot |
| Gapless serial counter (`GaplessCounterEngine`) | A locked `UPDATE v = v + 1` is the allocation | One counter row per request |

