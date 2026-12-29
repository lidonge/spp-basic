# Emit a standalone NestJS project

Phase 0. Baseline `792c63c`. The CLI adds `spp build --target ts-nest`
for Node 22 and PostgreSQL 16. The generated project uses NestJS, Kysely,
node-postgres, decimal.js and Vitest. It runs in one process with LOCAL
database transactions and needs no S++ runtime. The compatibility contract is
[CORE-1 and EXT-2, revision 1](../../EXTENSION-CONTRACTS.md).

| Source construct | TypeScript and PostgreSQL mapping |
| --- | --- |
| `check` | Generate validation methods that throw a typed rejection with the source code. Let the rejection escape the active transaction before mapping it to HTTP. |
| `calculate` | Generate deterministic functions using decimal.js. Preserve exact addition, subtraction, multiplication and terminating division. Apply DECIMAL128 precision (34 digits, HALF_EVEN) only to repeating quotients and where required for transcendental operations. Apply explicit rounding and assignment rules at their source boundaries. |
| `query` | Select typed rows through Kysely with bound parameters. Keep row locks or equivalent revision guards across dependent reads and writes. |
| `update` | Emit parameterized INSERT, UPDATE and DELETE statements. Enforce required row counts and preserve rejection and rollback semantics. |
| `quantum update` | Evaluate the amount once and perform two guarded SQL writes in one LOCAL transaction. Both writes must affect one row. Use the source lower and upper bounds and abort on a missing row or violated bound. A same-position transfer has zero net movement. Reject settlement shapes whose final bounds cannot be checked with this lowering until net settlement is available. |
| Serial scenarios | Generate a service method with calls in source order. Pass the Kysely transaction explicitly to every dependent operation and keep separate source transaction boundaries when supported. |
| Roles and `take` | Generate typed projections using resolved aliases and paths. Propagate mapped changes and preserve the lifetime of views and persisted snapshots. |
| Enums | Emit string-valued constants and types with the resolved wire codes. |
| Dates and math | Use date-only helpers for calendar arithmetic. Lower decimal math and rounding with decimal.js and use integer operators only where their source semantics match. |
| APP and PHY | Generate SQL DDL and typed Kysely queries from resolved tables, keys, column mappings, decimal sizes and query predicates. Report unsupported physical adapters or distributed modes at build time. |
| Errors | A Nest exception filter emits `application/problem+json` with a stable code. Keep APP status overrides and phase 1i defaults. |
| REST | Reuse phase 1i route derivation, including resource paths, nested creates, composite keys, field projections and explicit route overrides. Generate Nest controllers with path, query and body inputs. |
| `.spptest` | Translate the parsed fixture, request, seed and assertion model to Vitest, with isolated PostgreSQL schemas and HTTP, reply and database assertions. |

The Nest target emits a static `openapi.json` next to `schema.sql`. It describes
public APP routes, including `@payload` projections, participant request objects,
domain tags (`@parameter(tag="Payments")` overrides the default), and problem
responses. It omits legacy GET aliases and the test envelope. The generated
server does not require a Swagger runtime dependency.

The opt-in participant envelope returns the scenario's participant facts on a
business rejection, including facts set before the rejection. Public resource
routes return the standard problem response.

