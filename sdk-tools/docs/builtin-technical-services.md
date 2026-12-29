# Built-in technical services and paid-edition extensions

This manual describes the official implementations in the current
`1.0-SNAPSHOT` source tree. It covers configuration and integration contracts;
it does not distribute their implementation source or change their licenses.
Use it alongside the [SDK user guide](user-guide.md).

S++ keeps business behavior in SPP. APP selects technical policies and PHY binds
concrete implementations. The open basic SDK exposes extension interfaces and
retains basic optimistic concurrency. The official implementations below are
separate paid-edition components; customers may supply their own implementations
through the public interfaces.

## Capability map

| Facility | Official component | Activation/control | Basic edition |
| --- | --- | --- | --- |
| Remote update request idempotency | `appframe-enhanced` | `idempotency` plus eligible remote context | Public request-coordination interface |
| User duplicate submission protection | `appframe-enhanced` | `duplicateGuard` plus APP scenario `duplicate` declaration | Custom provider possible |
| Invocation logging | `appframe-enhanced` | Explicit APP/PHY interceptor binding | Custom `TechnicalService` possible |
| Property change tracking | `generator-enhanced` + `appframe-enhanced` | `propertyTracking`; regenerate models | Public model-extension contracts |
| Partial-update field selection | `appframe-enhanced` | `partialUpdate`; update `before` interceptor | Full-field updates; custom selection possible |
| Native MyBatis writes | `appframe-mybatis` | PHY `nativeUpdateExecutor` | Basic JDBC native writer |
| Automatic update scheduling | Public `appframe` (Community, default) | APP `ordinaryUpdates: PARALLEL` | Included: official scheduler runs updates in parallel; replaceable via `UpdateSchedulingProvider` |
| Seata transaction integration | `appframe-seata` | Deployment/resource configuration | Public transaction interfaces and local runtime |
| Basic optimistic conflict protection | Public `appframe` | `optimisticConcurrency`, enabled by default | Included; independent of paid optimizations |

“Built-in” means supplied by the selected official distribution. A policy flag
does not download, license or instantiate an implementation that is absent from
the classpath. A paid subscription alone does not configure a database or Seata
server. Check the actual generated dependency list and runtime assembly.

## Installation and extension points

Commercial Maven coordinates use group `com.servpp` and the matching SDK version:
`appframe-enhanced`, `generator-enhanced`, `appframe-mybatis` and
`appframe-seata`. Obtain them through the authorized commercial distribution or
build them in the private commercial workspace. They are not modules of the
public basic source export.

The member CLI assembles its enhanced generator and records the selected runtime
extensions in the generated POM and `spp-generation.json`. For a custom Maven
pipeline, add the required runtime dependencies to the application, for example:

```xml
<dependency>
  <groupId>com.servpp</groupId>
  <artifactId>appframe-enhanced</artifactId>
  <version>1.0-SNAPSHOT</version>
</dependency>
```

Tracking generation additionally requires the extension in the **generator
plugin's** dependencies. Merge this fragment into the generator plugin already
configured by your project; it does not replace its execution or output settings:

```xml
<plugin>
  <groupId>com.servpp</groupId>
  <artifactId>generator</artifactId>
  <version>1.0-SNAPSHOT</version>
  <dependencies>
    <dependency>
      <groupId>com.servpp</groupId>
      <artifactId>generator-enhanced</artifactId>
      <version>1.0-SNAPSHOT</version>
    </dependency>
  </dependencies>
</plugin>
```

Regenerate the models and package the matching runtime. Merely adding
`generator-enhanced` to an application's ordinary dependencies does not install
it in Maven's plugin classloader.

Not every facility is a method interceptor. Logging and field selection use
`TechnicalService`; request coordination, model generation, update scheduling,
transaction adapters and native writes use their corresponding public contracts.
ServiceLoader providers must be registered under their interface names in
`META-INF/services`. Avoid installing competing providers for the same extension
point; provider discovery is not a priority-selection mechanism.

