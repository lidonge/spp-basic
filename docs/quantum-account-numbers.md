# Quantum account numbers (F7)

**Rule (owner, 12-10).** In QService the accounts are 0-based contiguous integers, so a space indexes its arrays
directly. A business account is a string with business meaning; the technical layer (APP/PHY) carries a pure
auto-increment technical account number alongside it. Commands address accounts by number: no string building and
no hashing of key text per operation inside QService.

## What carries what

| Layer | Carries | Where |
| --- | --- | --- |
| S++ | the business account (`positionId`, `code`, ...) | business source, unchanged |
| APP | which field is the business account of a quantum attribute | `quantumStore q { attribute Owner.qty account Owner.field; }` |
| Basic technical layer | business position -> technical account number, learned once per position | `SettlementQuantumAccessAdapter` (`accountNumbers`) |
| Command (SPI) | `QuantumMutation.accountNo` (0-based, `-1` = unknown) | `appframe/.../quantum/settlement/QuantumMutation.java` |
| Wire | `Mutation.slotHandle` = account number + 1 (0 = none, omitted from JSON) | spp-distributed `LogicalQuantumServiceCommand.Mutation` |
| QService | `LogicalQuantumMutation.slotHandle` -> typed lane `bySlot[number]` | QService `main` 3d054a2f |

The key text still travels. QService uses it to bind a position the first time and as the fallback when a handle is
absent or unknown. Positions whose number is known are addressed by array index and are not hashed.

## Where the number is born

Decision A-381: one store, one counter; the S++ application is a user of the space coordinator.

The number is the auto-increment binding number of the quantum store: QService assigns it when a position is
provisioned or imported (`InMemoryLogicalQuantumBindingRegistry`, starting at 0, never reused), and the coordinator
log replicates it with the binding. The application's technical layer asks once per position
(`QuantumSettlementService.accountNumber`; in-process `ObjectQServiceClient.accountHandle`, which binds the typed-lane
slot) and from then on carries the number alongside the business key.

Why the store's counter and not an APP-side database sequence:

1. **One counter for all domains.** In centralized mode one quantum store serves every domain. A per-APP database
   sequence would collide across domains, or leave gaps that break "0-based contiguous".
2. **One authority.** Positions are also imported or provisioned outside a Basic call (bulk import, the benchmark
   seeds, other domains). The registry has to hold the number anyway. A second counter in the APP database would
   need reconciliation after every restart and every takeover.
3. **No gaps.** A database sequence skips numbers on rollback and on sequence caching.

The APP still owns the mapping. It declares the business account field. The Basic technical layer keeps the number
next to the business key, and nothing in S++ sees it.

## The APP key

```app
quantumStore jobMovements {
    attribute BillPaymentAccount.balance account BillPaymentAccount.positionId;
    attribute BillPaymentLeg.clearing account BillPaymentLeg.positionId;
}
```

`account Owner.field` names the business account of the attribute's positions. The field must be a scalar,
non-quantum `String` or integral field of the attribute's own type. The generator then emits
`.accountKey("field")` after the attribute's `conserveArgument`. At run time the participant reads the field
directly, so no role-identity resolution (performers, contract composition, APP DDL keys) runs for that position.
The field's text is the position's business key.

Semantics: the declaration says that this field is the account. When the role would otherwise take its identity
from a performer, the declared field wins. Declare the key only where the field really is the account key. Usually
that is the table's single-column primary key, as in CardDemo. Without the key, the generated code is unchanged.

## Store support

| Store | Account numbers |
| --- | --- |
| QService, `transport = "inprocess"` | yes: handle from the typed lane |
| QService, HTTP | not yet: the client answers "unknown", so commands carry the key text alone (unchanged behaviour). A bind or provisioning reply that returns the handle is the follow-up. |
| Community / JDBC journal, TCC | no: `accountNumber` answers -1, unchanged |

A number is cached only when the store answered one. A position the store does not know yet is asked again on its
next command.

## Open

- **Generation check before handles travel.** A handle must carry a generation check before it is sent over HTTP
  or kept across a QService restart. Today the lane resolves `bySlot[number]` without comparing the key text, which
  is safe only in-process, where Basic caches the number under that same key and QService keeps its bindings. A
  handle that crosses a process boundary, or outlives a re-numbered registry, needs a registry generation (epoch)
  that the lane checks before it trusts the index.

## Measured

CardDemo billpay, single caller, H2, QService in-process, 10,000 spread positions. See the F7 report for the
interleaved A/B and its hardware line.