The targets share the typed compiler front end, APP route derivation and the
parsed test model. Java and TypeScript lower the resolved rules independently.
The parity method follows
[Spring phases 1f and 1i](emit-spring-mybatis.md#phase-1f-request-coordination-and-bank-deposit).
Run the same business cases and compare statuses, reply facts and semantic
database state. Generated services, controllers and tests compile directly
from the fixture sources without modifying them.

In a transfer, an interim debit cannot commit separately from its credit.
The writes and any transfer journal belong to one PostgreSQL transaction.
Multiple databases, distributed AT/XA/TCC/Saga, QService and the central
quantum store are outside this target. Request replay and uncertain commit
handling require explicit support before accepting affected APP policies.

| Phase | Work | Estimate |
| --- | --- | --- |
| 1a | Standalone project, shared route derivation, scalar rules and LOCAL persistence for Invoicing | 4–6 engineering days |
| 1b | Vitest translation, PostgreSQL isolation and Invoicing REST parity | 2–3 days |
| 1c | Two-leg quantum transfer, mapped participants and Wallet Ledger parity | 3–5 days |
| 1d | Wider query, role, math and date coverage with additional demo parity | 4–7 days |
| 1e | Local request coordination, failure dispositions and recovery tests | 5–8 days |

The phase 0 gate is a clean `npm ci && npm run build`, all 12 Invoicing
cases on PostgreSQL 16 and the README HTTP walkthrough. Compare native and
Spring output byte for byte with the baseline. Wallet Ledger's 11 cases are
the optional next gate after Invoicing is green.

## Running the prototype

```sh
spp build --target ts-nest --source src/main/spp --tests src/test/spp --out target/nest
cd target/nest
npm ci
npm run format
npm run build
DATABASE_URL=postgres://user:password@localhost:5432/database npm test
```

Generator default: when tests are generated the project also gets a
`vitest.config.ts` that sets `testTimeout` and `hookTimeout` to 30 seconds.
Each generated test creates an isolated database schema, which can exceed the
5 second Vitest default on a loaded or fsync-bound database (full CardDemo
runs saw such timeouts). It is test tooling, not business behaviour.

The prototype accepts one domain with scalar APP tables and a single LOCAL
transaction in each mutating serial scenario. It lowers checks, calculations,
keyed CRUD, conditional steps, same-field role lookups, and one fixed-scale
two-leg transfer per transaction. The functional Vitest translation covers
fixtures, requests, scalar stored and reply assertions, and committed transfer
journal assertions. Invoicing and Wallet Ledger exercise these paths.

General APP queries and payload projections, date operators, computed roles,
multi-leg net settlement, APP request coordination, and parameterized `.spptest`
cases remain follow-up work. Unit tests run: `given` (objects and arrays),
`expect accepted` / `expect rejected`, `reply` assertions and keyed stored-row
assertions work, and so do assertions on a field of a participant after the rule
ran (`expect shopOrder.subtotal == 120`, `expect goodss.size == 1`), as on the
native and Spring targets. The public routes follow phase 1i
without generating the Swagger UI.

## Community key and storage shapes (TSGAP, 2026-12-16)

These shapes work in the Community target (LOCAL mode, one PostgreSQL database). None of them is
a tunable: each follows from what the APP and PHY already declare, so there is no new APP key.

| Shape | TypeScript and PostgreSQL mapping |
| --- | --- |
| Foreign key to a composite key | One local column per key part of the referenced table, named `<property>_<part>` or by the APP mapping, in the referenced key order. Declared indexes over the foreign key cover all of its columns. No SQL FOREIGN KEY constraint is emitted. |
| Composite key in a quantum transfer | The leg names every key column and passes the key parts in key order. The row is locked and updated by all parts. The transfer journal names the row as `spp-composite:` plus the base64url of each part joined with `.`, the encoding of the native transfer journal. Key parts are `int`, `long`, `String`, `boolean` or enum facts. A role played by an entity in another domain of the same LOCAL application uses the mapped key parts in the provider table’s key order. |
| Explicit collection persistence | `persist rows upsert`, `insertIfAbsent` and `delete` apply to each row inside the same transaction. Each row supplies the full primary key. These operations work without `compareVersion`. |
| Explicit insert numbering | `persist row insert ... number(row.code, "RC") createRow;` fills a missing or blank direct business String field before key validation. |
| Shared members in LOCAL transactions | A keyed member has one stored row and one link per owning collection. A member selected from an owner can be a transfer endpoint. A leading member append may create the row and assign its configured business number before the transfer uses it. Removing or moving links and settling the member's positions commit in the same source transaction. The member is removed when its final link is removed and its positions are zero. |
| Local scenario idempotency | Explicit APP `idempotency key` scopes use the [local scenario policy](../local-order-keys.md) at service entry with PostgreSQL storage. String, integer and boolean key facts are supported. |
| MyBatis mapped query | Use a static `<select>` with bound `#{...}` parameters. Quoted identifiers retain their spelling. Express optional filters as SQL predicates and inline any fragments from `<include>`. |
| Several PHY repositories and backends | Accepted when every repository, backend and quantum store resolves to the one JDBC datasource and schema. Tables from all of them share one `schema.sql`. A second datasource or schema is already refused by the LOCAL deployment check (`COMPILATION_FAILED`) and stays an Enterprise setting. |
| Stored scalar array (`long[]`, `String[]`, ...) | One `TEXT` column holding the JSON array, read back through the same scalar decoder as a request. |
| Quantum update argument that is a member of a participant | `move(batch.plan, balances)`: the alias is a path. Such a member can feed the update but cannot itself be a transfer endpoint. |
| Pick inside an `each` loop of a quantum update | Lowered in the lock loop and again in the stage loop, so each member is locked once and staged against the same holder. |
| Snapshot reads, `check` and update boundaries | The rows of an update are locked and hydrated once; `stage` only records movements, so every amount and condition reads the balance the position held when the update started. Each `quantum update` call is its own command: its own lock, stage and apply, and its own bounds on its own net result (two consecutive updates are no longer merged into one settlement). A top-level `check(expr)` runs inside `apply`, on facts hydrated with the balances after the update, before the bounds of the net result, and rejects with `QUANTUM_CONSTRAINT_REJECTED`. The cross-backend test is `scripts/quantum-snapshot-parity.sh` with `QuantumSnapshotBackendsTest`. |

The Nest emitter accepts `transfer`, `if`, `each`, `pick` and blocks in a quantum
update, plus the keyed shared-member forms above. Shared-member storage requires
a scalar String or integer identity and a flat member row. A transaction can
also contain a direct calculation that changes those collections. The emitter
diagnoses general mixed statements in quantum updates outside these forms.

A LOCAL push group without a hosted backend executes its checked services in
the application. APP schedules and distributed push groups are still refused.
A member loop can select or create a row inside a branch. The selected legs
join the scalar transfers in one ordered lock and net settlement. Member removal
checks the balance after settlement. Choosing a new member in a loop by a
balance that requires this lock is unsupported.

The generator includes a TypeScript adapter for a stored collection bound to
`spp.lib.LinkedOrderedQueue` with no parameters. The queue preserves equal-key
insertion order. Member rows and links stay in PostgreSQL. Other JVM collection
classes without a Nest adapter are rejected.

The Nest target supports invocation tracing and the named
[durable insert hook](../durable-async-service.md). It rejects other JVM
technical service implementations.
