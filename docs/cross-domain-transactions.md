# Cross-domain scenario transactions

A scenario may call the write atomics of several domains directly. Each provider domain publishes its own explicit
write atomic; there is no implicit persistence syntax, no pre-write check service and no version-field mapping.

## Preconditions

- Every operation goes through a service, inside a domain and across domains. Nothing (coordinator, AT adapter,
  scenario, test) writes another domain's tables directly; all writes are atomic service calls of the owning domain.
  This is what makes DB row locks (LOCAL) and the AT global lock (distributed) sufficient for isolation.
- No read-then-write. Writes are incremental commands (`balance = balance - 100`), so there is nothing to
  re-validate against a stale read. The provider atomic validates itself; a refusal fails the whole transaction.

## Semantics by mode

| Mode | One scenario transaction that spans domains |
|---|---|
| LOCAL | One JDBC transaction on the shared resource: writes of all domains and the quantum leg commit or roll back together. A failure in any atomic rolls back everything. Requires the domains to share the JDBC resource (`LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE` otherwise). Test: `CrossDomainLocalTransactionTest`. |
| QService composed | The existing QService-composed protocol: the quantum command settles first, then the writes of all domains in one local stage; a failure reverses the quantum command. Same transaction. |
| Distributed | Quantum conservation and an AT global transaction stay separate. The quantum settles first through the conservation service; the writes run as one AT global transaction; SAGA is the fallback between the two (reverse the quantum when the AT part fails, stop for recovery when the AT outcome is unknown or a rollback or reversal itself fails). |

## Code

Open Basic implements the LOCAL shape. The distributed shapes run with the closed module spp-distributed:
`TransactionEngineProvider` / `TransactionEngines` (appframe, `com.servpp.service.transaction.distributed`) remain the
public engine SPI; `DistributedTransactionPlanner`, `DistributedTransactionCoordinator`, the DTM engine and the parked
Seata adapter are in spp-distributed. See [EXT-5](../EXTENSION-CONTRACTS.md#ext-5-deployment-extensions).

## Open

`SeataAtTransactionEngine` is a skeleton, not yet production-capable: it needs DataSource proxying, xid propagation on
remote atomic calls, and a real TC. It only opens, commits and rolls back a global transaction and is tested against
a stand-in class. This stays a follow-up.
