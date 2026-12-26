# PostgreSQL parity for generated NestJS projects

The runner compiles an original S++ source tree and its `.spptest` suites into
a new standalone project. It checks Node 22, formats and builds the generated
TypeScript, verifies PostgreSQL 16, and runs Vitest. The generated project
contains `vitest-results.json` when Vitest runs.

```sh
export DATABASE_URL='postgres://user:password@localhost:5432/database'
scripts/ts-parity/verify.sh \
    sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar \
    /path/to/src/main/spp /path/to/src/test/spp /tmp/generated-nest develop
```

Use an isolated test database. Each Vitest case creates and drops its own
schema. Supply the appropriate APP environment for the corpus. The runner
returns a nonzero status if emission, dependency installation, compilation,
or the suite fails. Bank Deposit's Java suites require a separate Vitest
translation.

## Basic tutorial

Build the Basic CLI, set `DATABASE_URL` as above, then run:

```sh
scripts/ts-parity/verify-tutorial.sh \
    sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar
```

The runner emits the tutorial using `--target ts` and `--target spring-mybatis`,
starts NestJS and Spring on ephemeral loopback ports, and compares the complete
HTTP status and JSON reply for `GET /ledger/preview`. It also runs both targets'
native translations of the same SDK cases for repository queries, decimal
calculation, and LOCAL quantum settlement. The transfer cases assert both
persisted balances after a commit and after each bounds rejection.

This check covers one PostgreSQL database on the NestJS side and embedded H2 on
the Spring side. Distributed transaction modes, QService, the central quantum
store, and recovery across process or database failures are outside this check.

## Keys reached through a reference

Use the same CLI and an isolated PostgreSQL 16 database with Node 22,
JDK 25 and Maven on the path. Run the `parity-route-keys` check with

```sh
scripts/ts-parity/verify-route-keys.sh \
    sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar
```

The runner builds Spring and NestJS twice, once for the route keys fixture
and once for Petstore. Each pair listens on ephemeral loopback ports. Spring
uses H2. NestJS creates and drops a schema per project, so the database user
needs permission to create schemas. The fixture covers reads, writes and
numeric keys. Petstore registers a buyer over HTTP and reads that buyer's
cart with `GET /carts/M-1` without a body or query string.
