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