To substitute your implementation, disable the relevant official policy or
remove the optional official binding/component, then configure your provider.
Preserve its public protocol, including failure handling and transaction
ownership. The basic SDK's
[custom-service example](../samples/custom-services/README.md) demonstrates a
complete explicit APP/PHY binding without any official enhanced dependency.

## APP system-service switches

Place this block at domain level in APP:

```app
domain ledger;

system services {
    idempotency: true;
    duplicateGuard: true;
    propertyTracking: true;
    partialUpdate: true;
    optimisticConcurrency: true;
}
```

All five switches default to `true`, independently. Their effect still depends
on the implementation installed and the type of call. Invocation logging is
explicitly bound; automatic scheduling has its own transaction policy. Neither
is an extra member of this five-switch block.

| Switch set to `false` | Effect |
| --- | --- |
| `idempotency` | Disables official request coordination for otherwise eligible remote service update calls |
| `duplicateGuard` | Disables official user scenario duplicate submission protection |
| `propertyTracking` | Stops generated model change tracking for the domain; regenerate models |
| `partialUpdate` | Uses complete ordinary-fact updates instead of official field selection, including explicit nulls |
| `optimisticConcurrency` | Disables automatic optimistic revision protection; this is a correctness choice, not an optimization switch |

Disabling tracking does not automatically disable partial updates: when a read
baseline exists, the official partial-update service can compare the untracked
model against that baseline. Disabling both tracking and partial updates still
leaves basic optimistic protection enabled unless explicitly disabled.
Existing explicit version conditions and quantum constraints retain their own
semantics. The legacy APP `propertyTracking: false;` spelling remains an alias;
do not also declare the same setting in `system services`.

## Remote request idempotency

Request idempotency identifies an invocation by trusted caller identity, a
stable request serial number and target service. A completed retry replays the
original output and result. Reusing the identity with different input is a
protocol error (`REQUEST_ID_REUSED`). It does not identify two different business
operations merely because their JSON happens to be equal.

| Invocation | Official request behavior |
| --- | --- |
| JVM-local call | No separate remote request registration |
| Remote SERVICE ordinary update with independent commit | Request coordination when enabled |
| Remote SERVICE update scenario | Entry request coordination; its transaction stages retain their own rules |
| Remote SERVICE query, calculate, check or read-only scenario | No update-request idempotency |
| Update carrying a managed XA/AT transaction context | Handed to the transaction carrier's branch/call protocol |
| Remote USER scenario with a `duplicate` declaration | Scenario duplicate guard, described below |

An independently committed remote update may use a local transaction containing
several SQL statements. “Independent” does not require JDBC `autoCommit=true`.
Omitting APP transaction mode does not imply autocommit or SEATA_AT.

The ingress must establish the trusted LOCAL/REMOTE and USER/SERVICE context.
Business JSON cannot promote itself to a trusted service call. Internal calls
run as LOCAL so that every nested method does not register the same request
again. `RemoteServiceIngress` accepts a caller identity established by the
transport/gateway, rather than treating a self-reported HTTP header as proof of
identity. Keep the original serial and original input for transport retries;
a new serial represents a new invocation.

The official provider atomically claims a request, executes or replays it, then
records its result using transaction evidence. A claim token prevents an old
executor from completing a later claim. A running or uncertain request must not
be re-executed just because its clock-based retention period elapsed. If business
commit succeeded but saving the response failed, the outcome needs recovery;
the failed response write does not prove business rollback.

### Retention and storage

APP can declare application request defaults:

```app
requests {
    idempotency retention 3 days;
    duplicateWindow 5 seconds;
}
```

These are the defaults when omitted. Retention is measured from a **determinate
completion**. Running, partially committed and recovery-required work cannot be
released solely by TTL. After completed-result retention expires, do not blindly
retry an old financial or inventory operation as a new request; inspect its
business receipt.

In the PHY global configuration, `requestIdempotencyAdapter` selects `"memory"`,
`"jdbc"` or a custom `RequestIdempotencyStore` implementation class. Place it directly inside the selected PHY block, outside any backend or
repository declaration:

```phy
phy {
    config requestIdempotencyAdapter = "jdbc";
}
```

