# NGR extension points (C0 contract)

Status: C0, 2026-12-12. Owner: NGR core owner/integrator. Plan: `~/sppj/decisions/no-generic-runtime-plan.md`
(epyc `~/sppj/latest/plans/no-generic-runtime-plan-zh.md`). If this file and the plan differ, the plan wins; tell the
integrator so this file is fixed.

Rule (owner, 12-12): every behaviour is emitted by the generator from S++ + APP/PHY. No fallback path, no switch,
no Proxy / Method.invoke / Field.get|set, no runtime reading of `META-INF/spp/*.properties` to decide behaviour,
no per-request participant/plan construction from metadata.

## 1. Where each slice edits (generator side)

All runtime-facing emission lives in `lang/src/main/java/com/servpp/lang/emit/native_/`. Each slice owns exactly
one class. `SppService`/`SppDomain` keep only the mustache hook getters, as one-line delegations
(`public String getX() { return QuantumEmit.x(this); }`).

| Slice | Class | Owns (current mustache hooks / generator areas) |
|---|---|---|
| S1 quantum | `QuantumEmit` | `quantumConservationImports`, `quantumConservationParticipantMethod`, `quantumServiceMetadataInterface/Method`, `quantumExecutionRequirementStatement`, `hostedPush*`, `pushdownBudgetStatement`, `pushdownTransferCompletion`, quantum attribute/group collection, quantum bounds expression, direct quantum method |
| S2 tx/scenario | `TxEmit` | `scenarioBodyJava` (block executor, transaction groups, try/conditional, scheduling order), `straightScenarioMembers`, `straightCalculateMethod`, `transactionModeName`, `transactionResourceIdLiteral`, scenario/direct paths |
| S3 repository | `RepoEmit` | `persistenceInterface`, `persistenceRuleMethods`, `persistencePreparationStatement`, `persistenceCompletionStatement`, `defaultPersistenceStatement`, `defaultQueryResponseStatement`, `objectSnapshot*`, repository hydration rules, `businessNumberAssignmentStatement`; generator `StraightTableGenerator`, `DDLGenerator` table helpers |
| S4 roles/accessors | `RoleEmit` | `localServiceBindingStatement`, `localDelegateMetadata*`, `roleHydrationStatement`, `roleBindingCompletionStatement`, `playCodeTables`, `arrayRetirement*`, `calculationMetadata*`, `calculationAssignmentsMethod`, `SppRoleMapper` emission |
| S5 interception/trace/idempotency | `InterceptEmit` | technical interceptor methods (b*p bindings), `traceMetadataJava`, `idempotencyInvocationCondition`, `declaredIdempotencyMethods`, `scopeMetadataMethods`, `generatedServiceKind*`, `responseHeader*` |
| S6 saga/TCC/remote/backend | `DistEmit` | `tcc*`, `compensation*`, `remoteCompensation*`, `sagaTransactionCall*`, `scenarioServiceInterfaces` |
| S7 bootstrap/catalog | `AppWiringEmit` | `<App>Application` emission (see §3); `OpenApiGenerator` properties-catalog emission (lines ~366-870) moves here when S7 replaces it |
| S8 spptest/examples | `TestEmit` | `.spptest` → JUnit emission, generated provider fakes, fault injection classes |

C0 move (done): 198 methods moved out of `SppService` into the six `*Emit` classes as `public static` methods taking
`SppService self` first (generated sources byte-identical on petstore, bank-deposit, custom-services, tutorial,
credit card, CardDemo — 6,834 files, `diff -r` = 0). `SppService` keeps one-line delegating getters for every hook
and for helpers still called by model code. To make the move mechanical, the model state the emitters read was made
`public` (fields such as `serviceBody`, `scopeItem`, `declaringDomain`, `playQueries`, `directPlanSteps`) together
with `PlayCodeBinding`, `SppService.PlayQuery`, `SppService.DirectPlan` fields, `UnusedParticipantWarnings.expression`
and `SppDomain.retirementScope`. Slices may move emitter-only state (e.g. the straight/direct caches, owned by S2)
into their class. `SppDomain` holds validation only; the domain-level runtime catalog is emitted by
`generator/.../OpenApiGenerator` (properties, lines ~366-870), owned by S7 (`AppWiringEmit` lives in `lang` and
cannot reference the generator module; S7 moves what it needs).

