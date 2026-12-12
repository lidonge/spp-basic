# First S++ scenario

Follow the [S++ tutorial](../../../docs/tutorial/spp-tutorial.md) to check,
generate, compile and run this input with the open basic SDK. `prepare` creates
an example amount of 7, `twice` changes it to 14, and `verifyAmount` checks the
result. APP declares `preview` as a generic example-runner entry.

No business database, account or official enhanced module is needed. The runner
uses H2 for technical storage; its driver is added by the tutorial commands.

`VerifyTutorial.java` is an acceptance adapter: it invokes the generic runner and
asserts the business result. The runner's own PASS line only means no technical
exception escaped. All business preparation, calculation and checks stay in SPP.

## Standalone NestJS service

With the Basic CLI, Node.js 22, and a PostgreSQL 16 connection string in
`DATABASE_URL`, generate and run the tutorial service:

```sh
spp build --target ts --source sdk-tools/samples/tutorial/src/main/spp --out target/tutorial-nest
cd target/tutorial-nest
npm ci
npm run build
npm start
```

In another terminal, send the preview request:

```sh
curl -sS -H 'Content-Type: application/json' -d '{}' http://localhost:8080/ledger/preview
```

The response is `{"amount":14}`. The tutorial has no database schema to apply.
The [tutorial parity runner](../../../scripts/ts-parity/README.md) compares
this response with generated Spring and checks LOCAL queries and settlement
using the SDK's database fixtures.