Memory storage lasts only for the owning JVM. JDBC uses durable technical tables
and short transactions for claims/results; these do not replace the SPP business
transaction. Custom stores must preserve atomic claims, replay, ownership and
uncertain-outcome protection. Absence of a provider is not evidence that a basic
application is automatically request-idempotent.

## Scenario duplicate submission protection

This guard applies only to **REMOTE + USER scenario entries** that have an APP
`duplicate` declaration. It does not apply to ordinary atomic updates, and
service-to-service calls use their own request identity protocol.

The following fragment can be used with the ledger persistence example's
`reviseRecord` scenario. Merge it with that domain's local scope rather than
adding a second ambiguous default scope:

```app
scope {
    local {
        duplicate key(Entry.code)
            facts(Revision.note, Revision.amount) window 5 seconds reviseRecord;
    }
}
```

The key identifies the short-lived operation slot; `facts` fingerprints the
business inputs that must agree for a duplicate. Include every input relevant to
the declared operation. A changed fact under the same protected slot is a
conflict, not permission to replay a different result. The per-entry window
above overrides `duplicateWindow`; the window begins at completion. After the
window, a new operation must still satisfy the SPP business checks.

Web ingress uses a browser identifier to scope duplicate handling and
`X-SPP-Request-Serial` for the click's serial. A browser cookie is not an
authenticated customer identity. Authentication and business authorization
remain the host application's responsibilities.