Conflict rule: edit only your class and the template placeholders of your hooks. Adding a hook = one new one-line
getter in `SppService` (append it next to its siblings) plus your placeholder in the template; that is the only
allowed shared-file edit and it is additive. Generator-module templates (`generator/src/main/resources/*.mustache`)
are shared: change only lines that carry your hooks; restructure of `service.mustache`/`scenarioservice.mustache`
as a whole belongs to S2 (scenario) and S7 (wiring) and is merged in plan order.

## 2. Generated-service contract (what replaces the participant protocol)

Today a generated service hands the runtime metadata objects (`getTransactionParticipant()` building a
`QuantumConservationParticipant` per call, `ScopeMetadataProvider`, interceptor `Binding` lists) and the runtime
(`DefaultTransactionManager`, `SourceTransactionPlan`, `JdbcQuantumJournalStore`, `ExecutionTrace`) calls back:
`beforeExecute`, `setArguments`, `getRecords`, `afterExecute`, commit/rollback. That protocol is removed. Target:

* Every generated service is a plain final class with constructor-injected fields: the `DataSource` (PHY), the
  typed callee services it calls, the bound technical services, and the spp.lib stores it uses. No
  `DefaultServiceContainer.getInstance().getService(...)` lookups, no casts from `Object... params`.
* Every service gets a typed body method that takes the open transaction:
  `void $body(LocalTx tx, <Req> arg)` (atomic) / scenario bodies call callees' `$body` directly with the same `tx`
  when the S++ transaction block encloses them. Propagation, grouping, serial/parallel order and REQUIRES_NEW
  boundaries are decided at generation time; each boundary becomes its own `try (LocalTx tx = ...)`.
* The per-request transaction handle is `com.servpp.service.ngr.LocalTx` (appframe, landed in C0, §4): one
  JDBC connection, lazily drawn transaction id, `commit()`, `close()` = rollback-if-not-committed, outcome
  reporting identical to `JdbcTransactionScope.execute`, and `onRollback(Runnable)` for per-request data restores
  (request write-backs). It decides nothing from metadata.

Emitted order inside one entry method (each bracket is the owning slice; code is present only when the S++/APP fact
exists — no binding, no code):

```
public <Resp> execute(<Req> arg) {
  [S5] trace enter (APP trace level is a generation-time constant; off = no code)
  [S5] bound technical services: before(...) direct calls
  [S5] idempotency / duplicate guard (enabled + key field are constants)
  try {
    [S4] role hydration / binding: direct Mapper*/getter/setter calls
    [S2] per S++ transaction block, in source order:
      try (LocalTx tx = LocalTx.begin(dataSource)) {
        [S3] typed DAO reads/locks on tx.connection() (constant SQL)
        calculate bodies (direct calls)
        [S1] quantum update: static final plan constants; one-statement value lock; arithmetic; bound checks
             (error codes verbatim); journal rows; settle; request write-back + tx.onRollback(restore)
        [S3] typed DAO writes / snapshots (typed copy/restore)
        [S1] commit-time group conservation check
        [S6] saga log row (APP saga) / TCC try
        tx.commit();
      } catch (BusinessTransactionRejection r) {
        [S2] rejection -> scenario result tail (BusinessChecks), rollback already done by close()
        [S6] compensation calls in reverse source order (rollback = reverse transfers, no undo log)
      }
    [S5] after(...) direct calls
    return response;
  } catch (RuntimeException | Error failure) {
    [S5] failure(...) direct calls; trace failed
    throw failure;
  }
}
```

Replacement map for the participant protocol:

