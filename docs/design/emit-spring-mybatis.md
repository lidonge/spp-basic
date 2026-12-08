# Emit a standalone Spring Boot and MyBatis project

Owner idea 12-08, revision 1. Baseline `c0c0f27`. The current generator produces Java that calls the S++ execution engine. This target shares the typed front end and emits a separate Maven project for maintainers who work directly in Spring and MyBatis.

| Input | Java and SQL mapping |
| --- | --- |
| `check` | A validation method throws `BusinessException` with a stable source rejection code. A throw must escape the Spring transaction before the web layer translates it. Scoped check exits require their own lowering. |
| `calculate` | Deterministic Java with no I/O. Use exact `BigDecimal` arithmetic for addition, subtraction, multiplication and terminating quotients, matching the native compiler. Use `MathContext.DECIMAL128` (34 significant digits, HALF_EVEN) for repeating quotients and transcendental results. Apply the declared rounding at the assignment or explicit round operation. Preserve source overflow and division errors. |
| `query` | A typed mapper method runs a MyBatis XML select. A scenario that reads and then writes the same persistent row must keep the read lock or equivalent optimistic revision check. |
| `update` | Mapper insert, update or delete with bound JDBC parameters. Check affected rows wherever the source contract requires a row to exist. |
| `quantum update` | Lower a supported two-leg transfer to two guarded SQL writes in a Spring transaction. Never publish a debit separately from its credit. |
| Serial scenario | A Spring `@Service` executes calls in source order. Annotate the scenario method only when its body fits one source transaction or a read-only boundary. For multiple source transactions, use separate proxied service methods with the original boundaries and propagation. An annotation on a self-invoked method cannot establish a boundary. |
| Roles and take | Generate explicit field access, aliases and role projections from resolved mappings. Use direct setters or records. Preserve aliases and distinguish call-scoped views from persisted snapshots. MapStruct adds a second mapping layer here. |
| Enums and dates | Use Java enums with explicit wire codes where needed. Use `LocalDate.plusDays` and `TemporalAdjusters.lastDayOfMonth` for date operations. Use `BigDecimal.abs`, direct integer powers where equivalent, and a small decimal helper for remaining operations such as `.ln`. A binary floating-point approximation cannot reproduce decimal `.ln`. |
| APP and PHY | Preserve resolved tables, column mappings, keys, numeric sizes and nullability in `schema.sql` and mapper XML. Translate APP predicates to parameterized SQL and retain selection order and multiplicity. Reject external SQL adapters, unsupported physical bindings and raw substitution. |
| Errors | `@RestControllerAdvice` maps typed exceptions to the existing wire envelope, with messages in `messages.properties`. Source message keys remain stable across locales. |
| REST | Group controllers by domain. Derive routes, headers, request DTOs and response DTOs from the APP and native API contract. Custom path/body projections and localized replies need explicit lowering. |
| Tests | Compile the same `.spptest` request, seed and assertion tree into JUnit 5 with Spring Boot Test and H2. Compare HTTP status, decoded response or error, and semantic database state after each case. Native journal tables and relational balance tables can represent the same facts differently. |

## Local transfer semantics

A supported transfer evaluates the amount once. On a zero-floor source with a nonnegative amount, the debit can use `UPDATE account SET balance = balance - #{amount} WHERE id = #{id} AND balance >= #{amount}`. The credit applies the exact same amount. Both statements must affect one row. A missing row, violated bound or thrown exception aborts the Spring transaction. Use source bounds, including nullable bounds and destination upper bounds. An intermediate debit and credit against the same row and column must be recognized as a net-zero movement. A source transaction whose final settlement can legally offset an interim deficit needs net settlement lowering or a compile error. Keep participant hydration and source error precedence when adding wider coverage.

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
table order, applies each bound to the proposed final balance in SQL and returns
the committed balances. A failed second update rolls back the first. An atomic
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

APP business-number prefixes retain the native UUID format and preserve supplied
values. The web layer establishes APP request metadata and uses Spring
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

Status is a review of the baseline lowerers at `ab890c5`. Supported denotes an
existing lowering. Partial denotes restrictions on argument, storage, expression
or execution shapes, or missing semantics within the listed feature. This is a
static inventory, so passing a lowering check does not establish runtime parity.

