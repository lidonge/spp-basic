# Emit a standalone Spring Boot and MyBatis project

## APP technical interception

| APP binding | Spring MyBatis support |
| --- | --- |
| Scenario `before`, `after`, `failure` | Custom Java `TechnicalService` via `TechnicalFrame` and `TechnicalCall`, including return of a complete response and business refusal. The generated application uses Java 25 when it binds a custom scenario hook. |
| Invocation tracing | Built-in trace for scenarios and atomic services. A trace bound alongside a custom scenario hook runs in APP declaration order in the shared frame. |
| Detached atomic continuation | A single before hook on an eligible single-participant persistence insert, using `ProceedingService`. |
| Other custom atomic bindings | Existing target diagnostics apply. |

See [scenario entry interception](../app-interface-adapters.md#intercepting-a-scenario-entry)
for the APP/PHY binding and lifecycle.


Owner idea 12-08, revision 1. Baseline `c0c0f27`. The current generator produces Java that calls the S++ execution engine. This target shares the typed front end and emits a separate Maven project for maintainers who work directly in Spring and MyBatis.

| Input | Java and SQL mapping |
| --- | --- |
| `check` | A validation method throws `BusinessException` with a stable source rejection code. A throw must escape the Spring transaction before the web layer translates it. Scoped check exits require their own lowering. |
| `calculate` | Deterministic Java with no I/O. Use exact `BigDecimal` arithmetic for addition, subtraction, multiplication and terminating quotients, matching the native compiler. Use `MathContext.DECIMAL128` (34 significant digits, HALF_EVEN) for repeating quotients and transcendental results. Apply the declared rounding at the assignment or explicit round operation. Preserve source overflow and division errors. |
| `query` | A typed mapper method runs a MyBatis XML select. A scenario that reads and then writes the same persistent row must keep the read lock or equivalent optimistic revision check. |
| `update` | Mapper insert, update or delete with bound JDBC parameters. Check affected rows wherever the source contract requires a row to exist. |
| `quantum update` | Check the locked balances at settlement. Combine pending movements into one SQL update per row at commit. |
| Serial scenario | A Spring `@Service` executes calls in source order. Annotate the scenario method only when its body fits one source transaction or a read-only boundary. For multiple source transactions, use separate proxied service methods with the original boundaries and propagation. An annotation on a self-invoked method cannot establish a boundary. |
| Roles and take | Generate explicit field access, aliases and role projections from resolved mappings. Use direct setters or records. Preserve aliases and distinguish call-scoped views from persisted snapshots. MapStruct adds a second mapping layer here. |
| Enums and dates | Use Java enums with explicit wire codes where needed. Use `LocalDate.plusDays` and `TemporalAdjusters.lastDayOfMonth` for date operations. Use `BigDecimal.abs`, direct integer powers where equivalent, and a small decimal helper for remaining operations such as `.ln`. A binary floating-point approximation cannot reproduce decimal `.ln`. |
| APP and PHY | Preserve resolved tables, column mappings, keys, numeric sizes and nullability in `schema.sql` and mapper XML. Translate APP predicates to parameterized SQL and retain selection order and multiplicity. Reject external SQL adapters, unsupported physical bindings and raw substitution. |
| Errors | `@RestControllerAdvice` maps typed exceptions to the existing wire envelope, with messages in `messages.properties`. Source message keys remain stable across locales. |
| REST | Group controllers by domain. Derive routes, headers, request DTOs and response DTOs from the APP and native API contract. Custom path/body projections and localized replies need explicit lowering. |
| Tests | Compile the same `.spptest` request, seed and assertion tree into JUnit 5 with Spring Boot Test and H2. Compare HTTP status, decoded response or error, and semantic database state after each case. Native journal tables and relational balance tables can represent the same facts differently. |

## Local transfer semantics

A local JDBC transfer evaluates the amount once. Once the transaction holds
the row lock, the database image plus this transaction's pending changes gives
the exact current balance. The generated Java code checks the proposed debit
and credit against their inclusive bounds at the transfer call. Either bound
may be absent. Multi-leg settlement checks each position's net movement for
that command after the source constraints run. A subsequent command cannot
rescue a rejected transfer. For example, debiting 6 from a balance of 5 with
a zero floor fails even if the next call would credit 6.

A missing row fails at lookup. A bound violation still raises
`QUANTUM_BOUND_REJECTED` at settlement, with the same participant hydration,
diagnostics and eligibility for bounded retry. Each retry starts with fresh
transaction state. Successful calls expose the updated balances immediately.

By default Spring executes guarded movements and ordinary updates at their
source positions, so the database validates each statement. The transfer
journal records every transfer in order and flushes in the same transaction.

For tables explicitly named in APP `@updateMerge`, `SppTxRows` tracks signed
quantum deltas and the latest checked ordinary image by physical table and
primary key. Generated point reads and revision checks use the locked image
and pending changes. A mapper statement or transaction commit flushes each
pending row with one parameterized `UPDATE`. This includes explicit APP
MyBatis queries, which observe earlier source writes. Row locks stay held,
and rollback discards queued changes and reverts writes already sent to JDBC.
See [same-row updates](../reference/app-performance-keys.md#same-row-updates)
for the deployment requirements of this opt-in.

The target uses one process and one JDBC transaction manager. Distributed AT/XA/TCC/Saga modes, QService and the central quantum store are outside its contract. The emitted README states these limits. It also explains that separate databases and processes cannot share this transaction.

## Command and acceptance

Invoke `spp build --target spring-mybatis --source src/main/spp --out target/spring-app --group-id com.example --package com.example.shop`. Output opens as a standalone Maven project. Build the compiler on JDK 25 and emit Java 21 bytecode by default. Start with Spring Boot 3.5 and MyBatis Spring Boot Starter 3.0. The version choices can be revisited after client compatibility requirements are known.

For each claimed construct, emit, build on JDK 25 with `mvn -q verify`, and run the same cases against both backends. Publish only complete output after validation. A target diagnostic must name the unsupported construct before publication. A failure to translate the full Petstore suite or a second existing ledger example keeps the owner acceptance gate open.


## Prototype coverage

The prototype emits positional, serial scenarios in a single domain. A write
scenario must contain one outer transaction with default propagation. It emits
straight-line calculations and checks, plain scalar participants, same-name enum
wire codes, and implicit scalar CRUD on APP-mapped tables with a single field key.
It accepts a single transfer between two existing tables with equal fixed-scale
decimal quantum columns and scalar invocation bounds. It locks the two rows in
table order, checks each proposed balance in Java and returns the updated
balances. A rejected credit rolls back the debit. An atomic
transfer with a possible same-row alias requires separate settlement lowering.

The compiler also accepts `--tests DIR`. It translates functional `.spptest`
requests to Spring MVC calls, simple fixture seeding and keyed field assertions to
JDBC, and reply or rejection assertions to JUnit. With no `--tests` argument it
looks for suites below `--source`. Each test uses an isolated H2 database.
The compiled SDK's synthetic **Transfer Case** fixture demonstrates the bounded
transfer and the separate calculate scenario.

Current compile-time exclusions include multi-domain applications, role
projections, collection models, parallel and nested transaction blocks, hosted
services, prefabs, APP query bindings, custom persistence and key rules, APP
headers, startup scenarios and presentation bindings. Date fields map to
`LocalDate`, with calendar offsets and `monthEnd` lowered to the corresponding Java operations.
The `^` operator is limited to integer exponents. Test fakes, unit tests, reply-derived
inputs, external datasources and journal assertions are outside this prototype.

Petstore requires cross-domain bindings, collection and role semantics,
transaction boundaries interleaved with reads and calculations, APP headers and
localized projections. Bank Deposit is the existing ledger-style candidate and
requires prefabs, nested models and broader transfer settlement. The prototype
reports target diagnostics on both examples. The owner acceptance gate still
requires emitting both applications and running the same cases against their two
backends.

## Validation record

JDK 25 ran the native generator tests (266 passed), the native Petstore demo
(73 passed, including 28 from `.spptest`), and the native Bank Deposit demo
(90 passed). The Spring target rejected Petstore's multi-domain deployment and
Bank Deposit's prefabs. Neither example has a Spring parity result.

The numeric suite (3 cases), Transfer Case (4 cases) and date smoke suite (1 case)
passed in both backends. The transfer suite asserted both stored balances after
acceptance, a rejected debit and a rejected credit. Six separate HTTP cases
matched status and decoded bodies across both implementations. The native error
balance carried extra trailing zeroes in two transfer replies. The comparison
used exact decimal values and retained the other fields in each response.
Production Java line counts were 981 native and 260 Spring for the numeric
fixture, and 3,604 native and 353 Spring for Transfer Case.

The synthetic transfer project can be reproduced from the Basic repository root.

```sh
sdk-tools/basic-cli/spp build --target spring-mybatis \
  --source sdk-tools/basic-cli/src/test/resources/spring-mybatis/transfer \
  --out target/transfer-spring --group-id com.example --package com.example.app
mvn -q -f target/transfer-spring/pom.xml verify
```

## Phase 1c transaction lowering

The Spring target keeps a source transaction that appears in a conditional or
alongside other statements in a separate proxied call. The JDBC transaction
manager handles `REQUIRED`, `REQUIRES_NEW`, and legacy local `NESTED` boundaries.
APP source transaction plans reject `NESTED` as in the native runtime. Ordinary
scalar reads preserve the caller's participant instance. An update after an
earlier read checks the row revision and its stored facts under a write lock.

The target runs simple independent parallel reads sequentially in source order.
It also serializes APP parallel insert batches when their inserts target distinct
local tables and have no number allocation, external calls, or write hooks.
Other parallel plans still receive a target diagnostic. This keeps SQL on the
Spring transaction's JDBC connection and preserves the source transaction's
commit boundary.

APP business-number prefixes issue a UUIDv7 in process (as on every target) and preserve
supplied values. For an explicit insert such as
`persist entry insert keys (no) number(entry.no, "EV") createEntry;`, number
allocation runs before key validation on each row. An explicit
`compareVersion(entry.version) advanceVersion` checks the locked ordinary row
against the read baseline and advances the integral version. A successful
`insertIfAbsent` establishes that baseline. A duplicate preserves the earlier read.

Each source transaction locks a row at most once. The generated mappers route
their locked reads through `SppTxRows`, a registry bound to the physical Spring
transaction. A row read with `FOR UPDATE`, updated or inserted stays locked
until the transaction ends. Its image stays valid until the transaction writes
the row again. The registry keeps that image with the quantum movements applied
since, as per-column deltas, and marks ordinary writes as stale. A later
settlement, revision check or locked read reuses the image when what it needs is
still current. Otherwise it reads the row again without a lock. An inserted row
is never selected `FOR UPDATE`. A savepoint rollback restores the registry. A
`REQUIRES_NEW` transaction gets its own registry.

The read baseline after a write is the image of the written row. A scenario
with one source transaction reads that image only when a later write of the
same participant checks it, while the transaction still holds the row. Every
generated write sets a new revision. A different revision on that read shows
that the transaction wrote the row again, and the baseline keeps the revision
of the first write, so the check fails as before. A scenario with several
source transactions reads the baseline right after each write.

The transfers of a source transaction go to the transfer journal in one
multi-row `INSERT` in staging order, in chunks of 1000 rows, just before the
transaction commits. A rolled-back transaction writes no journal rows. Outside a
transaction, each transfer writes its row at once.

Spring quantum endpoints can use fixed decimals or supported integral columns.
For composite player keys, map every key property. SQL binds the individual
columns and the lock ordering and journal use the composite identity. A
collection loop can guard its transfers with `if`.

The web layer establishes APP request metadata and uses Spring
`MessageSource` for declared reply formats. Scalar APP delegation calls the
provider's Spring bean in the caller's transaction.

An explicit `InvocationTraceService` binding emits a Spring service for the
configured before, after, and failure hooks. The Basic native build can omit
this optional provider. The Spring implementation logs invocation metadata
through the declared logger.

## Phase 1d baseline inventory

The inventory reads the compiled SPP and resolved APP/PHY models, then walks the
compiled `.spptest` suites. Counts are static occurrences, including compiler-generated
bindings. Fixtures are counted once at their declarations and case-table rows
expand to individual executable cases. Declaration, call, binding, and expression
rows can overlap. Bank Deposit has no active `.spptest` suite.

`SpringInventory` also runs the actual Spring emitter in diagnostic collection mode.
Each report names the affected scenario, binding, table, or test step. A failed
prerequisite can generate follow-on diagnostics, for example a skipped table
mapping can also make fixture seeds fail. Collection mode discards generated
output. Normal builds stop on target errors before publishing output.

Run from the repository root after packaging the Basic CLI on JDK 25.

```sh
java -cp sdk-tools/basic-cli/target/test-classes:sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar \
  com.servpp.sdk.basic.SpringInventory examples/demos
```

Status compares the baseline at `ab890c5` with phase 1d. Supported denotes an
existing lowering. Partial denotes restrictions on argument, storage, expression
or execution shapes, or missing semantics within the listed feature. This is a
static inventory, so passing a lowering check does not establish runtime parity.

| Construct | Petstore | Bank Deposit | Before → after |
| --- | ---: | ---: | --- |
| `.spptest Accepted` | 56 | 0 | Supported → Supported |
| `.spptest Array` | 23 | 0 | Supported → Supported |
| `.spptest Compare` | 101 | 0 | Partial → Partial |
| `.spptest Fake` | 27 | 0 | Unsupported → Unsupported |
| `.spptest Fixture` | 8 | 0 | Supported → Supported |
| `.spptest Given` | 9 | 0 | Partial → Partial |
| `.spptest Journal` | 10 | 0 | Supported → Supported |
| `.spptest Locale` | 1 | 0 | Supported → Supported |
| `.spptest Object` | 272 | 0 | Supported → Supported |
| `.spptest Reference` | 113 | 0 | Supported → Supported |
| `.spptest Rejected` | 9 | 0 | Supported → Supported |
| `.spptest ReplyValue` | 16 | 0 | Unsupported → Supported |
| `.spptest Request` | 63 | 0 | Partial → Partial |
| `.spptest Suite` | 3 | 0 | Supported → Supported |
| `.spptest Test` | 27 | 0 | Partial → Partial |
| `.spptest Transfer` | 6 | 0 | Supported → Supported |
| `.spptest Use` | 70 | 0 | Supported → Supported |
| `.spptest case table` | 1 | 0 | Unsupported → Unsupported |
| `.spptest database comparison` | 51 | 0 | Partial → Partial |
| `.spptest executable case` | 28 | 0 | Partial → Partial |
| `.spptest reply comparison` | 50 | 0 | Partial → Partial |
| `.spptest scenario declaration` | 23 | 0 | Partial → Partial |
| `.spptest unit declaration` | 4 | 0 | Unsupported → Unsupported |
| `APP REST input body` | 4 | 0 | Supported → Supported |
| `APP REST input path` | 1 | 0 | Supported → Supported |
| `APP REST projection` | 1 | 0 | Supported → Supported |
| `APP application` | 1 | 1 | Supported → Supported |
| `APP business number` | 5 | 3 | Supported → Supported |
| `APP column mapping` | 2 | 0 | Unsupported → Unsupported |
| `APP composite primary key` | 0 | 3 | Unsupported → Supported |
| `APP deployment environment` | 4 | 2 | Partial → Partial |
| `APP duplicate window` | 1 | 2 | Unsupported → Unsupported |
| `APP foreign key` | 7 | 8 | Unsupported → Partial |
| `APP header` | 8 | 2 | Supported → Supported |
| `APP idempotency key` | 17 | 2 | Unsupported → [Local scenario entry](../local-order-keys.md) |
| `APP independent identity` | 1 | 0 | Unsupported → Unsupported |
| `APP index` | 3 | 0 | Supported → Supported |
| `APP inline performer` | 1 | 0 | Partial → Partial |
| `APP local service binding` | 18 | 0 | Partial → Partial |
| `APP mapped storage current` | 1 | 0 | Unsupported → Unsupported |
| `APP mapped storage snapshot` | 2 | 3 | Unsupported → Partial |
| `APP mapper` | 1 | 0 | Partial → Partial |
| `APP performer relationship table` | 1 | 0 | Unsupported → Unsupported |
| `APP physical backend` | 4 | 1 | Partial → Partial |
| `APP primary key` | 13 | 20 | Partial → Partial |
| `APP quantum store` | 2 | 1 | Supported → Supported |
| `APP quantum store adapter` | 2 | 1 | Partial → Partial |
| `APP reply format` | 1 | 0 | Supported → Supported |
| `APP repository adapter` | 4 | 1 | Partial → Partial |
| `APP request policy` | 2 | 2 | Unsupported → Unsupported |
| `APP role provider play` | 3 | 0 | Unsupported → Unsupported |
| `APP startup` | 3 | 0 | Partial → Partial |
| `APP table` | 15 | 17 | Partial → Partial |
| `APP technical hook after` | 256 | 175 | Supported → Supported |
| `APP technical hook before` | 256 | 175 | Supported → Supported |
| `APP technical hook failure` | 256 | 175 | Supported → Supported |
| `APP web entry` | 28 | 8 | Partial → Partial |
| `Atomic calculate` | 72 | 36 | Partial → Partial |
| `Atomic check` | 32 | 34 | Partial → Partial |
| `Atomic delete` | 1 | 0 | Partial → Partial |
| `Atomic find` | 21 | 17 | Partial → Partial |
| `Atomic insert` | 18 | 17 | Partial → Partial |
| `Atomic node AssignExpression` | 286 | 253 | Partial → Partial |
| `Atomic node CalculationControl` | 173 | 178 | Partial → Partial |
| `Atomic node CalculationRule` | 26 | 65 | Partial → Partial |
| `Atomic node CalculationServiceCall` | 2 | 12 | Unsupported → Partial |
| `Atomic node QuantumTransferStatement` | 11 | 13 | Partial → Partial |
| `Atomic node RequireStatement` | 48 | 97 | Partial → Partial |
| `Atomic null` | 14 | 9 | Partial → Partial |
| `Atomic quantum` | 18 | 3 | Partial → Partial |
| `Atomic query` | 58 | 16 | Partial → Partial |
| `Atomic update` | 58 | 16 | Partial → Partial |
| `Calculation BLOCK` | 72 | 97 | Supported → Supported |
| `Calculation BREAK` | 14 | 17 | Unsupported → Unsupported |
| `Calculation CASE` | 16 | 16 | Unsupported → Unsupported |
| `Calculation EACH` | 45 | 13 | Supported → Supported |
| `Calculation LOCAL` | 22 | 33 | Supported → Supported |
| `Calculation SWITCH` | 4 | 2 | Unsupported → Unsupported |
| `Call calculate collection` | 20 | 10 | Partial → Partial |
| `Call calculate collection cross-domain` | 1 | 0 | Unsupported → Unsupported |
| `Call calculate scalar` | 71 | 47 | Partial → Partial |
| `Call check collection` | 7 | 7 | Partial → Partial |
| `Call check scalar` | 62 | 65 | Partial → Partial |
| `Call delete collection` | 5 | 0 | Unsupported → Partial |
| `Call find collection cross-domain` | 8 | 0 | Unsupported → Unsupported |
| `Call find scalar` | 50 | 39 | Partial → Partial |
| `Call find scalar cross-domain` | 3 | 0 | Partial → Partial |
| `Call identify` | 56 | 37 | Supported → Supported |
| `Call insert collection` | 10 | 2 | Partial → Partial |
| `Call insert collection cross-domain` | 2 | 0 | Unsupported → Unsupported |
| `Call insert scalar` | 22 | 16 | Partial → Partial |
| `Call insert scalar cross-domain` | 1 | 0 | Partial → Partial |
| `Call quantum bound` | 22 | 15 | Partial → Partial |
| `Call quantum collection cross-domain` | 6 | 0 | Unsupported → Unsupported |
| `Call quantum scalar` | 4 | 3 | Partial → Partial |
| `Call quantum scalar cross-domain` | 1 | 0 | Unsupported → Supported |
| `Call query collection` | 6 | 4 | Partial → Partial |
| `Call query collection cross-domain` | 1 | 0 | Unsupported → Unsupported |
| `Call role adapter` | 3 | 2 | Partial → Partial |
| `Call update scalar` | 18 | 5 | Partial → Partial |
| `Call update scalar cross-domain` | 1 | 0 | Partial → Partial |
| `Collection formal` | 80 | 27 | Supported → Supported |
| `Declaration Enum` | 11 | 6 | Partial → Partial |
| `Declaration SppClass` | 52 | 13 | Supported → Supported |
| `Declaration contract` | 24 | 6 | Supported → Supported |
| `Declaration entity` | 3 | 1 | Supported → Supported |
| `Declaration reference` | 17 | 0 | Partial → Partial |
| `Declaration role` | 11 | 48 | Partial → Partial |
| `Execution block parallel` | 11 | 5 | Partial → Partial |
| `Execution block serial` | 36 | 29 | Supported → Supported |
| `Expression AssignExpression` | 286 | 253 | Partial → Partial |
| `Expression BlankLiteral` | 19 | 19 | Supported → Supported |
| `Expression CalculationFunction` | 19 | 35 | Partial → Partial |
| `Expression CalculationReference` | 684 | 1067 | Partial → Partial |
| `Expression EnumValue` | 87 | 121 | Supported → Supported |
| `Expression Literal` | 101 | 321 | Supported → Supported |
| `Expression OperationExpression` | 97 | 656 | Partial → Partial |
| `Expression ParticipantConstruction` | 45 | 12 | Supported → Supported |
| `Field borrowed storage` | 23 | 22 | Partial → Partial |
| `Field collection participant` | 6 | 1 | Supported → Supported |
| `Field performer relation` | 6 | 0 | Partial → Partial |
| `Field quantum scalar BigDecimal` | 3 | 10 | Supported → Supported |
| `Field quantum scalar int` | 8 | 0 | Partial → Supported |
| `Field scalar BigDecimal` | 27 | 81 | Supported → Supported |
| `Field scalar String` | 93 | 67 | Supported → Supported |
| `Field scalar boolean` | 4 | 21 | Supported → Supported |
| `Field scalar enum` | 11 | 6 | Supported → Supported |
| `Field scalar int` | 19 | 54 | Supported → Supported |
| `Field scalar participant` | 89 | 23 | Supported → Supported |
| `Field snapshot` | 2 | 3 | Unsupported → Partial |
| `Field stored collection` | 6 | 1 | Unsupported → Partial |
| `Function append` | 12 | 2 | Supported → Supported |
| `Function copy` | 4 | 0 | Unsupported → Unsupported |
| `Function dateDay` | 0 | 1 | Unsupported → Supported |
| `Function dateEpochDay` | 0 | 1 | Unsupported → Supported |
| `Function dateMonth` | 0 | 1 | Unsupported → Supported |
| `Function dateYear` | 0 | 1 | Unsupported → Supported |
| `Function isGregorianDate` | 0 | 5 | Unsupported → Supported |
| `Function max` | 0 | 8 | Unsupported → Supported |
| `Function min` | 0 | 7 | Unsupported → Supported |
| `Function roundDown` | 0 | 7 | Unsupported → Supported |
| `Function roundHalfUp` | 3 | 1 | Unsupported → Supported |
| `Function variableDepositFee` | 0 | 1 | Supported → Supported |
| `Operator !` | 5 | 23 | Supported → Supported |
| `Operator !=` | 24 | 56 | Supported → Supported |
| `Operator &&` | 5 | 127 | Supported → Supported |
| `Operator (` | 0 | 22 | Supported → Supported |
| `Operator *` | 2 | 19 | Supported → Supported |
| `Operator +` | 2 | 35 | Partial → Partial |
| `Operator -` | 2 | 39 | Partial → Partial |
| `Operator /` | 0 | 7 | Supported → Supported |
| `Operator <` | 1 | 5 | Partial → Partial |
| `Operator <=` | 0 | 18 | Partial → Partial |
| `Operator =` | 286 | 253 | Supported → Supported |
| `Operator ==` | 38 | 169 | Supported → Supported |
| `Operator >` | 7 | 24 | Partial → Partial |
| `Operator >=` | 7 | 45 | Partial → Partial |
| `Operator \|\|` | 4 | 67 | Supported → Supported |
| `PHY executionTrace` | 2 | 0 | Partial → Partial |
| `PHY numeric binding` | 3 | 1 | Supported → Supported |
| `PHY requestIdempotencyAdapter` | 1 | 1 | Unsupported → Unsupported |
| `Prefab` | 0 | 1 | Supported → Supported |
| `Reference collection length` | 1 | 0 | Supported → Supported |
| `Reference local` | 195 | 174 | Supported → Supported |
| `Reference nested` | 79 | 10 | Partial → Partial |
| `Repository hydration` | 17 | 17 | Partial → Partial |
| `Repository inferred key-participant query` | 1 | 2 | Unsupported → Partial |
| `Repository predicate EQ` | 15 | 18 | Partial → Partial |
| `Repository predicate EQ nested` | 5 | 4 | Partial → Partial |
| `Repository query` | 2 | 0 | Partial → Partial |
| `Repository write delete` | 1 | 0 | Partial → Partial |
| `Repository write insert` | 15 | 17 | Partial → Partial |
| `Repository write update` | 7 | 3 | Partial → Partial |
| `Role hydration` | 13 | 4 | Partial → Partial |
| `Scalar formal` | 442 | 452 | Supported → Supported |
| `Scenario conditional` | 4 | 4 | Supported → Supported |
| `Scenario serial` | 34 | 18 | Partial → Partial |
| `Scenario serial readonly` | 1 | 9 | Partial → Partial |
| `Scenario system result` | 1 | 2 | Unsupported → Unsupported |
| `Scenario transaction failure handler` | 1 | 2 | Unsupported → Unsupported |
| `Take mapping` | 14 | 9 | Partial → Partial |
| `Take mapsame` | 4 | 5 | Partial → Partial |
| `Take takeall` | 2 | 3 | Partial → Partial |
| `Take value projection` | 5 | 8 | Unsupported → Unsupported |
| `Transaction REQUIRED` | 28 | 8 | Supported → Supported |
| `Transaction parallel update plan` | 28 | 8 | Partial → Partial |

### Petstore parity scope

The native run contains 45 Java cases and 28 `.spptest` cases. The five
native-only (N/A) cases leave **68 total** for each Spring database, comprising
40 Java cases and 28 `.spptest` cases.

| Class | Native-only (N/A) method |
| --- | --- |
| `SdkProfileTest` | `requestedProfileMatchesLoadedProviders` |
| `PetstoreExecutionTraceTest` | `tracesActualCrossDomainQueriesAndStockTransfer` |
| `PetstoreExecutionTraceTest` | `recordsRejectedRequireAndSkipsTransfer` |
| `PetstoreExecutionTraceTest` | `formatsRejectedAndExceptionalSppStacks` |
| `PetstoreExecutionTraceTest` | `aFailedNativeAssertionComparesWithTheLastPassingTrace` |


### Phase 1d verification and open parity gate

The Spring emitter calls a scalar quantum provider through its Spring bean with
mandatory transaction propagation. The provider locks rows in table and primary
key order and checks both movements before the caller commits. The
cross-domain regression verifies both stored balances after a successful transfer
and after a rejected credit. The caller and provider use one DataSource.

APP LOCAL transaction groups use the compiler's existing participant and storage
dependency ordering. Spring executes that order sequentially on the transaction's
connection, within the local scheduling boundary in [EXT-4](../../EXTENSION-CONTRACTS.md#ext-4-transaction-stages-and-optional-scheduling). Explicit groups containing queries execute in declared order. Other
parallel group shapes and combined quantum settlement remain compile errors.

Explicit APP queries over [performer facts and reference paths](../app-query-and-persist.md#query-a-performer-fact-or-a-reference-path-a-552)
generate correlated MyBatis predicates on local tables. The select still
uses the root result map. The unit of work retains the read baseline for
both updates and deletes. A delete checks an existing baseline against the
locked row before deleting it. The directory test exercises both stale writes
with `-Dspp.spring.verifyGeneratedProjects=true`.

Single-key local associations lower to MyBatis XML joins for inferred repository
queries. Result rows preserve nested key properties and composite primary key
order. The nested-query regression checks association filtering, key order, a
stored collection snapshot, and an enum wire code. Generated test requests can
use values from the previous reply.

| Suite | Native H2 | Spring H2 | Spring PostgreSQL 16 | Domain Java LOC, native → Spring |
| --- | ---: | --- | --- | ---: |
| Petstore | 68/68 eligible, 5 native-only (N/A) | 0/68 run | 0/68 run | 125,952 → unavailable |
| Bank Deposit | 90/90 | 0/90 run | Outside this phase | 81,219 → unavailable |

On JDK 25, the generator passed 266 tests and the CLI passed 29, including
the existing 27 and two new Spring regressions. The emitted regression projects
passed Maven verification with Java 21 output.

Native LOC uses physical lines in the same generated domain Java paths as phase
1c, excluding tests, shared bootstrap code and runtime libraries. The build
commands still reject both demos, so case-by-case comparison of HTTP statuses,
response bodies, stored facts and error outcomes is pending.

| Demo | Current build diagnostic |
| --- | --- |
| Petstore | `SPRING_TARGET_UNSUPPORTED` for the multi-leg collection quantum service `inventory.releasePaidInventory` |
| Bank Deposit | `SPRING_TARGET_UNSUPPORTED` for APP request idempotency or duplicate policy on `bankdeposit.reverseCash` |

Petstore still needs collection settlement, combined quantum boundaries,
collection and projected cross-domain providers, platform identities, performer
relationship storage, failure handlers, and test fakes and unit dispatch. Bank
Deposit still needs APP idempotency, combined quantum settlement, same-domain
performer hydration, failure handlers, and the remaining calculation and scope
shapes. Native Java cases for both demos also need Spring equivalents or a
shared harness before their parity counts can be established.

## Phase 1e Petstore verification

The phase used the Basic SDK profile with the Petstore `develop` deployment.
The target emits on JDK 25 and compiles the generated project with Java release
21. The native reference ran 73 H2 cases, including the five native-only cases
listed above. H2 and PostgreSQL 16.14 both ran the 68 eligible cases against the
Spring target.

| Inventory checkpoint | Petstore lowering diagnostics |
| --- | ---: |
| Baseline at `937e39d` | 484 |
| Cross-domain collection settlement | 474 |
| Role and collection persistence | 384 |
| Transaction failure handler | 383 |
| Resolved LOCAL transaction order | 376 |
| Remaining provider bindings and calculation forms | 366 |
| Atomic unit dispatch and case tables | 362 |
| Functional fakes, fixture mappings and test-only scenario dispatch | 0 |

The diagnostic totals include repeated reports from expanded fixtures and
follow-on failures from unresolved prerequisites. The 186 construct categories
in the phase 1d inventory remain the scope for interpreting those diagnostics.

Collection quantum providers lock all selected rows in primary-key order within
the owning table. They sum amounts by row, check the proposed balances and
queue both columns once per distinct row. The H2 regression verifies that two
calls produce one update, a savepoint restores pending changes and a later
bound rejection rolls back the entire transaction.

The isolated failure handler runs after Spring reports the failed boundary's
transaction outcome. A confirmed rollback restores the participants and read
state before disposition. The failed settlement retains its attribute,
proposed value and bounds in the system result. LOCAL transactions execute the
compiler's resolved order sequentially. This follows [EXT-4](../../EXTENSION-CONTRACTS.md#ext-4-transaction-stages-and-optional-scheduling).

The Basic target writes local APP request policies to
`spp-request-policies.json` and lists them as inactive in the build result.
This preserves the Basic native profile's behavior without an installed request
coordinator, as described in [EXT-2](../../EXTENSION-CONTRACTS.md#ext-2-requests-and-transaction-responsibility).
Coordinated replay and duplicate protection require a request coordinator.

| Petstore cases | Native H2 | Spring H2 | Spring PostgreSQL 16.14 |
| --- | ---: | ---: | ---: |
| Functional and unit `.spptest` cases | 28/28 | 28/28 | 28/28 |
| Eligible Java cases | 40/40 | 33/40 | 33/40 |
| Total eligible | 68/68 | 61/68 | 61/68 |

Spring functional cases exercise HTTP status and every declared assertion for
response fields, persistence facts, business errors and journal entries. The
Java parity harness reuses the native case bodies with Spring service dispatch,
a fresh database or schema per case, and reads through the Spring mapper's
physical tables and journal. The comparisons cover the values asserted by
each case, including its checks for technical behavior.

| Java case | Difference on both Spring databases |
| --- | --- |
| `PetstoreScenarioTest.profileValidationScopeExample` | The case invokes native remote-service ingress, which rejects a blank trusted serial before dispatch. Spring's service call reaches profile validation and returns `NAME_REQUIRED`. The browser entry supplies a serial when the header is blank. |
| `PetstoreScenarioTest.rollbackRetryExample` | The native `insertShopOrder` after-invocation fault does not intercept the Spring service call. |
| `PetstoreScenarioTest.paymentRollbackRetryExample` | The native `payOrderFunds` after-invocation fault does not intercept Spring settlement. |
| `PetstoreScenarioTest.uncertainCommitQueryExample` | The native post-commit JDBC fault does not hook Spring's transaction manager. |
| `PetstoreScenarioTest.reservationWriteFailureRestoresInventoryBeforeBusinessDisposition` | The native `updatePetReservationAgreement` after-invocation fault does not intercept the Spring write. The bound-rejection case and the focused rollback regression cover handled settlement rejection. |
| `PetstoreTechnicalServicesTest.handledReservationFailureAndReplayDoNotRepeatAtomicWork` | Spring emits invocation logs and handles the settlement rejection. With request coordination inactive in Basic, a retry executes again and fails the assertion for replay in the trace-enabled branch. |
| `PetstoreTechnicalServicesTest.unhandledTechnicalFailureIsObservedAtAtomAndScenario` | The native pre-call fault for `findBuyer` does not intercept Spring's query. |

The first Spring H2 pass exposed ten fixture failures. Eight order cases used
full fact equality for an owner that the native generator compares by APP
identity. One unit case lacked the native unit defaults. The rollback case
compared a decimal failure value with a numeric string. All three causes were
fixed before the H2 and PostgreSQL runs above.

Using the phase 1c counting method, production-domain Java contains 125,952 native lines and 13,269
Spring lines. The four domains contribute 5,847 → 721 lines for customer,
9,823 → 1,755 for inventory, 103,871 → 9,761 for petshop, and 6,411 → 1,032
for product. The counts exclude generated fixtures and shared bootstrap code.

The generator passed 266 tests on JDK 25. The CLI passed 31 tests with generated
projects verified, including two new regressions for batched settlement with
rollback and independent role identity through collection storage. The tracked diff
against `937e39d` has no business `.spp` or `.spptest` edits. The verified
suite covers Petstore.

<details>
<summary>Results by case</summary>

| Suite | Case | Native H2 | Spring H2 | Spring PostgreSQL |
| --- | --- | --- | --- | --- |
| `checkout.spptest` | `Happy path places, pays, ships and delivers the order` | Pass | Pass | Pass |
| `checkout.spptest` | `Empty cart is rejected without creating an order` | Pass | Pass | Pass |
| `checkout.spptest` | `Oversell is rejected without reserving stock` | Pass | Pass | Pass |
| `checkout.spptest` | `Duplicate registration preserves customer profile and wallet` | Pass | Pass | Pass |
| `checkout.spptest` | `A preview quotes the cart without creating an order` | Pass | Pass | Pass |
| `checkout.spptest` | `An unpaid cancellation releases the reservation without moving money` | Pass | Pass | Pass |
| `checkout.spptest` | `VIP checkout applies its discount before payment` | Pass | Pass | Pass |
| `checkout.spptest` | `A paid cancellation refunds the wallet and releases the stock` | Pass | Pass | Pass |
| `checkout.spptest` | `A shipped order rejects cancellation and preserves settlement` | Pass | Pass | Pass |
| `checkout.spptest` | `Approving a return refunds the payment and restores stock` | Pass | Pass | Pass |
| `checkout.spptest` | `Insufficient funds leave the order unpaid and its stock reserved` | Pass | Pass | Pass |
| `checkout.spptest` | `Removing and clearing cart items preserves stock` | Pass | Pass | Pass |
| `checkout.spptest` | `Adding to an existing cart line increases its quantity` | Pass | Pass | Pass |
| `checkout.spptest` | `Two distinct products are priced and reserved separately` | Pass | Pass | Pass |
| `checkout.spptest` | `One oversold item prevents the whole multi-item order` | Pass | Pass | Pass |
| `checkout.spptest` | `Invalid profile update preserves the stored customer name` | Pass | Pass | Pass |
| `checkout.spptest` | `Wallet funding produces a conserved committed transfer` | Pass | Pass | Pass |
| `checkout.spptest` | `Client-supplied total and tier do not determine checkout price` | Pass | Pass | Pass |
| `checkout.spptest` | `The free-shipping threshold applies to the accepted subtotal` | Pass | Pass | Pass |
| `checkout.spptest` | `Stock settlement confirms the accepted pet reservation` | Pass | Pass | Pass |
| `checkout.spptest` | `A rejected settlement records the reservation outcome and rolls back inventory` | Pass | Pass | Pass |
| `product-reply.spptest` | `Product revision confirmation uses the application default` | Pass | Pass | Pass |
| `product-reply.spptest` | `Product revision confirmation uses the requested locale` | Pass | Pass | Pass |
| `services.spptest` | `Receiving stock requires a positive quantity [1]` | Pass | Pass | Pass |
| `services.spptest` | `Receiving stock requires a positive quantity [2]` | Pass | Pass | Pass |
| `services.spptest` | `Zero stock receipt is rejected` | Pass | Pass | Pass |
| `services.spptest` | `An ordinary atomic insert persists the settlement account` | Pass | Pass | Pass |
| `services.spptest` | `Omitted numeric fields use the S++ default` | Pass | Pass | Pass |
| `PetstoreCatalogueTest` | `openingStoreMakesAllProductsAvailableThroughGeneratedQueries` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `cartAdditionExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `cartRemovalExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `cartRoleUsesPrivateIndependentIdentityAndCleansRelationshipRows` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `clientPriceIgnoredExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `concurrentCheckoutExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `duplicateCustomerExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `emptyCartExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `fractionalQuantityExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `happyPathExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `idempotencyExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `insufficientFundsExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `laterOrderPreservedExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `multiItemAtomicRejectionExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `multiItemExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `orderKeepsAgreedNameAndPriceWhenGoodsChange` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `oversellExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `paidCancellationExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `paymentRollbackRetryExample` | Pass | Difference | Difference |
| `PetstoreScenarioTest` | `persistenceSetupExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `pricingBoundaryExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `profileValidationScopeExample` | Pass | Difference | Difference |
| `PetstoreScenarioTest` | `quantumLedgerExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `quantumPaymentDoesNotChangeBuyersOrdinaryRevision` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `quoteWithoutCommitExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `requestCollisionExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `reservationCommitsAcceptanceBeforeRejectedInventory` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `reservationSecondCommitConfirmsTheAcceptedAgreement` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `reservationWriteFailureRestoresInventoryBeforeBusinessDisposition` | Pass | Difference | Difference |
| `PetstoreScenarioTest` | `returnRefundExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `rollbackRetryExample` | Pass | Difference | Difference |
| `PetstoreScenarioTest` | `shippedCancellationRejectedExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `uiDuplicateGuardExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `uncertainCommitQueryExample` | Pass | Difference | Difference |
| `PetstoreScenarioTest` | `unpaidCancellationExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `vipPricingExample` | Pass | Pass | Pass |
| `PetstoreScenarioTest` | `zeroOpeningAndExternalTransfersAreConserved` | Pass | Pass | Pass |
| `PetstoreTechnicalServicesTest` | `handledReservationFailureAndReplayDoNotRepeatAtomicWork` | Pass | Difference | Difference |
| `PetstoreTechnicalServicesTest` | `scenarioAndTypedDefaultQueryAreObservedOnce` | Pass | Pass | Pass |
| `PetstoreTechnicalServicesTest` | `unhandledTechnicalFailureIsObservedAtAtomAndScenario` | Pass | Difference | Difference |

</details>

## Phase 1f request coordination and Bank Deposit

The Spring target emits a local JDBC request coordinator for web scenarios
with APP duplicate policies. The policy manifest is
`spp-request-policies.json`. The generated controller takes the caller and
serial from ingress and projects them into the APP request header. Browser
ingress supplies a serial when needed. Authenticated service ingress rejects
a missing or blank trusted serial with `REQUEST_SERIAL_NUMBER_REQUIRED`
before it dispatches the scenario. Local service calls use their original
transaction scopes.

`SPP_REQUEST_OUTCOMES` stores a serial claim by caller, origin and service.
The claim compares a fingerprint of the request participants. APP's browser
duplicate claim uses the declared keys, compares the declared facts and
applies the configured window. Conflicting facts return `REQUEST_ID_REUSED`.
A completed claim returns the original JSON outcome, setting only
`replayed` on the response envelope. A handled reservation failure is a
completed outcome and replays without executing an atomic service. The
scenario's invocation trace still records the replay.

The coordinator publishes the reply through a separate short JDBC transaction.
Source transactions keep their declared boundaries. If a failure could have
occurred during or after a source commit, the serial claim stays pending for
reconciliation. Concurrent requests in the same process can receive
`REQUEST_IN_PROGRESS`. A pending claim without a running owner returns
`REQUEST_RECOVERY_REQUIRED`. Retention applies to completed replies and is
checked when a key is reused. Pending claims require reconciliation and have
no automatic expiry. This implements the local request boundary described in
[EXT-2](../../EXTENSION-CONTRACTS.md#ext-2-requests-and-transaction-responsibility).

Bank Deposit required two more lowering paths. In a scalar multi-leg quantum
atomic, the generated code locks the affected rows in table and primary-key
order, stages the transfers selected by the source calculation, and combines
their movements per position. It checks each position's final balance against
its declared bounds before queuing the changes. The movement scale comes from the
resolved physical columns, including the six-place Bank Deposit balance
columns used by the fractional debt case. The writes and transfer journal
commit with the source transaction. Nested calculation calls apply their
resolved role mappings and merge changed facts through the same path used for
scenario calls. The JDBC transaction manager preserves unknown commit outcomes
for source failure dispositions. Bank Deposit's existing web resources are
packaged from the conventional `src/main/resources/web` directory and served
by Spring Boot.

### Java acceptance harness

The scripts under `scripts/spring-parity` stage the native Java acceptance
cases as JUnit Jupiter tests in the emitted project's `src/test` tree. They
keep the demo fixtures and their business assertions, with these target
adaptations.

- The Petstore adapter maps participant aliases, calls generated Spring
  controllers for web entries and invokes generated Spring services for local
  provider calls. The replay test compares the entire first and replay response
  envelopes after applying the replay flag to the expected envelope.
- The fault configuration wraps Spring's mapper beans and test DataSource.
  It injects the Petstore order-insert and reservation-update faults after
  their writes, the payment fault after both balance movements and journal
  insertion, the buyer fault before the mapper query, and the unknown-outcome
  fault after the real JDBC commit. Bank Deposit uses the same hooks for
  before-write, partial-posting, failure-record, and four commit-phase cases.
  A test invocation-trace bean gates the relevant calculations for the
  concurrency and stale-reversal cases.
- SQL assertions read or modify the corresponding physical tables within each
  isolated test database. Petstore's journal views expose both legs of a
  recorded transfer. The ordinary-wallet assertion checks the ordinary mapper
  update and the stored revision. Bank Deposit's conservation assertion adds
  the balances of the physical positions in its local ledger. Its storage
  integrity cases modify the Spring row that holds the fact.
- The Bank Deposit adapter supplies the native fixture's default request
  values, adapts the test-only atomic dispatch, and runs the HTTP case against
  the generated server. Test restart probes launch separate JVMs against the
  same test database. PostgreSQL cases use a fresh schema per case or restart
  probe sequence.

The production project does not contain the acceptance harness, fault hooks
or native runtime dependencies. The generic compiler translates `.spptest`
suites directly. The Java parity scripts are demo-specific because the native
Java cases depend on native fixture APIs and storage representations.

To reproduce, emit Petstore with
`--source examples/demos/petstore/src/main/spp --tests examples/demos/petstore/src/test/spp`
and Bank Deposit with `--source examples/demos/bank-deposit/src/main/spp`.
Use the default generated package. Run
`python3 scripts/spring-parity/prepare.py <petstore-output>` or
`python3 scripts/spring-parity/prepare-bank.py <bank-output>`, then run
`mvn verify` in the emitted project. For PostgreSQL, set
`SPP_VERIFY_PG_URL` and `SPP_VERIFY_PG_PASSWORD` and optionally
`SPP_VERIFY_PG_USER`. The test database account needs permission to create
isolated schemas.

### Phase 1f verification

| Acceptance cases | Native H2 | Spring H2 | Spring PostgreSQL 16.14 |
| --- | ---: | ---: | ---: |
| Petstore functional and unit `.spptest` | 28/28 | 28/28 | 28/28 |
| Petstore eligible Java | 40/40 | 40/40 | 40/40 |
| **Petstore total** | **68/68** | **68/68** | **68/68** |
| **Bank Deposit Java** | **90/90** | **90/90** | **90/90** |

SpringInventory finished with zero lowering diagnostics for both demos.
Bank Deposit had seven diagnostics at the phase 1f baseline, across scalar
multi-leg quantum updates and nested role-mapped calculations. All seven
Petstore differences from phase 1e passed on both Spring databases.

| Production domain Java | Native LOC | Spring LOC |
| --- | ---: | ---: |
| Petstore | 125,952 | 13,440 |
| Bank Deposit | 81,219 | 8,849 |

LOC counts physical Java lines in the generated domain packages. Tests, shared
bootstrap code and runtime libraries are excluded. Maven verified Java release
21 output with JDK 25.0.5.1. The generator passed 266 tests and the CLI passed
31, including verification of generated fixture projects.

| Classification | Verification boundary |
| --- | --- |
| Native-only | The five Petstore SDK profile and execution-trace cases listed above remain outside the 68-case matrix. |
| Test infrastructure | Native Basic exercises its provider-absent branches. Spring exercises the coordinated branches against its own JDBC request store. The Java harness maps technical entry points and asserts the same business facts with each target's storage layout. |
| Deployment | The Bank Deposit suite uses the one-database `develop` deployment. Separate owner and ledger recovery in the `testing` deployment falls outside the Spring LOCAL target. |
| Comparison scope | Parity covers the assertions of the 158 eligible cases. The Petstore replay assertion also checks the entire Spring reply envelope. |

The canonical triage command found no difftest descriptor for either
demo. It produced zero K2 proposals, edits or replacements.

## Phase 1h readability review

Phase 1h starts from `5bfad74` and preserves the persistence and transaction
behavior covered by [CORE-1 and EXT-2, revision 1](../../EXTENSION-CONTRACTS.md).
The Spring target emits a service per scenario and a controller per exposed
scenario. Source directories and files guide the placement of repositories and
shared rules. Scenario lookup, transaction and settlement components keep each
step near the code that owns its dependencies. SQL and mapper interfaces remain
ordinary MyBatis resources.

The CLI runs Google Java Format before publishing Spring output. The formatter
is a dependency of the generator worker. Scenario entries, source rules and
participant classes use a short Javadoc description from the S++ declaration
name or an adjacent source documentation comment. Generated tests share one
fixture per suite and emit a test class per test declaration.

| Production domain Java | Petstore before | Petstore after | Bank Deposit before | Bank Deposit after |
| --- | ---: | ---: | ---: | ---: |
| Largest top-level class, physical lines | 6,790 | 533 | 4,839 | 588 |
| Most constructor dependencies | 16 | 7 | 20 | 7 |
| Total physical Java lines | 13,208 | 17,522 | 8,869 | 14,973 |
| Top-level Java types | 114 | 228 | 91 | 158 |

The counts use `src/main/java/com/servpp/generated/<domain>` with the default
package. They include models, mappers, controllers, and services and exclude
test sources and shared application infrastructure. Long participant signatures
still mirror the S++ contracts, particularly for cash deposit and reversal.
Petstore has two test-only overrides with eight constructor parameters each.

| Spring acceptance | H2 | PostgreSQL 16.14 |
| --- | ---: | ---: |
| Petstore | 68/68 | 68/68 |
| Bank Deposit | 90/90 | 90/90 |

Recursive comparisons of the native `generate` output against `5bfad74`
matched all 1,178 Petstore files and 785 Bank Deposit files byte for byte.

## Phase 1i resource HTTP endpoints

The Spring target derives public routes for scenarios exposed by APP `web`.
It uses the first identified persisted participant as the primary resource,
falling back to the first keyed lookup and then to the first participant backed
by a table. A role uses its mapped player's resource name and the role's key
names. Lookups can supply prerequisites for a create. When the scenario inserts
a participant without updating the existing primary participant, the first
inserted participant becomes the resource for the collection POST.

Spring and Nest use kebab-case model names and inflect the last word. A final
`s` stays unchanged (`BillingTerms` becomes `billing-terms`), except that
`ss` and `us` take `es` and `analysis`, `basis` and `crisis` change
`is` to `es`. A consonant plus `y` changes to `ies`, endings `x`,
`z`, `ch` and `sh` take `es`, and other names take `s`. Use APP
`@parameter(path="...")` for irregular names or to pin a previous spelling.
Declared paths have priority over inferred routes. APP primary key fields form
the path in declared order, including composite keys. When a key is a
reference, join its field names and capitalize the first letter of each
subsequent name. For example, `Cart.buyer` references a buyer keyed by
`membershipNumber`, so `buyer.membershipNumber` becomes
`{buyerMembershipNumber}`. Spring and Nest bind that path value to the
nested key and omit the key from the request schema. Other required fields
of the reference stay in the request. If two derived names coincide, the
emitter prefixes the later name with the participant name and adds a numeric
suffix if needed.

A read-only scenario or query entry with only path keys (or no input)
uses GET. With additional inputs, the public operation uses POST with a participant body. The original
GET with its query parameters stays callable as a compatibility route and is
hidden from Spring OpenAPI. An unkeyed collection read appends the scenario
name to its POST path to leave the collection POST available for creation.
An explicit APP method wins, including GET with query parameters. A mutation of
an existing resource uses POST followed by its key and the kebab-case scenario
verb. The emitter drops a trailing resource name from that verb. An `add`
scenario that updates its parent and inserts a model named for a child of that
parent posts to the child collection. For example, `addLine` inserts an
`InvoiceLine` and updates an `Invoice`, producing
`POST /invoices/{invoiceId}/lines`. A collection create returns 201. If derived
routes collide, the emitter appends the scenario name and, if needed, prefixes
the domain. Explicit routes take their declared form.

Derived JSON requests group inputs by participant wire name. For example,
`{"debit":{"amount":5},"credit":{"amount":5}}` keeps both field names.
Path keys, facts loaded for identified participants and scalar facts assigned
unconditionally before their first read stay out of the body. A participant
with no remaining inputs is omitted. Arrays and scalars use their participant
names directly. Successful resource replies keep the existing flat names
and disambiguating prefixes. Rejected resource requests
return `application/problem+json` with a stable `code`. The default status is
400 for `PERSISTENCE_NOT_FOUND`, `PERSISTENCE_VERSION_CONFLICT` and other
unmapped business rejections. The [resource name rules](../app-interface-adapters.md)
assign 404 or 409 to some codes, including 404 for `PARTICIPANT_NOT_IDENTIFIED`.
APP can assign domain-specific statuses
with `@rejectionStatus`. The OpenAPI response description lists candidate
codes for that operation and status. A malformed body or path value returns
400 with `MALFORMED_REQUEST`.

The default OpenAPI tag is the SPP domain. Use
`@parameter(tag="Billing") { readInvoice; }` to override it. The same
annotation can include the path and method. The
[APP reference](../app-interface-adapters.md) describes how field
documentation, nullable fields and check codes reach the contract.

Clients sending a flat JSON body must group the existing values under the
participant names or keep the original wire mapping with an explicit
`@payload` request. Clients can migrate GET reads individually. For example,
send `{"payment":{"gross":10}}` to `POST /transfercase/preview-payment`
in place of `GET /transfercase/preview-payment?gross=10`. A route that uses a
corrected plural also needs a path update. A gateway rewrite can retain the
previous public URL when it lacks the domain prefix required by APP paths.

Use an APP `@parameter` annotation to override an ambiguous public path or
method while keeping the derived DTOs. Write the path relative to the domain
and use the primary key names for placeholders. For example, an override for an
invoice read can use `@parameter(method="GET", path="billing/{invoiceId}") {
readInvoice; }` in APP, which publishes `GET /invoicing/billing/{invoiceId}`.
For a reference key use the joined name, as in
`@parameter(method="GET", path="carts/{buyerMembershipNumber}") { readShopCart; }`.
The compiler preserves explicit paths. It rejects a dotted placeholder,
a name shared by two keys, or a key that cannot supply a path parameter.
See the [upgrade note](../app-interface-adapters.md#upgrade-note-reference-keys-in-rest-paths).
For another key name or a custom field projection, declare the companion
`@payload` mapping. Existing explicit APP request and response projections
keep their declared transport contract.

Open `/swagger-ui.html` to exercise the API, or retrieve the OpenAPI document at
`/v3/api-docs`. Emitted projects use the Maven Central
`org.springdoc:springdoc-openapi-starter-webmvc-ui` dependency. Legacy
`POST /api/<domain>.<scenario>` routes are available when
`spp.web.envelope-enabled=true`. The property defaults to false. Generated
`.spptest` and the parity scripts enable the envelope for their established
participant assertions. The envelope routes are hidden from OpenAPI.

The Spring target copies stored player facts into the existing role before it
confirms identification. Numeric bounds retain their exact values through Java
lowering. The generated services allocate a `UnitOfWork` for identification,
guarded revisions or mapped views only when their calls require that state.
Revision tracking is disabled for scenarios that cannot perform guarded
updates. These changes are Spring-target implementations of phase 1i, based on
`140e913` and [CORE-1 and EXT-2, revision 1](../../EXTENSION-CONTRACTS.md).

| Phase 1i acceptance | Spring H2 | Spring PostgreSQL 16.14 |
| --- | ---: | ---: |
| Petstore | 68/68 | 68/68 |
| Bank Deposit | 90/90 | 90/90 |
| Invoicing | 12/12 | 12/12 |
| Wallet ledger | 11/11 | 11/11 |
| Booking | 9/9 | 9/9 |

The portfolio README calls ran against the public REST endpoints on both
databases. The smoke checks also verified the OpenAPI paths and record schemas,
Swagger UI, problem responses and the default status of the envelope routes.
Native generation with the phase 1i CLI and a freshly built `140e913` CLI
matched byte for byte across 2,601 files from these five inputs.

## Snapshot reads and check

A scalar settlement locks and hydrates its rows once and only stages movements, so every amount and condition of the update reads the balance held when the update started; each update call of a transaction is its own settlement and its own bounds check. A top-level `check(expr)` runs inside `SppScalarSettlement.apply(Runnable)`, on rows hydrated with the balances after the transfers and before the bounds of the net result, and rejects with `QUANTUM_CONSTRAINT_REJECTED`. A collection settlement whose amount reads a balance stays a build error. `scripts/quantum-snapshot-parity.sh` runs the same `.spptest` on both targets; the native result is checked in `QuantumSnapshotBackendsTest`.

## Locked list selects and the read cache

Rows returned by a repository select or a unique lookup with `lockRows` are registered in `SppTxRows` (`sppHeld`), so a later
read by key reuses the image instead of locking the row again. Tables with `readCache: caffeine` get the helper
`SppReadCache`: primary-key reads and key-less repository queries are served per process. A hit is the cached object; a commit evicts the primary keys it wrote and drops the table's queries (a write of unknown key drops the
table). Output without the key is unchanged.