| Old runtime call | Becomes |
|---|---|
| `getTransactionParticipant()` + `QuantumConservationParticipant.conservePlayedArgument(...)` | S1: `static final` plan constants + inline code in `$body` |
| `beforeExecute` / `setArguments` / snapshot copies | S3/S4: typed copy of the touched fields, restore registered with `tx.onRollback` |
| `getRecords` → `JdbcQuantumJournalStore` | S1: emitted `INSERT` into the journal table (store layout stays, spp.lib) |
| `DefaultTransactionManager` / `SourceTransactionPlan` / `ITransactionGroup` / `IExecutor` | S2 (landed): emitted `ScenarioTx.run($sppPlanN, ...)` / `ScenarioStages.run(...)` blocks with generation-time `static final` plans; follow-up: `try (LocalTx ...)` (see open list) |
| `ServiceInterceptors.create` + `TransactionParticipantProxy` (both deleted; the proxy in ngr/s10-no-proxy) | S5: direct calls in the entry method |
| `RepositoryHydratingServiceProxy` / `JdbcAppDdlObject*` | S3: typed DAO per APP table |
| `GeneratedRoleIdentityContextBinder` / `MaterializedRolePerformers` / `FastAccess` | S4: direct mapper and accessor calls |
| `SagaExecutionContext` / `Compensation*Participant` / `Tcc*Participant` | S6: emitted saga rows, compensation calls, Try/Confirm/Cancel methods |
| `LocalGeneratedServiceRuntime` (deleted) / `GeneratedApplicationDeployment` (deleted) / `GeneratedServiceCatalog` / properties catalog | S7: emitted `<App>Application` |
| `ExecutionTrace.enter(sppTraceSite(), ...)` | S5: emitted only when trace on; `trace/*` keeps data collection only |

Per-request data handling (allowed): numeric/date/text/JSON functions, the `LocalTx` handle, spp.lib stores.

## 3. `<App>Application` wiring skeleton (S7 emits, others rely on it)

See `lang/src/main/java/com/servpp/lang/emit/native_/package-info.java`. One emitted class per application:
builds the PHY `DataSource` (pooled: `PooledJdbcConnections` / `DriverManagerJdbcDataSource` with PHY values as
literals), constructs spp.lib stores, constructs every service in dependency order passing callees and bound
technical services through constructors, registers typed HTTP routes on `HttpRouteServer`, and runs the emitted
`schema.sql`. Until S7 lands, slices keep the existing service constructors working (the old container may still
construct services); new constructor parameters must also be reachable by the old construction path or be added by
S7 — say which in your PR.

## 4. Retained runtime API (K class, may stay hand-written)

* `com.servpp.service.ngr.LocalTx` (new, C0).
* `com.servpp.service.jdbc.*`: `JdbcTransactionScope` (until S2 retires it), `PooledJdbcConnections`,
  `DriverManagerJdbcDataSource`, `StatementCachingConnections`.
* Stores (layout kept, SQL becomes emitted where per-service): `JdbcQuantumJournalStore` table layout,
  `JdbcSagaLogStore`, `JdbcTccBranchStore`, `JdbcTccReservationStore`, `idempotency/Jdbc*Store`, `serial/*`.
* Data structures in `calc-engine` `spp.lib.*` (bound in APP): `SppCollection`, `SteppedOrderedMap`, `RecordRing`,
  `RecordLadder`, `LongColumnStore`, `LongRowStore`, `MonotonicFifoRing`, `Rollback`, `HotBookCapability`,
  `CollectionBinding`.
* Per-request helpers: `numeric/*`, `SppText`, `SppDates`, `BusinessChecks` (result recording only),
  `TransactionOutcomes`/`ScenarioCommitEvidence` (evidence recording), `trace/*` data collection,
  `BusinessTransactionRejection` and the other rejection exception types.
* OSS adapters: `runtime/HttpRouteServer` (thin JDK HttpServer adapter over the typed routes the generated
  `<App>Application` builds; `GeneratedWebServer` is deleted, not retained), JDK HttpClient adapters, Seata/DTM clients.

The native application launcher defaults the JDK's `sun.net.httpserver.nodelay` property to `true`.
This sets `TCP_NODELAY` on accepted sockets so separate response writes can be sent promptly.
The launcher preserves an explicit value such as `-Dsun.net.httpserver.nodelay=false`.
Embedding hosts can choose the same setting with a JVM option before starting any JDK HTTP server.

Everything else in `appframe/src/main` is generic layer to delete (baseline 82,859 lines; target ~7,000).

## 5. Merge gates (integrator runs these on every slice merge)

Full `mvn install` (JDK 25); native difftests 0 diff + spptests for Petstore, bank-deposit, credit card, CardDemo,
GENAPP, OPEX; Spring Boot H2 + TypeScript parity unchanged; `git diff -- '*.spp'` empty; no new
`Proxy.newProxyInstance|Method.invoke|getDeclaredField|META-INF/spp` in code your slice touched. Report
`appframe/src/main` LOC change. Merge order: C0 → S5 → S4 → S3 → S1 → S2 → S6 → S8 → S7.

