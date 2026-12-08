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
