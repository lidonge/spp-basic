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
| QService composed | The existing A-042 protocol: the quantum command settles first, then the writes of all domains in one local stage; a failure reverses the quantum command. Same transaction. |
| Distributed | Quantum conservation and an AT global transaction stay separate. The quantum settles first through the conservation service; the writes run as one AT global transaction; SAGA is the fallback between the two (reverse the quantum when the AT part fails, stop for recovery when the AT outcome is unknown or a rollback or reversal itself fails). |

## Code

`com.servpp.service.transaction.distributed` (appframe): `DistributedTransactionPlanner` chooses the shape from mode
and topology; `DistributedTransactionCoordinator` runs quantum, then AT writes, with the SAGA-style reversal and
recovery recording; `TransactionEngineProvider` / `TransactionEngines` are the pluggable engine SPI;
`SeataAtTransactionEngine` is a thin reflective adapter over Seata's TM API.

## Open

`SeataAtTransactionEngine` is still a skeleton: it only opens, commits and rolls back a global transaction and is
tested against a stand-in class. Resource enlistment (Seata-wrapped DataSource, xid carried on the remote atomic
call) and a real transaction coordinator are not implemented or exercised.