**S3-1 coverage gap restored (S3 stage 2, e0c9d469)**: the 12 appframe tests S3 stage 1 (da8d706b) deleted with the
generic table reader/writer have generated-table equivalents in sdk-tools/basic-cli `GeneratedRepositoryTablesTest`
(real generated tables on H2). Not ported: the remote-adapter variant of the physical test and the "no email in the
snapshot payload" check (needs APP queryService reference-only mode).

**Open before NGR→main** (integrator keeps this list current):

- [x] ngr/web-entry (S7b, 011d62c4 / spp-distributed 64b06f2): generated per-app `main`, DeployGen ENTRYPOINT, typed extension hook.
- [x] ngr/s3-final 55adfb77: snapshot privacy assertion, no `repo-tables.list` / `TableRegistry.load()`.
- [x] ngr/s3-predicates 97906044: generated query SQL + typed binders.
- [x] ngr/s3-writes be39d330: typed write methods per table.
- [x] S2 702f24d8: scenario blocks emitted as `ScenarioTx.run($sppPlanN, ...)` / `ScenarioStages.run`.
- [ ] S2 follow-up (LocalTx switch, scheduled after S2+S3): emitted blocks still use the callback form
      `ScenarioTx.run(plan, quantum, scopes, objects, tx -> { tx.call(...); })`; switch to `try (LocalTx tx = ...)` with
      callees' `$body(LocalTx, ...)` and S1/S3 reading `tx.connection()`. Custom (cross-process) saga coordinators are
      rejected at run time in Community (`SAGA_COORDINATOR_UNSUPPORTED`); staged in-process plans are emitted.
- [x] S6 e4917de4 + S7 00d9e717 (owner aa77c0d947936f6a1): TCC/remote/catalog runtime deleted; JDBC/failure/idempotency reflection removed.
- [x] LocalGeneratedServiceRuntime + GeneratedApplicationDeployment deleted (ngr/remove-local-runtime); open: the LocalTx switch and
      the items below, formerly listed with it:
- [ ] LocalTx switch + remaining remnants (owner ab4c9e5a2f341445d for step 1 a-d; slice 1 by a5c8c4f6f98133966; branch ngr/s8-localtx): QueryBindingServiceProxy (TransactionParticipantProxy deleted in ngr/s10-no-proxy),
      META-INF/spp reads, GeneratedExampleRunner setters, S3-writes role remnants).
- [x] ngr/s11-no-reflect (ngr-h): QueryBindingServiceProxy deleted (query bindings emitted: BoundQuery fields + fill
      after requireAtomicCaller); GeneratedServiceRuntime.decorate chain replaced by generated `sppWire(ServiceWiring)`
      + `install()` (install-time A-433 check only); per-call reflection replaced by generated `GeneratedCall`
      (`$call`/`$parameterTypes`) and `SppModel` reads/writes; record interceptors constructed by generated
      constructor references. Left: META-INF/spp catalog reads (install/tooling), SppTestRun request building
      (spptest tooling), config-bound class loading at startup (see the s11 commit table).
- [x] S3-1 coverage gap (12 tests), restored by S3 stage 2.
- [x] A-414 downstream: spp-credit-card main e36cf088 (cardadapters in spp/pro/src), spp-distributed b1ae6d5
      (ngr-compat + web-entry + S1 qservice-client test port); gate workarounds dropped.
- After the release freeze (Mon 12-14): spp-basic main merge, then point spp-distributed main at ngr-compat.

## 6. S5 notes (interception)