Web ingress status codes separate business answers from infrastructure. A business rejection keeps its 4xx status
and its SPP code. A request body that cannot be decoded (bad JSON, an unknown enum code) answers `400`; do not retry it. `503 SPP_INFRA_UNAVAILABLE` means a store, peer domain or coordinator could not be reached
while the request ran, including a quantum command the service reports it never received, or a QService space
coordinator that is retiring; the failed step did not take effect, but work the same request already committed on its
own is not rolled back. `503 SPP_OUTCOME_UNKNOWN` means the attempt may have taken effect or may still be completing,
for example while a saga compensation is in flight. Both carry `Retry-After` and `"retry": "same-request-key"`, which
only says that a resend must carry the same request key (the caller plus `X-SPP-Request-Serial`); it does not make the
resend safe. A resend meets the earlier attempt only when the scenario's requests are protected (see above) and it
carries the same caller and `X-SPP-Request-Serial`; otherwise it may run again, so check the business result first. A quantum service command that was sent but got no answer the client can rely on (a timeout or a broken
connection after the request left, a reply that cannot be read, or the service reporting the result in doubt) also
answers `503 SPP_OUTCOME_UNKNOWN`: the transaction is not compensated automatically, the failure facts carry
`TransactionOutcome` `UNKNOWN` and `RecoveryStatus` `RECOVERY_REQUIRED`, and the participants are not restored. A retry can meet the earlier attempt only
when the caller sent `X-SPP-Request-Serial`; without it each attempt carries a new key. A JSON processing failure
inside the service (for example stored data that cannot be read, or a reply that cannot be written) answers `500` with
`"error": "INTERNAL_ERROR"` and no `Retry-After`: it is a data or programming error on the server, and the same
request will not succeed by being retried. A call to another domain that was executed there but whose result cannot
be used locally answers the same `500`. The attempt may already have taken effect (a reply is written after the
transaction committed); if the caller does send it again, it uses the same request key. Unclassified failures also answer
`500` with `{"error":"INTERNAL_ERROR"}`. The server logs the exception. See the
[upgrade note](user-guide.md#upgrade-note-unclassified-service-failures-now-answer-500).

Record-level value interceptors (`intercept Entity { insert: service -> field; }`, serial numbers and context
identifiers) are described in the [user guide](user-guide.md#technical-values-serial-numbers-context-identifiers-and-interceptors).

## Invocation logging and interceptor lifecycle

Bind the supplied logger explicitly:

```app
technical services { invocationTrace; }
intercept services {
    before: invocationTrace;
    after: invocationTrace;
    failure: invocationTrace;
}
```

```phy
phy {
    technical service invocationTrace {
        implementation: "com.servpp.service.technical.InvocationTraceService";
        config logger = "spp.invocations";
    }
}
```

The logger uses `java.util.logging`. It emits the phase, service, kind, call mode,
origin, caller, request serial, elapsed microseconds and business result. The
`logger` configuration is optional and defaults to `spp.invocations`; unknown
configuration keys are rejected. It does not serialize participant contents,
but failures can include exception messages/stack traces. Configure access and
retention for the application's actual log output.

Remove this binding to turn it off, or bind your own implementation. No extra
SPP logging statements are needed.

| Phase | Meaning |
| --- | --- |
| `before` | Before the business method; supported technical policies may reject, select fields or supply a controlled replay result |
| `after` | Normal method return; inspect the business result as well as transaction ownership |
| `failure` | A propagated technical exception; not an automatic declaration that all work rolled back |

An outer synchronous scenario that owns a transaction returns after its own
successful commit. An inner service's `after` may run while the caller's
transaction is still open. A multi-stage SAGA also does not turn every `after`
into a global atomic commit. Local updates must not commit an enclosing
transaction from an interceptor.

Observation failures are diagnostic by default. Critical technical services can
propagate failures; the official partial-update selector is critical. Custom
services must be safe for their runtime lifetime and concurrent invocations.
Use the public transaction protocols for commit/recovery work rather than
inferring it from logging callbacks.

## Property tracking, partial updates and optimistic concurrency

These are three separate responsibilities:

1. **Tracking** records changes to generated models without adding business
   properties to SPP, OpenAPI or serialized participant JSON.
2. **Partial-update selection** determines the ordinary stored fields to write.
3. **Optimistic protection** checks the read revision before accepting a write.

Official tracked models record setters and generated collection helpers and use
read baselines to cover nested/collection mutations and explicit nulls. Framework
loading establishes a clean baseline; technical assignment is not a business
modification. Rebuild generated models when changing the tracking policy.

The official `PartialUpdateService` runs before eligible local atomic updates.
It takes existing change evidence, or compares an untracked participant with its
original read baseline, and selects field paths. It does not take its first
“before” snapshot after the business has already changed the object and pretend
that snapshot represents the original database state. Inserts or arguments
without a read baseline do not acquire fabricated delta evidence.

The repository then filters selections through APP mappings and ownership rules.
Keys, unrelated participants and inherited facts do not become writable merely
because a technical service selected their names. Native-table writes can update
selected columns; a JSON snapshot store still writes its merged serialized
snapshot. Partial selection does not promise physical column updates on every
storage backend.

The read revision is compared atomically at persistence time. Two requests that
read the same revision still conflict even when they modify different fields;
this is not automatic conflict merging. With partial updates disabled, complete
ordinary facts, including nulls, are written under the same optimistic check.

After a successful write, the transaction's working baseline can advance for
subsequent writes. Final tracking cleanup follows actual commit; rollback and
savepoint rollback restore the appropriate technical baseline. A normal
interceptor `after` is not sufficient evidence for cleanup.

### MyBatis native update adapter

With `appframe-mybatis` on the runtime classpath, add these entries to the
project's existing `jdbcObjectRepository` PHY repository:

```phy
config appDdlTables = "true";
config nativeUpdateExecutor = "com.servpp.service.repository.mybatis.MyBatisNativeUpdateExecutor";
```

The repository validates fields and table/key mappings before calling the
adapter. The adapter uses bound values and borrows the already enlisted
connection. It must not commit, roll back or close that outer connection, and
requires an active transaction rather than autocommit.

In this path, revision CAS occurs in the authoritative snapshot table, followed
by the native-table write on the same connection and transaction. A conflict
prevents the native update; a native write failure rolls back the snapshot CAS.
An empty field set does not produce an invalid empty `SET` clause. This guarantee
does not automatically apply to arbitrary handwritten Mapper XML elsewhere.

## Automatic update scheduling

Select scheduling separately from transaction mode, for example in an existing
application deployment:

```app
application basicLedger {
    environment develop {
        deploy ledger;
        transactions {
            mode: LOCAL;
            resource: ledgerResource;
            ordinaryUpdates: PARALLEL;
        }
    }
}
```

`ledgerResource` must already identify a compatible PHY backend. `SERIAL` is the
APP default. When APP requests `PARALLEL`, S++ Community runs automatic updates
in parallel by default with the official scheduler (`OfficialUpdateScheduling`
in the open `appframe`); no extra component is needed. To replace it, register
exactly one `UpdateSchedulingProvider` under
`META-INF/services/com.servpp.service.transaction.UpdateSchedulingProvider`; two
registered providers fail with `UPDATE_SCHEDULING_PROVIDER_AMBIGUOUS`. Explicit
SPP parallel constructs retain their own semantics.

Automatic grouping applies only to contiguous runs of unannotated ordinary
updates. A check or calculation between two updates is a barrier: the updates
before it finish, it runs, and only then does the next run start, so updates on
either side are never parallelised across it. Keep checks and calculations
before or after the update run; interleaving them disables parallelism at that
point, and the compiler warns with `SPP_PARALLEL_UPDATES_INTERLEAVED`. Queries,
conditionals and nested or `REQUIRES_NEW` boundaries are barriers too.

Explicit groups are honoured exactly. An explicit `serial { }` group inside a
transaction is never parallelised and is a boundary: automatic grouping never
reorders or merges updates across it. An explicit `parallel { }` group runs its
members concurrently whether or not APP requests `ordinaryUpdates: PARALLEL`
(it is not accepted inside a `transaction { }` block). For example, with
`ordinaryUpdates: PARALLEL`:

```spp
transaction {
    updateFirst; updateSecond;        // automatic run: in parallel
    serial { updateThird; }           // explicit group: serial, a boundary
    valid;                            // check: a barrier
    updateFourth;                     // runs alone after the check
}
```

The official scheduler operates on prepared built-in ordinary updates. Quantum
work completes first within the applicable prepared segment. Updates touching
the same participant remain ordered. Queries, calculations, checks, branches and
independent boundaries prevent arbitrary reordering across business preparation.
All started tasks must finish before the owner commits or begins recovery.
Sharing one JDBC connection still serializes access to that connection; enabling
parallel scheduling is not a promise of parallel SQL on it.

Grouping a SAGA's local work into one transaction and scheduling its writes
concurrently are separate decisions. A serial group can still commit once.

## LOCAL, SAGA, AT and XA

SPP defines the source transaction boundary. APP/PHY choose how compatible
resources realize it. Explicit APP deployment modes include `LOCAL`, `SEATA_AT`
and `XA`. With no explicit override, resource topology selects LOCAL where one
local transaction is possible, otherwise SAGA. Do not assume an omitted setting
means SEATA_AT, and do not invent an explicit `mode: SAGA` configuration from the
runtime strategy's name.

| Strategy | Current integration responsibility |
| --- | --- |
| LOCAL | One local commit/rollback for work enlisted in the same transaction resource |
| SAGA | Coordinated independently committed stages and compensation/recovery evidence |
| SEATA_AT | Managed branch participation and recovery through Seata AT facilities |
| XA | Managed XA branch lifecycle and coordinator/resource-manager recovery |

With the built-in LOCAL JDBC runtime, a transaction and its joined
`REQUIRED` work share one quantum settlement boundary. In each straight-line
segment, the compiler schedules quantum updates ahead of independent built-in
saves. A save stays in source order when moving it would cross a call that
shares a participant or storage type. This includes APP aliases and played
quantum positions. Reads and calculations keep their relative order, so each
quantum update receives its prepared inputs. Checks, branches, explicit
execution groups, and independent boundaries retain their control flow.

The runtime applies pending quantum changes and checks their bounds on the
owning JDBC connection before the next ordinary write. An ordinary write that
uses quantum results runs serially after the ready quantum work. A bound
rejection takes precedence over a failure in a subsequent ordinary write.
The outer transaction commits the quantum values, journal, and ordinary
writes together. A later failure rolls them all back.

The official Seata adapter integrates Apache Seata 2.5.0. Seata itself retains
Apache-2.0; the paid component is the S++ integration and associated distribution
and support, not exclusive ownership of Seata.

A prepared SAGA segment can group local A and local B sharing the same actual
resource even when a remote C appears between them, subject to preparation and
barrier rules. It is not an unconditional “every local call in the whole scenario
is one transaction” rule. Resource-object identity and compatible execution
context matter; matching URL strings alone do not establish a shared connection.
The native Seata SAGA stage coordinator currently executes stages sequentially;
it does not promise optimized parallel stage execution.

Managed AT/XA updates carrying a transaction context are routed through
`DomainTransactionCarrier`, including stable same-branch call receipts. Missing
managed-call support fails explicitly (`DOMAIN_MANAGED_CALL_PROTOCOL_REQUIRED`).
Setting an enum without establishing the actual managed context does not bypass
normal remote request protection. The transaction controller handles its branch
retries; SPP does not add a duplicate business ledger for those retries.

### DTM saga coordinator (open, in Basic)

A PHY backend selects the saga engine like any other technical service:

```
backend database {
    adapter localJdbc;
    coordinator dtm;
    config dtmServer = "http://dtm:36789";
    config dtmCallbackHost = "app-host";        // how DTM reaches this node's branch ingress
    config dtmRetryIntervalSeconds = 10;        // DTM retry policy: interval, doubled by DTM on each retry
    config dtmTimeoutToFailSeconds = 35;
    config dtmStoreDatasourceUrl = "jdbc:...";  // durable barrier and compensation evidence (default: in memory)
}
```

`SagaTransactionGroupCoordinator` is implemented as a thin adapter over DTM's saga HTTP API
(`DtmSagaTransactionGroupCoordinator`; no dtmcli dependency). Each source stage is one DTM branch. DTM owns the
durable branch log, retry with backoff, resumption after a crash and idempotency keys; the adapter runs the stage and its
technical compensation when DTM calls the branch ingress, behind a durable barrier keyed by (gid, branch, op) that gives
DTM's semantics: replay of a finished call is a no-op, a compensation for an action that never ran is empty and suspends a
late action, a refused stage is never compensated. A quantum stage compensates through the committed boundary reversal; a
record stage through its declared `compensate(...)`; an external update through its `remoteCompensate(...)`. The
compensation evidence is persisted, so after a crash any node resumes the compensation. A stage outcome that is not known
(`UNKNOWN`) stops the saga without compensating anything and needs manual recovery. A forward action cannot be resumed
without its request: after a crash DTM rolls the saga back. Selecting a saga engine makes the environment a distributed
SAGA environment (LOCAL is one local transaction). The in-process coordinator remains the default.

Layers. Layer 1 is the technical compensation above; business SPP carries no compensation plumbing. Layer 2 is business
compensation written in SPP (`transaction { } fail { }`); APP only flags `irreversible` on a remote atomic (scope `remote
{ irreversible x; }`): the engine never compensates it, a transaction that can fail after it must have a `fail` block
(compile error otherwise), and `remoteCompensate` is not allowed on it. Every other external update is eligible for layer 1
when it declares `remoteCompensate`, and a remote update may be a stage only when the selected engine has remote-branch
support. Advice: run local domain transactions first and external calls last; a lint warning
(`SPP_EXTERNAL_BEFORE_LOCAL`) says so. Extension hook: `ScopeMetadataProvider.isIrreversibleExternal()` may also be
supplied by an adapter or by the external system's own declaration (protocol not defined yet).

Handled business compensation: when the `fail` block handled the failure after the technical layer restored the boundary
(nothing committed, or the committed stages reversed), the scenario call completes and the contract reports `Status =
FAILED`, `Handled = true`, with the failure facts (`RecoveryStatus` `ROLLED_BACK` or `REVERSED`). This holds in LOCAL and in
QService composed mode alike.

A usable AT/XA deployment also needs a compatible coordinator, datasource/resource
adapter, transaction context propagation, persistence schema and recovery
operations. Do not treat adding the JAR or selecting the APP mode as a completed
production installation. Current local tests cover H2 effects and protocol
integration; real TC deployment, production database proxies, XA prepare/recovery
and multi-node failure recovery need environment-specific acceptance.

## Operational acceptance checklist

Before relying on a selected facility, verify its observable outcome:

- Retry an eligible remote update with the same serial/input: one business effect
  and a replayed determinate result. Change input under that identity: reject it.
- Double-submit a declared user scenario: protect it within the completion window;
  do not apply the user guard to an ordinary atomic update.
- Disable tracking/partial selection: verify complete writes and continued
  optimistic conflicts, including explicit nulls.
- Fail a native write: verify both snapshot and native data roll back together.
- Interrupt after commit but before response persistence: retain uncertain work
  and recover from evidence rather than blindly rerunning it.
- For distributed modes, verify actual database and coordinator states across
  process/network failures, not just mock call counts or success logs.

Use the application's business receipt and runtime recovery evidence when the
transaction outcome is pending. In particular,
`SOURCE_SAGA_COMMIT_EVIDENCE_REQUIRED` means evidence is missing; it is not an
instruction to clear the receipt and resubmit the business operation.

The [validation note](tutorial-validation.md) distinguishes the examples executed
for this manual from capabilities checked against implementation and existing
tests. No production distributed deployment is certified by this documentation.

## Structured S++ execution traces

Appframe writes structured execution traces to the `spp.invocations` logger
when a domain opts in through PHY.

```phy
phy {
    config executionTrace = "full";
}
```

The default `off` collects no execution events. It logs a one-line business
rejection and a full S++ stack for an exception. Use `failures` for full
rejection stacks, or `full` for stacks and execution events. Full stacks use
the generated JSR-45 maps and include the failing condition and participant
values when available. Set `-Dspp.trace.javaFrames=true` to include Java
frames in runtime logs.

A native `.spptest` request
always captures a trace and writes a `*.spptrace.json` file under
`target/spp-traces`. Failed assertions include the most recent request's
trace. Open a trace file in S++ Tools for VS Code and follow a step's source
link. Paths resolve from the module's S++ source root, normally `src/main/spp`.

Native tests bound each request's trace by counting steps, JSON values and
long strings. If the next step exceeds the limit, the trace records a
`truncated` step at that location, stops taking snapshots and still records
the scenario outcome. Comparisons cover the recorded steps. The limit applies
to test diagnostics only. Each request gets a fresh budget, and the runner
keeps earlier requests on disk when building or comparing a passing baseline.

Events carry S++ service names, source locations, participant values at
entry and exit, branch and check outcomes, repository keys and row counts,
and quantum transfer amounts and balance changes. A transfer event
describes execution inside the transaction. The scenario outcome indicates
whether the request completed. Existing transaction records remain the
source of commit evidence. Parallel steps appear in submission order.

Cross-domain calls through the generated domain HTTP transport propagate a
single trace ID. For a full trace across separate apps, enable `full` in both
the caller and provider PHY files. The authenticated provider returns its
steps as invocation diagnostics and they appear under the originating trace.
These records can contain business facts. Route and retain them accordingly.

Petstore lets the shop and product domains choose their levels independently.
The shop reads `spp.petstore.entry-trace`, and the product domain reads
`spp.petstore.trace`. Both default to `off`.

### Compare two traces

Run `spp trace diff EXPECTED ACTUAL` with two exported trace files. It
reports the first difference in logical step order, including the
participant field or other value that differed. Trace IDs, source-line
movement and decimal scale are ignored. The command exits with 0 on a
match, 1 on a divergence and 2 for an invalid invocation or trace file.

A passing native test saves the expected trace for each request in
`target/spp-traces/expected`. When that test case fails later, the assertion
report compares its actual requests with that passing run. Keep the
directory between runs to retain the baselines, or use Maven property
`spp.test.trace.directory` to choose another location. Add
`--java-frames` to `spp test` when the generated Java stack is needed.

Java integration tests can pass the same request to `TraceDiff.compareDeployments`
with a callback for each deployment. Each callback should construct fresh
participants against equivalent data, and return a trace via
`ExecutionTrace.capture()` or an exported trace. Petstore runs a catalogue
request against H2 with local calls and over authenticated domain HTTP.