| Construct | Petstore | Bank Deposit | Baseline |
| --- | ---: | ---: | --- |
| `.spptest Accepted` | 56 | 0 | Supported |
| `.spptest Array` | 23 | 0 | Supported |
| `.spptest Compare` | 101 | 0 | Partial |
| `.spptest Fake` | 27 | 0 | Unsupported |
| `.spptest Fixture` | 8 | 0 | Supported |
| `.spptest Given` | 9 | 0 | Partial |
| `.spptest Journal` | 10 | 0 | Supported |
| `.spptest Locale` | 1 | 0 | Supported |
| `.spptest Object` | 272 | 0 | Supported |
| `.spptest Reference` | 113 | 0 | Supported |
| `.spptest Rejected` | 9 | 0 | Supported |
| `.spptest ReplyValue` | 16 | 0 | Unsupported |
| `.spptest Request` | 63 | 0 | Partial |
| `.spptest Suite` | 3 | 0 | Supported |
| `.spptest Test` | 27 | 0 | Partial |
| `.spptest Transfer` | 6 | 0 | Supported |
| `.spptest Use` | 70 | 0 | Supported |
| `.spptest database comparison` | 51 | 0 | Partial |
| `.spptest executable case` | 28 | 0 | Partial |
| `.spptest reply comparison` | 50 | 0 | Supported |
| `.spptest scenario declaration` | 23 | 0 | Partial |
| `.spptest unit declaration` | 4 | 0 | Unsupported |
| `APP REST projection` | 1 | 0 | Supported |
| `APP application` | 1 | 1 | Supported |
| `APP business number` | 5 | 3 | Supported |
| `APP column mapping` | 2 | 0 | Unsupported |
| `APP deployment environment` | 4 | 2 | Partial |
| `APP foreign key` | 7 | 8 | Unsupported |
| `APP header` | 8 | 2 | Supported |
| `APP index` | 3 | 0 | Supported |
| `APP local service binding` | 18 | 0 | Partial |
| `APP mapped storage current` | 1 | 0 | Unsupported |
| `APP mapped storage snapshot` | 2 | 3 | Unsupported |
| `APP mapper` | 1 | 0 | Partial |
| `APP physical backend` | 4 | 1 | Partial |
| `APP primary key` | 13 | 20 | Partial |
| `APP quantum store adapter` | 2 | 1 | Partial |
| `APP reply format` | 1 | 0 | Supported |
| `APP repository adapter` | 4 | 1 | Partial |
| `APP request policy` | 2 | 2 | Unsupported |
| `APP role provider play` | 3 | 0 | Unsupported |
| `APP startup` | 3 | 0 | Partial |
| `APP table` | 15 | 17 | Partial |
| `APP technical hook after` | 256 | 175 | Supported |
| `APP technical hook before` | 256 | 175 | Supported |
| `APP technical hook failure` | 256 | 175 | Supported |
| `APP web entry` | 28 | 8 | Partial |
| `Atomic calculate` | 72 | 36 | Partial |
| `Atomic check` | 32 | 34 | Partial |
| `Atomic delete` | 1 | 0 | Partial |
| `Atomic find` | 21 | 17 | Partial |
| `Atomic insert` | 18 | 17 | Partial |
| `Atomic node AssignExpression` | 286 | 253 | Partial |
| `Atomic node CalculationControl` | 173 | 178 | Partial |
| `Atomic node CalculationRule` | 26 | 65 | Partial |
| `Atomic node CalculationServiceCall` | 2 | 12 | Unsupported |
| `Atomic node QuantumTransferStatement` | 11 | 13 | Partial |
| `Atomic node RequireStatement` | 48 | 97 | Partial |
| `Atomic null` | 14 | 9 | Partial |
| `Atomic quantum` | 18 | 3 | Partial |
| `Atomic query` | 58 | 16 | Partial |
| `Atomic update` | 58 | 16 | Partial |
| `Calculation BLOCK` | 72 | 97 | Supported |
| `Calculation BREAK` | 14 | 17 | Unsupported |
| `Calculation CASE` | 16 | 16 | Unsupported |
| `Calculation EACH` | 45 | 13 | Supported |
| `Calculation LOCAL` | 22 | 33 | Supported |
| `Calculation SWITCH` | 4 | 2 | Unsupported |
| `Call calculate collection` | 20 | 10 | Partial |
| `Call calculate collection cross-domain` | 1 | 0 | Unsupported |
| `Call calculate scalar` | 71 | 47 | Partial |
| `Call check collection` | 7 | 7 | Partial |
| `Call check scalar` | 62 | 65 | Partial |
| `Call delete collection` | 5 | 0 | Unsupported |
| `Call find collection cross-domain` | 8 | 0 | Unsupported |
| `Call find scalar` | 50 | 39 | Partial |
| `Call find scalar cross-domain` | 3 | 0 | Partial |
| `Call identify` | 56 | 37 | Supported |
| `Call insert collection` | 10 | 2 | Partial |
| `Call insert collection cross-domain` | 2 | 0 | Unsupported |
| `Call insert scalar` | 22 | 16 | Partial |
| `Call insert scalar cross-domain` | 1 | 0 | Partial |
| `Call quantum bound` | 22 | 15 | Partial |
| `Call quantum collection cross-domain` | 6 | 0 | Unsupported |
| `Call quantum scalar` | 4 | 3 | Partial |
| `Call quantum scalar cross-domain` | 1 | 0 | Unsupported |
| `Call query collection` | 6 | 4 | Partial |
| `Call query collection cross-domain` | 1 | 0 | Unsupported |
| `Call role adapter` | 3 | 2 | Partial |
| `Call update scalar` | 18 | 5 | Partial |
| `Call update scalar cross-domain` | 1 | 0 | Partial |
| `Collection formal` | 80 | 27 | Supported |
| `Declaration Enum` | 11 | 6 | Partial |
| `Declaration SppClass` | 52 | 13 | Supported |
| `Declaration contract` | 24 | 6 | Supported |
| `Declaration entity` | 3 | 1 | Supported |
| `Declaration reference` | 17 | 0 | Partial |
| `Declaration role` | 11 | 48 | Partial |
| `Execution block parallel` | 11 | 5 | Partial |
| `Execution block serial` | 37 | 31 | Supported |
| `Expression AssignExpression` | 286 | 253 | Partial |
| `Expression BlankLiteral` | 19 | 19 | Supported |
| `Expression CalculationFunction` | 19 | 35 | Partial |
| `Expression CalculationReference` | 684 | 1067 | Partial |
| `Expression EnumValue` | 87 | 121 | Supported |
| `Expression Literal` | 101 | 321 | Supported |
| `Expression OperationExpression` | 97 | 656 | Partial |
| `Expression ParticipantConstruction` | 45 | 12 | Supported |
| `Field collection participant` | 6 | 1 | Supported |
| `Field quantum scalar BigDecimal` | 3 | 10 | Supported |
| `Field quantum scalar int` | 8 | 0 | Partial |
| `Field scalar BigDecimal` | 27 | 81 | Supported |
| `Field scalar String` | 93 | 67 | Supported |
| `Field scalar boolean` | 4 | 21 | Supported |
| `Field scalar enum` | 11 | 6 | Supported |
| `Field scalar int` | 19 | 54 | Supported |
| `Field scalar participant` | 89 | 23 | Supported |
| `Function append` | 12 | 2 | Supported |
| `Function copy` | 4 | 0 | Unsupported |
| `Function dateDay` | 0 | 1 | Unsupported |
| `Function dateEpochDay` | 0 | 1 | Unsupported |
| `Function dateMonth` | 0 | 1 | Unsupported |
| `Function dateYear` | 0 | 1 | Unsupported |
| `Function isGregorianDate` | 0 | 5 | Unsupported |
| `Function max` | 0 | 8 | Unsupported |
| `Function min` | 0 | 7 | Unsupported |
| `Function roundDown` | 0 | 7 | Unsupported |
| `Function roundHalfUp` | 3 | 1 | Unsupported |
| `Function variableDepositFee` | 0 | 1 | Supported |
| `Operator !` | 5 | 23 | Supported |
| `Operator !=` | 24 | 56 | Supported |
| `Operator &&` | 5 | 127 | Supported |
| `Operator (` | 0 | 22 | Supported |
| `Operator *` | 2 | 19 | Supported |
| `Operator +` | 2 | 35 | Partial |
| `Operator -` | 2 | 39 | Partial |
| `Operator /` | 0 | 7 | Supported |
| `Operator <` | 1 | 5 | Partial |
| `Operator <=` | 0 | 18 | Partial |
| `Operator =` | 286 | 253 | Supported |
| `Operator ==` | 38 | 169 | Supported |
| `Operator >` | 7 | 24 | Partial |
| `Operator >=` | 7 | 45 | Partial |
| `Operator \|\|` | 4 | 67 | Supported |
| `PHY executionTrace` | 2 | 0 | Partial |
| `PHY numeric binding` | 3 | 1 | Supported |
| `PHY requestIdempotencyAdapter` | 1 | 1 | Unsupported |
| `Prefab` | 0 | 1 | Supported |
| `Repository hydration` | 18 | 19 | Partial |
| `Repository predicate EQ` | 15 | 18 | Partial |
| `Repository predicate EQ nested` | 5 | 4 | Partial |
| `Repository query` | 2 | 0 | Partial |
| `Repository write delete` | 1 | 0 | Partial |
| `Repository write insert` | 15 | 17 | Partial |
| `Repository write update` | 7 | 3 | Partial |
| `Role hydration` | 13 | 4 | Partial |
| `Scalar formal` | 442 | 452 | Supported |
| `Scenario conditional` | 4 | 4 | Supported |
| `Scenario serial` | 34 | 18 | Partial |
| `Scenario serial readonly` | 1 | 9 | Partial |
| `Scenario system result` | 1 | 2 | Unsupported |
| `Transaction REQUIRED` | 28 | 8 | Supported |
| `Transaction parallel update plan` | 28 | 8 | Partial |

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