* Interception is emitted by `InterceptEmit`: bound technical services are `new`-ed in the generated class, hooks are direct
  calls in APP order. `TechnicalFrame` holds per-call event state. Unbound services emit nothing, except an unbound ATOMIC_UPDATE service, which keeps the
  per-invocation `UpdateFieldPlans.invoke` fence (an outer service's field plan never applies to it), in every domain.
* The `partialUpdate` warning (`SPP_OPTIONAL_ENHANCEMENT_UNAVAILABLE ... partialUpdate`) now shows whenever the system
  service is enabled: the runtime `SystemTechnicalServiceProvider` ServiceLoader hook is gone, so no provider can attach at runtime.
* An absent custom technical class is now a compile error of the generated code (was a startup failure).

## 7. Service construction and wiring (S7, 12-12)

* Generated services have exactly one constructor. A scenario's callees and an atomic service's calculate callees are
  `private final` fields set by it (`{{injectedConstructorJava}}` in `scenarioservice.mustache`,
  `{{calculationCalleesJava}}` in `service.mustache`, both `AppWiringEmit`). There is no no-arg container constructor
  and no `DefaultServiceContainer.getInstance()` lookup in generated code; calculate -> calculate calls go through the
  injected field (`NumericJavaRenderer`). Scenario call sites are plain blocks (no `DomainServiceRouter.atCallSite`).
  S2: when `TxEmit` restructures `scenarioservice.mustache`, keep the `{{injectedConstructorJava}}` hook (or emit the
  same members) and add the `DataSource`/store parameters next to the callees.
* A service whose constructor would take more than 250 parameters (the JVM allows 255 slots) takes its callees in
  generated nested holders instead: `Simple<X>.Callees0`, `Callees1`, ... of up to 200 typed `final` fields each, built
  by `<App>Application` in the same order (`AppWiringEmit.calleeParameters`/`calleeArguments`). Plain code, no lookup;
  narrower services keep the flat constructor.
* `<App>Application` (`AppWiringEmit.emit`) constructs every service in call-graph order through those constructors
  and serves typed routes via `HttpRouteServer` (appframe; `GeneratedWebServer` is deleted, section 4).
* Entry point (ngr/web-entry): `<App>Application.main` is the process entry. The generator records it as
  `application.<i>.mainClass` in `META-INF/spp/applications.properties`; spp-distributed deploy-gen sets the
  container `SPP_MAIN_CLASS` per application from it (the image ENTRYPOINT runs `$SPP_MAIN_CLASS`).
* Web extensions: APP `web { extension "a.b.Endpoints"; }` lists `WebServerExtension` classes (explicit APP key, no
  `ServiceLoader`, no reflection). `serve()` emits `server.register(new a.b.Endpoints());` per declared class (deduped
  over the application's domains, declaration order) before `server.start()`; a class that does not implement the
  interface fails the compile of the generated application. spp-distributed's `DistributedWebEndpoints`
  (`/spp/atomic`, `/spp/deployment`) is declared this way.
* Typed wiring (NGR i): `<App>Application(DataSources, ServiceWiring wiring)` constructs every service with its
  callees and calls the generated `sppWire(wiring)` of each service whose APP rules take runtime resources (null:
  unwired). The application implements `GeneratedApplication` (`services()` by deployment name, `requestType()`); a
  host installs those services as they are (`GeneratedApp.install(application)`: A-433 check +
  registration) and cannot substitute or decorate them. The former `UnaryOperator<Service> deploy` constructor and
  `LocalGeneratedServiceRuntime.deploy` are deleted; the interface itself and `GeneratedApplicationDeployment` are deleted
  too (the generated `main` runs `local(host.resources())` and `host.install(application)` directly).
* Hosts not compiled against the generated code (spptest, APP examples, `GeneratedApp.install(name)`) load the generated
  index `<basePackage>.SppApplications` (`GeneratedApplications`: application names, domains, one typed constructor
  call each), named by the one-line boot pointer `META-INF/spp/application-index`, once at boot; services are no longer discovered from `META-INF/spp/services.properties` or
  `catalogs.txt` (deleted).

## 8. S7 compile-time deployment and catalogs (S7a, 12-12)

* `generator/.../deploy/DeploymentCompiler` + `DeploymentContracts` (moved out of appframe) check the APP deployment contract
  at generation time (same diagnostic codes, now a `MojoFailureException`), detect shared-resource conflicts between the
  domains of an application, pick per-domain or unified quantum stores and unify quantum definitions. The result is the
  nested `Deployment` constants class inside `<App>Application` (environment, transaction mode/resource, quantum system and
  resource, entry domain, domains, per-domain store names/attributes, unified `QuantumDefinition`s).
* Typed catalogs per domain, emitted into `<base>.<domain>.catalog`: `<Domain>Replies` (reply formats, translations,
  presentation patterns, one method per scenario; replaces `constants.properties` + `ReplyPresentation` catalog reads),
  `<Domain>Interface` (typed `InterfaceCatalog` constant + `register()`; replaces `interface.properties`),
  `<Domain>Prefabs` (`install()`; replaces `prefabs.properties`). String business constants with APP translations are
  emitted at the use site as a switch over `InternationalizedConstants.locale()` (no `stringValue`, no bundle).
* `HttpRouteServer.Route` carries the generated `ReplyPresenter`. `ReplyPresentation` is now only a registry that
  `<Domain>Interface.register()` fills; hosts that do not use `<App>Application` (the S8 test facade) must call
  `<Domain>Interface.register()` and `<Domain>Prefabs.install()` of the domains they run.
* `calcs/*.calc`, `pools/*.pool`, `push-groups.json`, `prefabs/*.prefab` remain deploy payloads for QService tooling;
  no runtime code reads them.

## 9. S6 design: saga log in emitted code (implement when S2's `LocalTx` scenario structure lands)

Owner decision 12-12: the Community native target is single-process. Remote/async scopes, TCC and APP `compensate(...)`
rules are rejected at generation time (`DistEmit.communityDiagnostics`, generator throws for non-local services);
Enterprise regenerates them later. What stays is the PHY `saga <resource>` binding, which bank-deposit uses.

Today a SAGA-mode service calls `SagaExecutionContext.execute(getName(), () -> {...})` and `SagaLogManager.appendCurrentTrace(
name, status, message)`; the runtime decides the log shape. Target, emitted per service whose transaction mode is SAGA
(constants fixed at generation time, no reflection, no `SagaTransactionCallProvider` metadata):

```
try (LocalTx tx = LocalTx.begin(dataSource)) {            // S2's boundary
    SagaLogs.append(tx, "<Service>", "STARTED", ...);     // insert into the saga log table, same tx
    ...body...
    SagaLogs.append(tx, "<Service>", "SUCCEEDED", ...);
    tx.commit();
} catch (RuntimeException | Error failure) {
    SagaLogs.appendDetached("<Service>", "FAILED", message(failure));   // own connection, survives rollback
    throw failure;
}
```

* The log row shape and status strings are copied verbatim from `SagaExecutionContext` / `SagaLogManager`
  (`JdbcSagaLogStore` keeps its table layout, retained K API). Gate: bank-deposit saga-log rows identical (0 diff).
* The names in `getSagaTransactionCallServiceNames()` (callees inside a transaction block) become the emitted list
  of per-callee log lines inside the block, in source order.
* No compensation calls are emitted in Community (rolled-back local transaction plus reverse quantum transfers).

## 10. S6 deletion notes (ngr/s6, 12-12)

* Deleted from appframe (Community runs in one process): the TCC runtime (`Tcc*`, branch/reservation stores, phase-two
  recovery, `tccObjectStore` quantum coordinator), APP compensation and remote-compensation participants, the remote
  service layer (`RemoteServiceProxy`, `*RemoteServiceAdapter`, `RemoteGeneratedService`, `DomainServiceRouter`,
  `DomainRemoteRouting`), the saga coordinator SPI (`SagaTransactionGroupCoordinator`, `TransactionEngineProvider`),
  `GeneratedServiceCatalog` with every M2 readiness plan/index it alone read, and the recovery work-item API. In-process
  SAGA groups and the PHY `saga <resource>` log binding stay.
* Generation-time diagnostics (`DistEmit.communityDiagnostics`, Enterprise feature): remote/async scope, APP
  compensation, TCC (as before), plus PHY `coordinator` other than `native`, PHY backend `adapter seata`, PHY
  `sagaImplementation` / `sagaCoordinatorClass` / `tccBranchStore` / `tccReservationStore` / `tccBranchTable` /
  `tccReservationTable` / `tccReservationTtlMillis`, quantum store `adapter tccObjectStore`.
* Run time, for catalogs not produced by the native target: the same PHY settings, APP `domainRoute` and PHY
  `domainRpcToken` fail with `DistributedExtensions.required(...)` ("requires spp-distributed").
* Kept: `DistributedExtensions` (QService store and hosted-push hooks), `RemoteServiceIngress` (in-process HTTP
  ingress of SppTestRun / CardPerf).
