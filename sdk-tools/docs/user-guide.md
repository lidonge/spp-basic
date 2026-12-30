# S++ SDK user guide

This guide covers the current `1.0-SNAPSHOT` SDK source layout and the 0.1.2
extension configuration. It is the English user-facing entry point. Start with
the [tutorial](../../docs/tutorial/spp-tutorial.md) for a complete executable
example; use the [technical services manual](builtin-technical-services.md) for
paid-edition runtime facilities. Version numbers in commands identify this
checkout, not a claim that these artifacts are already published.

## Choose an edition

| Capability | Open basic SDK | Official member SDK |
| --- | --- | --- |
| Local language analysis and business generation | Included | Included |
| Account required for compiler use | No | Yes; signed authorization required |
| Commercial scenario/extension quota | None | Determined by the issued entitlement |
| Basic persistence and optimistic conflict protection | Included | Included |
| Public custom technical extension interfaces | Included | Included |
| Official enhanced implementations | Excluded | Explicit commercial dependencies |
| Language-server navigation and outline | Offline, no login | Offline, no login |

The Apache-2.0 grant covers the allowlisted basic source distribution, not this
entire private development workspace. It imposes no centralized-deployment-only
restriction. Generated business code does not become Apache-2.0 merely because
the compiler produced it; application authors must still respect the licenses of
runtime dependencies. Paid services have their own distribution terms. Third-party
libraries retain their upstream licenses.

## Install and build

Use JDK 25 and Maven 3.9+ (generated projects also target `maven.compiler.release=25`). Node.js 20+ is needed to build/test the VS Code
extension, not to run an installed extension. First-time Maven/npm builds need
their dependency registries. From the SDK source root:

```sh
mvn -Pbasic -pl :spp-basic-cli,:spp-language-server -am install -DskipTests
java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar --help
```

The vendored template modules build in the reactor. A separate `antlrmustache`
checkout is unnecessary. `install` also prepares dependencies for generated
Maven projects built outside the reactor. If the default Maven cache is not
writable, pass `-Dmaven.repo.local=/absolute/writable/repository` consistently to
all Maven commands, including the generated project's build. `spp test` passes
this property of the CLI's own JVM on to the Maven it starts.

In an authorized commercial source workspace, the member build is:

```sh
mvn -Pcommercial -pl :spp-cli -am install -DskipTests
java -jar sdk-tools/cli/target/spp-cli-1.0-SNAPSHOT.jar --help
```

The public source package excludes that module. A member CLI built from an
unconfigured `sdk-release.json` rejects conversion with `AUTH_NOT_CONFIGURED`.
Building the source is not a substitute for a trusted release and entitlement.

For a downloaded binary, obtain the artifact and signed manifest through the
release channel and check the signature with an independently trusted release
key and verifier. A SHA-256 printed beside an untrusted download alone does not
authenticate its publisher. For example, a basic VSIX can be verified with:

```sh
node sdk-tools/release/verify-vsix.mjs \
  --artifact spp-tools-basic-0.1.2.vsix \
  --manifest manifest.json --signature manifest.sig \
  --public-key /trusted/release-public.pem \
  --expected-version 0.1.2 --expected-extension servpp.spp-tools-basic
```

Substitute the actual release's version and extension identity. A `local-test`
signature is development evidence only; do not treat it as an official release.
A ZIP is a distribution container: unpack it, verify its contents according to
the accompanying release instructions, and install the `.vsix` inside it. Do not
rename a ZIP to `.vsix` or assume every ZIP is a VS Code extension.

## CLI reference

Both CLIs accept these commands:

| Command | Purpose |
| --- | --- |
| `--help` | List commands and options |
| `--version` | Report the selected compiler's version/capabilities |
| `status` | Inspect the basic edition or member authorization status |
| `check` | Compile/check input without publishing a generated project |
| `generate` | Publish a new generated Java project directory |

The member CLI additionally supports `login`, `logout` and `unregister`.
The basic CLI does not need or implement an account workflow.

For `check` and `generate`:

| Option | Meaning | Default |
| --- | --- | --- |
| `--source DIR` | Source root containing S++ inputs | `src/main/spp` |
| `--output DIR` | New generated directory (`generate`) | Basic: `target/spp-basic`; member: `target/spp-sdk` |
| `--package NAME` | Java base package, such as `example.generated` | `com.servpp.generated` |
| `--environment NAME` | APP/PHY environment selection | `develop`, unless set by `spp.environment` |
| `--profile NAME` | Physical source profile selection | No explicit selection |
| `--strict` (basic CLI) | Treat conciseness warnings as compilation errors | Off |
| `--timeout-seconds N` | Local execution deadline, 1–3600 seconds | `120` |

An environment and a physical source profile are separate selectors. Make them
explicit in CI when the project has several deployment targets. The execution
deadline, source validation and path restrictions are resource protection, not a
basic-edition commercial quota.

```sh
java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar check \
  --source sdk-tools/samples/tutorial/src/main/spp --environment develop
java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar generate \
  --source sdk-tools/samples/tutorial/src/main/spp --output target/first-app \
  --package example.generated --environment develop --timeout-seconds 120
```

Generation refuses an existing output directory and source symlinks. It takes a
local input snapshot and publishes the completed output atomically. Check uses
temporary output and cleans it up. Source-directory scripts are not executed.
Compiler work remains local; optional member usage events do not upload source.

### Automation and diagnostics

Stdout is a single JSON object. Success has `ok: true` and a `result`; failure has
`ok: false` and an `error` with `code` and `message`. Read diagnostics from stderr.
Do not parse human-readable compiler logs as the result protocol.

```sh
java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar check \
  --source sdk-tools/samples/tutorial/src/main/spp \
  > check-result.json 2> check-diagnostics.log
```

Both CLIs return zero on success and nonzero on failure. Their detailed exit-code
mappings differ: use the JSON error code for classification rather than assuming
a member authorization exit code also applies to the basic CLI.

The basic compiler reports redundancy on stderr with a source-relative path,
one-based line and column, a stable `SPP_REDUNDANT_*` code and a suggested S++
construct. The language server publishes the same warnings for open documents,
including unsaved changes. Use `spp-basic check --strict` to enforce them in CI
or add `--strict` to `generate` to reject a redundant source before publication.

### Member sign-in and credentials

```sh
java -jar spp-cli.jar login
java -jar spp-cli.jar status
java -jar spp-cli.jar generate --source src/main/spp --output target/member-app
java -jar spp-cli.jar logout
```

`login` displays a fixed confirmation page and a one-time code. Complete the
browser workflow for that installation. The CLI does not ask for your account
password. `logout` clears local CLI credentials and cached authorization;
`unregister` revokes the current installation online and clears its local state.
Plugin credentials and CLI credentials are separate stores.

On POSIX, CLI credentials use a private directory and files (0700/0600).
`SPP_HOME` changes their location, not the trusted authorization endpoint or key.
The extension uses VS Code SecretStorage and passes credentials through stdin.
For controlled automation the member CLI accepts `--token-stdin`; provide a JSON
object containing `accessToken` through a protected input stream and close that
stream. Do not put live tokens in arguments, repository files or shared logs.
A signed lease determines offline validity; network failure does not extend its
hard deadline. A source build lacking production trust material is expected to
refuse authorization.

## Native S++ tests

Add `.spptest` files under `src/test/spp`. The file declares a domain and can
declare an APP deployment with `application name;`. Each unit data row and
functional test starts a generated application with a private H2 database.

```spp
domain petshop;
application petstore;

unit test "Stock receipt requires a positive quantity" for checkStockReceiptQuantity {
    cases (quantity, expected) { (2, 2); (10, 10) }
    given stockReceiptAgreement { quantity = quantity }
    expect accepted;
    expect stockReceiptAgreement.quantity == expected;
}

test "A blank buyer credential is rejected" scenario placeShopOrder {
    request { buyer = { membershipNumber = "" } }
    expect rejected MEMBERSHIP_NUMBER_REQUIRED;
}
```

A unit test starts its atomic service when it reaches the first expectation.
A functional test can send multiple scenario requests, using `request Scenario
{ ... }` for subsequent scenarios. Use the S++ participant name to group
request facts. Unqualified fields work when exactly one participant has that
field. `reply.path` reads the latest reply in expectations and can provide the
input to a later request. Use `reply.orders[0].status` to index a collection and
`reply.orders.size` to count its rows.

`given Entity key { ... }` seeds an APP-mapped type with a generated insert
rule. The key can be quoted for values containing punctuation. Use
`expect Entity key.field == value` to read its stored state. A named
`fixture` can hold shared statements, and `use name;` inserts them into the
test. Expectations include acceptance, rejection codes, equality, ordered
comparisons, committed transfers, and the number of committed quantum
transactions in the most recent request. The runner checks quantum conservation
automatically after each invocation.

Use `fake domain.service returns { ... }` for cross-domain calls. Name returned
fields or wrap them in a provider participant name. Supply collections as
`participant = [{field = value}]`, or use `rows` for a single output
collection. A quantum provider fake can declare the effects to apply through
the existing settlement with `transfers = [{ from = "source.balance";
to = "destination.balance"; amount = 5 }]`. An indexed participant such as
`stockLines[0].available` selects a collection row. The runner fails the test
at the request line when a call lacks a fake.

For Maven, bind the generator's `spptestcompile` goal to
`generate-test-sources` and include JUnit Jupiter and H2 in test scope.
Petstore also uses Vintage to run its existing JUnit 4 tests on the same
platform. From the Maven module containing the tests, run:

```sh
spp test
spp test --unit
spp test --functional --file checkout.spptest --name "Empty cart"
```

In a source checkout, the launcher is `sdk-tools/basic-cli/spp`. The shaded
basic CLI JAR also accepts `test` as its first argument. The command reports
S++ file and line, expected and actual values, and returns a nonzero status
for a failure or an empty selection.

Bind `sppdebug` to `process-classes` and `sppcoverage` to `test` for source
maps and coverage. The report is `target/spp-coverage/coverage.tsv` and records
the tests selected in the current run. It gives executable source lines and
both outcomes of mapped conditions, including S++ `if`, `require` and
scenario checks. A transfer's executable body counts toward line coverage.
Class files expose `SPP` through JSR-45, and Java remains the default
stratum. The JDK debugger interface can resolve S++ lines explicitly.
Debugger for Java 0.60.0 still needs S++ editor-side breakpoint translation.
[Debugger for Java breakpoint handler](https://github.com/microsoft/java-debug/blob/0.53.2/com.microsoft.java.debug.core/src/main/java/com/microsoft/java/debug/core/adapter/handler/SetBreakpointsRequestHandler.java#L285-L317)

See the [Petstore test suite](../../examples/demos/petstore/src/test/spp/checkout.spptest)
and [Maven configuration](../../examples/demos/petstore/pom.xml).

## VS Code

Install a verified `.vsix` using **Extensions → … → Install from VSIX…**, or:

```sh
code --install-extension /path/to/spp-tools-basic-0.1.2.vsix
```

Open the project **folder**, trust it if appropriate, and ensure Java 25 is
available on the extension host. With Remote SSH, install the extension and Java
on the remote host; `/home/...` paths are resolved there. A local-machine JAR path
does not identify a remote JAR.

Use `.vscode/settings.json` for project settings:

```json
{
  "spp.sourceRoots": ["src/main/spp"],
  "spp.basePackage": "example.generated",
  "spp.environment": "develop"
}
```

If opening this SDK repository instead, the tutorial root is
`["sdk-tools/samples/tutorial/src/main/spp"]`. Source roots must be a nonempty
list of directories inside the workspace (at most 16); avoid overlapping roots.
`[]` selects no valid source-root configuration. Include the related SPP, APP and
PHY files in the project analysis roots.

Machine-level settings belong in **User Settings**, or **Remote Settings** for
SSH workspaces:

| Setting | Use |
| --- | --- |
| `spp.javaExecutable` | Java executable; defaults to `java` |
| `spp.cliJar` | Trusted CLI override; empty selects the bundled JAR |
| `spp.languageServerJar` | Trusted language-server override; empty selects the bundled JAR |
| `spp.shareUsageEvents` | Optional member usage reporting; defaults to `false` |

Opening the workspace settings file with
`workbench.action.openWorkspaceSettingsFile` is a command, not a setting value.
Put the actual JSON settings in that file. Do not use it as the value of a source
root or JAR path.

Files ending in `.spp`, `.enum`, `.app`, `.phy` and `.rdb` use the S++ language
mode. Syntax support is available without Java or login; trusted-workspace
semantic features need the local language server. Use F12 / Go to Definition,
Go to Declaration, Find All References, hover, the Outline view and workspace
symbols. A service parameter's short name (`account` for an `Account` parameter,
or a name declared with `short`) and the fields after it link to the type and its
fields, and hover shows which service the parameter belongs to. Editor
analysis is offline and does not require a member account.

Useful Command Palette entries include **S++: Language Service Status**,
**S++: Restart Language Server**, **S++: Check Project** and
**S++: Generate Java Artifacts**. Member packages also provide sign-in,
sign-out and authorization commands. Use Language Service Status and the S++
output channel before changing unrelated editor settings.

## Generated Java and application integration

Generation writes business implementations, models, API handlers, OpenAPI
files, runtime catalogs, SQL-related resources, a Maven POM and
`spp-generation.json`. Build that directory with `mvn verify` using matching
installed runtime artifacts. Preserve its generated `META-INF/spp` resources
when packaging a host application; they describe services, deployments and
physical bindings.

For an SPP enum that declares an `other` member, the generated Java value
class exposes `kind()`. Use `switch (value.kind())` in Java 25 to branch on its
nested Java enum constants. The constants use the declared member names,
including `OTHER` when that is the name of the fallback member. An unrecognized
wire code has the fallback member's kind and retains its original code in
`getValue()` for serialization and storage. The nested enum is named `Kind`
(`$Kind` if the class or a member already uses `Kind`).

An APP play can apply this same constructor when reading a provider string into a
consumer enum field. See [APP cross-domain role bindings](#app-cross-domain-role-bindings).

The generated Maven project is an integration library. It does not automatically
supply a configured HTTP server, credentials, database migrations, a reverse
proxy or a browser UI. A host must install the generated deployment and runtime,
supply its selected database/resource adapters, and expose the APP-declared
entry points. Dependencies on Spring APIs alone do not start a server.

The generated `<App>Application.main` is a ready process entry for the native target. When any service of the
application takes runtime resources (APP `repository`/`persist` rules), or the application declares a transaction
coordinator or a technical service that proceeds, `main` performs this same host wiring itself: it boots the local
runtime on the PHY datasource of the application's transaction resource (`createRuntime()`), constructs the
application on it (`local(...)`), installs it and serves the typed routes. No hand-written host class is needed for
such an application. An application that takes no runtime resources is served unwired.

For a concrete local Java host/test, follow the complete
[custom-services example](../samples/custom-services/README.md). Its
[`BasicPersistenceTest`](../samples/custom-services/src/test/java/example/technical/BasicPersistenceTest.java)
creates a data source and calls `GeneratedApp.boot(dataSource, mapper).install("basicLedger")`.
The generated application wires its services and JDBC resources. The test runs
its scenarios and checks the rows they write.

For Maven-based source generation, the same example's POM configures
`com.servpp:generator` and its `sppcompile` goal with `sppSourceDirectory`,
`yamlOutputDirectory`, `javaOutputDirectory` and `basePackage`, followed by
OpenAPI Java generation. Keep its numeric configuration, templates and runtime
resources together. The CLI automates this assembly for a standalone output.

Use the [technical services manual](builtin-technical-services.md#installation-and-extension-points)
when adding official runtime or generator extensions. Adding a runtime library
alone does not retroactively regenerate tracked models.

### Status codes and client retries

The generated web server answers a business rejection with a 4xx status and its
SPP rejection code; do not retry it unchanged. A request body the server cannot decode (bad JSON, an
unknown enum code) is answered `400`: do not retry it either. `503 SPP_INFRA_UNAVAILABLE` means
a store, peer domain or coordinator could not be reached while the request ran,
including a quantum command the service reports it never received, or a QService space coordinator
that is retiring. The failed step did not take effect, but work the same request
already committed on its own (an independent transfer, a step in a transaction of
its own) is not rolled back.
`503 SPP_OUTCOME_UNKNOWN` means the attempt may have taken effect or may still be
completing. Both carry `Retry-After` and `"retry": "same-request-key"`. `retry`
only says that a resend must carry the same request key; it does not make the
resend safe. The request key is the caller (the authenticated principal, or else
the browser identifier cookie) plus the `X-SPP-Request-Serial`. A resend meets the
earlier attempt only when the scenario's requests are protected (see
[scenario duplicate submission protection](builtin-technical-services.md#scenario-duplicate-submission-protection))
and the resend carries the same caller and the same `X-SPP-Request-Serial`;
otherwise it may run again, so check the business result before sending it
again. A client that sends no `X-SPP-Request-Serial`, or that has no login and
keeps no cookie, gets a new key on every attempt: each resend acts again. Never
issue a new key for a retry. A quantum service command that was sent but got no answer the
client can rely on (a timeout or a broken connection after the request left, a
reply that cannot be read, or the service reporting the result in doubt) also
answers `503 SPP_OUTCOME_UNKNOWN`: the transaction is not compensated
automatically, the `fail` block sees `TransactionOutcome` `UNKNOWN` and
`RecoveryStatus` `RECOVERY_REQUIRED`, and the participants are not restored. A retry can meet
the earlier attempt only when the caller sent `X-SPP-Request-Serial`; without
it each attempt carries a new key, so check the business result before acting
again. If a confirmed commit is followed by a reply or cleanup failure, the server
can answer `503 SPP_OUTCOME_UNKNOWN` even though the payment succeeded. Check
the receipt before taking further action. Without commit evidence, a JSON
processing failure inside the service (for example stored data that cannot be
read, or a reply that cannot be written) answers `500` with
`"error": "INTERNAL_ERROR"` and no `Retry-After`: it is a data or programming
error on the server, and the same request will not succeed by being retried. A call
to another domain that was executed there but whose result cannot be used locally
answers the same `500`. The attempt may already have taken effect (a reply is written after the transaction
committed); if the caller does send it again, it uses the same request key.
Unclassified service failures also answer `500 INTERNAL_ERROR`. With the S++ Enterprise DTM
coordinator, a retry of a request whose earlier attempt already completed answers
`400` with the code `SPP_REQUEST_ALREADY_COMPLETED`: the first
attempt took effect and nothing runs again, so look up its business receipt
instead of submitting a new request. See
[scenario duplicate submission protection](builtin-technical-services.md#scenario-duplicate-submission-protection).

When a protected payment commits and the response fails, resend only with the
same caller, serial and input. Spring records the settlement response with the
last write when it can, then saves the final reply. TypeScript retains commit
evidence through receipt handling and advisory lock release. For native local
order keys, an unrendered reply is retained on the in-process order receipt.
Use the same route and request bytes. Eviction or restart can leave only the
configured duplicate response. An order key alone does not guarantee durable
transport replay.

#### Upgrade note: APP schema names

The exported `ddl.sql` now quotes APP table and business column names in upper
case, as the native runtime does. Existing native databases need no renames.
Keep `spp_version` and the four performer-link columns unquoted. Spring keeps
its own `"SPP_REVISION"` column.

**Spring and TypeScript deployments with older APP indexes must rename them
before restarting.** Startup stops if it finds a legacy index and reports its
old and new names. Compare the existing definitions with the new `schema.sql`,
including anonymous indexes. For example, rename `"IDX_COUNTER_BYOPEN"` to
`"COUNTER_BYOPEN"`. No index migration is needed for tables without APP indexes.

If you originally loaded an older export on PostgreSQL, check for lower-case
table and business column names before starting the application. The export
contains `DROP TABLE` statements. Never rerun it on a populated database.
See the [schema upgrade steps](../../docs/reference/app-performance-keys.md#upgrading-postgresql-schemas)
for SQL examples and how to handle conflicting names.

#### Upgrade note: unclassified service failures now answer 500

The native envelope route (`POST /api/<service>`) used to return `400` with the
exception message for an unclassified failure. Native, Spring and TypeScript now
return `500` with exactly `{"error":"INTERNAL_ERROR"}` on both envelope and REST
resource routes. The server logs the exception. Clients should stop parsing
exception text or expecting a problem document for these failures. There is no
`Retry-After` header. Check the business result before resending a request.

Business rejections still carry their code. The default is `400` for an already
completed request, invalid amounts, calculation rejections, optimistic version
conflicts (`PERSISTENCE_VERSION_CONFLICT`) and missing records
(`PERSISTENCE_NOT_FOUND`). This last code now takes precedence over the
`_NOT_FOUND` name rule on Spring derived routes and TypeScript REST routes.
[Explicit REST status mappings and fallbacks](../../docs/app-interface-adapters.md)
still apply. Malformed requests remain `400`. The two `503` codes below keep
their existing meanings. The native envelope now uses the exception class
name for `503` details so driver messages stay out of the response.

A missing or empty stored member key (`MEMBER_KEY_REQUIRED`), a duplicate
owner-scoped key (`MEMBER_KEY_NOT_UNIQUE`) and removal of a member with a
nonzero quantum value (`QUANTUM_REMOVE_NONZERO`) default to `400`. A duplicate
link or order key in an array with system-wide member keys still returns
`MEMBER_WRITE_FAILED`. An unexpected database write failure returns a server
error. Missing transaction or read-revision state, a provider returning
duplicate identities and sharing a member without a global key are internal
failures and return `500 INTERNAL_ERROR`.

#### Upgrade note: infrastructure failures and unknown outcomes answer 503 on every target

The generated Spring and TypeScript servers and the REST routes of the native web
server now answer infrastructure failures and unknown outcomes the way the native
envelope route already did: `503` with `SPP_INFRA_UNAVAILABLE` or
`SPP_OUTCOME_UNKNOWN`, `Retry-After: 1` and `"retry": "same-request-key"`. The
`detail` is the class name of the root cause, never a driver message. On the
envelope route (`POST /api/<service>`) the body is `{error, detail, retry}`; on a
REST resource route it is `application/problem+json` with `code`, `detail` and
`retry`. A client or gateway that retries `503` automatically now sends these
requests again where it used to stop at `500`; read the retry rules above.

- Native REST routes: an infrastructure failure or an unknown outcome used to
  answer `500 INTERNAL_ERROR`; it now answers `503`. Unclassified failures answer
  `500`.
- Native, both routes: an `Error` raised while a request is handled (a class that
  failed to initialise, an assertion) used to leave the request without an
  answer; it now answers `500 INTERNAL_ERROR`, without its message, and is logged.
  The request may already have taken effect; check the business result before
  resending. An `Error` whose outcome the transaction layer recorded as unknown
  answers `503 SPP_OUTCOME_UNKNOWN`, like any other unknown outcome.
- Native REST routes: a reply that cannot be written used to drop the connection
  without an answer. It now answers `500 INTERNAL_ERROR` unless commit evidence
  calls for `503 SPP_OUTCOME_UNKNOWN`.
- Spring: a connection failure of the JDBC driver (SQLSTATE class `08`,
  `SQLTransientConnectionException`, `SQLRecoverableException`,
  `SQLNonTransientConnectionException`), `SQLTimeoutException`, and Spring's own
  connection and timeout failures when no driver exception is in the chain answer
  `503 SPP_INFRA_UNAVAILABLE` (they used to answer `500`). A commit or rollback the
  database did not confirm, including a connection lost during the commit, answers
  `503 SPP_OUTCOME_UNKNOWN`. This relies on the generated
  `spring.dao.exceptiontranslation.enabled=false`; if an application turns it back
  on, a failed commit is reported as `SPP_INFRA_UNAVAILABLE`. Business rejections
  (including a version conflict), optimistic locking failures, arithmetic
  rejections and request bodies that cannot be read keep their status.
- TypeScript: Node network errors (`ECONNREFUSED`, `ECONNRESET`, `ETIMEDOUT` and
  the like, also inside an `AggregateError`) and PostgreSQL connection and
  shutdown states answer `503 SPP_INFRA_UNAVAILABLE` (they used to answer Nest's
  default `500`). A failed `COMMIT` answers `503 SPP_OUTCOME_UNKNOWN`. A pg-pool timeout
  while acquiring a connection answers `503 SPP_INFRA_UNAVAILABLE` even without
  a driver code. An unclassified disconnect without a code still answers `500`.
- TypeScript, transactions with a `fail` block: when the outcome is unknown, the
  failure answers `503 SPP_OUTCOME_UNKNOWN` even if it is a business rejection,
  with the rejection code as `detail`. With a quantum service, a settlement that
  succeeded before a later step of the same transaction failed is reversed
  automatically by a reverse transfer, with or without a `fail` block. Once the
  reversal is confirmed, that transaction answers as it would have without the
  transfer: a `fail` block sees `RecoveryStatus` `REVERSED` and the failure is
  handled, and a transaction without one answers the failure's own status. A
  transaction step of the same scenario that already committed keeps its
  transfer. When the reversal cannot be confirmed at once, the request answers
  `503 SPP_OUTCOME_UNKNOWN`; the reversal is then completed as soon as the
  quantum service answers again, also after a restart, and a balance read in
  between can still show the transfer. A resend with the same caller and
  `X-SPP-Request-Serial` answers `503` again while the reversal is in progress,
  and is a new execution once the earlier attempt is reversed. A reversal refused
  by a bound (the credited position was spent meanwhile), or a transfer that
  expired without a receipt, is not decided automatically: it is logged as an
  error and keeps answering `503` until it is reconciled by hand.

#### Upgrade note: missing participants and request Dates

A path through a single-valued participant that is not set used to fail with a Java NullPointerException (native: a
scenario rejection with the exception text; Spring and TypeScript: a 500); it now rejects with `PARTICIPANT_MISSING`
(400 unless the APP maps it). A Date in a request that is not the text `YYYY-MM-DD` of a real day now answers
`SPP_DATE_INVALID` (it was `MALFORMED_REQUEST` on native and Spring, `INVALID_REQUEST` on TypeScript). Native and Spring
no longer accept a number, an array, a timed or an offset Date as a request Date; TypeScript narrows the year to four
digits. Known limitation: a computed Date beyond year 9999 prints as `+10000-01-01`, which a request cannot send back.

#### Upgrading clients that handle malformed requests

Malformed JSON and unknown codes for closed enums now return HTTP 400 with
`MALFORMED_REQUEST` in the envelope's `error` field or the REST problem's `code` field.
TypeScript clients that checked for `INVALID_REQUEST` during decoding should check for
`MALFORMED_REQUEST` instead. Neither the APP fallback nor an explicit
`@rejectionStatus(INVALID_REQUEST)` changes this response. Business rejections still
use the domain's status table. Date errors retain their specific codes and enums
with `: other` still accept unknown values.

#### Upgrade note: arithmetic, rejection codes and storage failures

These replies changed status or code. Only the listed cases are affected.

- [Request decimals](#decimal-declarations-and-rounding) that overflow now
  return `400 QUANTUM_AMOUNT_ARITHMETIC` before a write. Previously a database
  write could fail with `500 INTERNAL_ERROR`. Replies now show the rounded
  value when a request supplies extra fractional digits.
- Arithmetic on all targets: a zero divisor in `/`, `%` or a rounded division,
  a nonpositive logarithm, `.clamp` with lo above hi and zero raised to a
  negative power reject with `QUANTUM_AMOUNT_ARITHMETIC` (`400` unless the APP
  maps it) in checks, calculations and quantum updates alike.
  - Native: a division or remainder by zero used to answer
    `500 INTERNAL_ERROR`, also through a PHY numeric adapter. It now answers
    `400 QUANTUM_AMOUNT_ARITHMETIC`.
  - A result beyond its declared decimal precision, or outside the `int` or
    `long` range, is an amount rejection on all three targets:
    `400 QUANTUM_AMOUNT_ARITHMETIC`. Native used to answer `500
    INTERNAL_ERROR`. TypeScript and Spring already answered `400`.
  - Spring: any other `ArithmeticException` used to answer `400
    QUANTUM_AMOUNT_ARITHMETIC`. It now answers `500 INTERNAL_ERROR`, as on
    native. Examples are a value a physical `double` cannot represent exactly
    and a missing generated prefab argument.
  - Native and Spring: a value with more fractional digits than its physical
    numeric specification used to answer `500 INTERNAL_ERROR`. It now answers
    `400 QUANTUM_AMOUNT_ARITHMETIC`, as TypeScript does and as too many integer
    digits already did.
  - Spring: a scenario read key (also with a PHY `short`, `int` or `long`)
    outside its range used to answer `500 INTERNAL_ERROR`. It now answers
    `400 QUANTUM_AMOUNT_ARITHMETIC`, as native and TypeScript do.
  - A quantum balance that a transfer takes beyond its declared precision or
    `int`/`long` range answers `400 QUANTUM_AMOUNT_ARITHMETIC` on all three
    targets. TypeScript and Spring check the new balance before the write.
  - Storage limits stay technical (`500`) on every target: the quantum journal
    capacity (`QUANTUM_DECIMAL_STORAGE_CAPACITY_EXCEEDED`) and limits of the
    database itself.
- Dynamic rejection codes, native and Spring: `require(condition, row.reason)`
  whose code is null at run time used to answer `500`. It now rejects with
  `REJECTION_CODE_REQUIRED` (`400` unless the APP maps it), as TypeScript
  already did.
- TypeScript, concurrent deletes: a versioned update or delete whose row another
  request deleted in the meantime used to answer
  `PERSISTENCE_VERSION_CONFLICT`. It now answers `PERSISTENCE_NOT_FOUND`. Both
  default to `400`. Clients that reload and retry on a conflict should treat this
  code as a record that no longer exists.
- TypeScript, storage constraints: a CHECK, NOT NULL or value-too-long failure
  of a database write used to answer `400 INVALID_REQUEST`. It now answers
  `500 INTERNAL_ERROR`, as native and Spring do. A duplicate key keeps its code
  and a result or quantum balance beyond its declared precision keeps
  `QUANTUM_AMOUNT_ARITHMETIC` (rejected before the write). A value the database column itself cannot hold
  (PostgreSQL `22003`, numeric value out of range) used to answer `400
  QUANTUM_AMOUNT_ARITHMETIC` and now answers `500 INTERNAL_ERROR`, as native and
  Spring do. If callers must
  receive a business rejection for such a value, state the rule in S++ with
  `require`.
- TypeScript projects with several domains: generation used to stop when two
  domains gave the same rejection code a different HTTP status or fallback. It
  now generates. The REST routes and OpenAPI document of each domain use that
  domain's own mapping.

#### Upgrade note: JSON failures inside a service

On the envelope route (`POST /api/<service>`) of the native web server, a JSON
processing failure inside the service used to answer `503
SPP_INFRA_UNAVAILABLE`; it now answers `500 INTERNAL_ERROR`. A client that
retries automatically on `503` no longer retries it. A quantum service command
that was sent and whose result is not known still answers `503
SPP_OUTCOME_UNKNOWN`.

#### Upgrading settlement keys

Drain in-flight requests, retries and reversals before upgrading all peers together. Rolling upgrades are unsupported. Even a single incoming call, a callback to its origin or a single branch entering another serial can change a settlement key. Retrying across versions can book a successful transfer again. The local JDBC journal reserves room for reversals and rejects forward ids of 120 to 128 characters with `SETTLEMENT_KEY_TOO_LONG`. See the [settlement key upgrade note](../../docs/settlement-keys-upgrade.md) for affected paths and retry examples.

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| `ENOENT ... server/spp-cli.jar` | Check the installed package and the extension host. Reinstall the complete verified VSIX, or select an existing trusted JAR in the correct machine settings. Clear obsolete overrides. |
| No outline or definition navigation | Check workspace trust, Java, S++ language mode and nonempty source roots; inspect Language Service Status, then restart the server. |
| Built-in `find`/`update` shown as undefined | Ensure the current language server indexes the participant and its APP declarations; check the first source diagnostic and installed version before inventing a handwritten replacement. |
| Output directory already exists | Select a new destination. The CLI deliberately does not overwrite it. |
| `AUTH_NOT_CONFIGURED` | The selected member build lacks production authorization configuration; use an official configured release, or the independent basic CLI for basic features. |
| Maven cannot resolve `com.servpp` artifacts | Install the matching source reactor, and use the same Maven repository for the generated build. |
| `PARTICIPANT_MISSING` | A path went through a single-valued participant that is not set (`a.b.c` with `b` empty), or through a local saved from `.first`/`.last` that matched nothing. Set the participant, or test `!= null` first. The last field of a path unset is no value, not a rejection. A quantum update does not go through this check: an empty link there fails as it always did. |
| `SPP_DATE_INVALID` | A Date in the request is not the text `YYYY-MM-DD` of a real day (also from `Date(text)`). Send exactly four-digit year, two-digit month and day. |
| `PARTICIPANT_NOT_IDENTIFIED` | Inspect APP identity/query mapping and whether the participant was actually loaded or inserted. Do not reuse an unrelated participant's identity. |
| `PERSISTENCE_QUERY_IDENTITY_AMBIGUOUS` | Check that the declared lookup resolves one intended identity; list queries and multiple rows need appropriate bindings. |
| `PERSISTENCE_VERSION_CONFLICT` | Reload current facts and re-evaluate the operation before retrying. |
| Transaction outcome pending | Preserve the request identity and inspect its business receipt/recovery evidence. A timeout is not proof of rollback. |
| Data survives restart | Inspect the effective datasource URL and process: file databases persist; an in-memory H2 database lasts while its owning JVM remains alive. |

## Verification and release scope

The tutorial exercises the basic compile/generate/build/run path and checks the
business result. A normal method return or the generic runner's PASS line alone
is not evidence that a business check accepted the operation. The custom
service sample tests generated persistence and optimistic conflicts on H2.
Neither establishes support for every database, operating system or production
distributed deployment. Exact validation for this documentation revision is
recorded in [the validation note](tutorial-validation.md).

New public documentation, example explanations and release notes are written in
English first. Existing historical design notes may remain in their original
language; they are not substitutes for the current user-facing guides.


## Decimal declarations and rounding

Use `decimal(precision, scale, mode)` for Entity, Role and Contract fields,
quantum attributes and calculation locals. The supported modes are `DOWN`,
`UP`, `HALF_UP`, `HALF_DOWN`, `HALF_EVEN`, `CEILING` and `FLOOR`.
`DOWN` truncates toward zero, `UP` rounds away from zero, `CEILING` rounds
toward positive infinity and `FLOOR` rounds toward negative infinity.

**Upgrade note.** Native, Spring and TypeScript HTTP endpoints round and check
decimal request fields before running the scenario. This includes list elements
and values mapped by `@payload` from the path, query or body. A bare `decimal`
field defaults to `decimal(17,2)` even without PHY. An omitted nullable decimal
stays null.

As with assignment, the default mode is `DOWN` at the effective scale.
For example, `decimal(5,2)` turns `1.239` into `1.23`. If PHY replaces that
type with `decimal(10,4)`, the same field accepts `12345.67899` and stores
`12345.6789`. An explicit rounding mode keeps the declared scale, so
`decimal(5,2,HALF_UP)` rounds `1.235` to `1.24`. After rounding once, the
endpoint checks the effective precision. Overflow returns HTTP 400 with
`QUANTUM_AMOUNT_ARITHMETIC` before any write.

| Request field | PHY override | Input | Decoded value or HTTP error |
| --- | --- | --- | --- |
| `decimal` | None | `1.239`, `1.2`, `1000000000000000` | `1.23`, `1.20`, HTTP 400 `QUANTUM_AMOUNT_ARITHMETIC` (more than 15 integer digits) |
| `decimal(5,2)` | `decimal(10,4)` | `12345.67899` | `12345.6789` |
| `decimal(5,2,HALF_UP)` | None | `1.235` | `1.24` |

When PHY changes the numeric representation, native rounds request decimals
to the declared scale before conversion, so `decimal(5,2)` with PHY `long`
rejects `1.23` with HTTP 400 `QUANTUM_AMOUNT_ARITHMETIC` and accepts `5`
with HTTP 200, while `decimal(5,0)` with PHY `BigInteger` converts `1.9` to `1`.

Write division as `a / b`. Repeating decimal quotients use 34 significant
digits in intermediate calculations. Ordinary and compound assignments
apply the declared mode once at the target's scale. PHY can select the
representation, which must be able to store the rounded result exactly.

For a target with no declared mode, the compiler warns on division and when
a sum or product may exceed the declared scale. When rounding is needed,
assignment uses `DOWN` at the target's effective scale. An existing PHY
replacement of the precision or scale can still preserve an exact value
for a declaration without a mode. A decimal with no effective scale keeps
the calculated quotient. Explicit rounding is a member of the value, such as `value.roundDown(places)` and
`value.roundHalfUp(places)`; the members `roundDown`, `roundUp`, `roundHalfUp` and `roundHalfEven` take exactly one argument, and `places` may be a variable (for example `amount.roundHalfUp(Currency.scale)`).

## SPP operators

The ordering operators `<`, `<=`, `>`, and `>=` accept two numbers,
two scalar Strings, or two members of the same enum. Implied spaces are
added to the right of the shorter String, so both `"AB" <= "AB "` and
`"AB" >= "AB "` are true. `==` and `!=` keep their existing equality
semantics, including the original String length and spaces.

An explicit `BLANK` represents spaces in ordering. When the other operand
is null, its APP blank read policy determines whether it represents
`BLANK`. A null String in ordinary ordering or a null excluded by the
blank read policy raises a runtime error.

Enum ordering follows the member declaration. If `LOW` precedes `HIGH`,
then `Priority.LOW < Priority.HIGH` is true for any wire codes declared for
those members. The compiler emits informational diagnostic
`SPP_ENUM_ORDER_COMPARE` at the operator. Mixed operands and different enum
types fail compilation.

### Text operators in practice

The [tutorial](../../docs/tutorial/spp-tutorial.md#work-with-text) introduces
the text operators; [string operators v1](../../docs/requirements/string-operators-v1.md)
has the exact rules. These habits avoid the usual mistakes:

- Guard `#s` with `s.isDigital` for decimals or `s.isAsciiDigits` for unsigned
  integers. The latter requires one or more ASCII digits and preserves leading
  zeros in the source string. Place the check in a domain or
  earlier `require`, an enclosing `if`, the left side of `&&` or the condition
  of `?:`. Otherwise the compiler warns `SPP_TEXT_NUMBER_UNGUARDED`, and text
  that is not a number rejects the scenario with `SPP_TEXT_NOT_NUMBER`.
- Write a space between a one-character substring and `==` or `>=`:
  `s<i> == t`. The lexer reads `>=` and `==` greedily, so `s<i>==t` is a
  syntax error.
- Test the length before you take a part: `s.length >= 3 && s<:3> == PREFIX`.
  An index outside the text rejects with `SPP_TEXT_RANGE`; indexes are never
  clipped or counted from the end.
- Compare codes that differ only in letter case with `~=`, for example
  `Order.currency ~= "usd"`. Only ASCII `A-Z` are folded.
- Keep text in calculations, checks and scenario conditions. Text operators
  are compile errors in quantum transfer amounts, quantum services and APP
  expressions. Compute the amount in a calculation and pass the number to
  the quantum update.
- Format amounts for people in APP. Joining a `decimal` with `+` warns
  `SPP_TEXT_DECIMAL_CONCAT`, because the number keeps its scale and may use
  exponent notation.

`spp-basic explain SPP_TEXT_NUMBER_UNGUARDED` prints the explanation of a
diagnostic code; the same works for the other `SPP_TEXT_*` codes.

`spp-basic explain SPP_NUMERIC_UNASSIGNED` explains the warning for a numeric
variable or field that is read before it is assigned. It never changes the
generated code.

## Names and keywords

Keywords are contextual. Any word that starts a declaration or a statement (`transaction`, `check`, `query`, `update`,
`insert`, `delete`, `from`, `take`, `default`, `case`, `switch`, `domain`, `bounds`, `identify`, `business`, `quantum`,
`serial`, `parallel`, `other` and the type names) is also a legal name for a field, a local variable, a member
(`order.update`), an enum value or an argument:

```
Contract Ticket { String check; String default; Mode mode; }
Enum Mode { transaction, update, other }
atomic calculate relabel(Ticket) { String delete = ticket.check; ticket.default = delete; }
```

Only the literals `null`, `true` and `false` stay reserved. A type, an entity or a service cannot be named after a
keyword, because the keyword keeps its meaning where a type or a declaration is expected. A field named `class` (or
`Class`) is rejected, because its Java accessor `getClass()` would override `Object.getClass()`.

The generated code escapes the name for the target language and quotes it for SQL: the Java and TypeScript emitters
keep a keyword-named field reachable (`getConst()`), generated locals carry a `$local_` prefix, and a column named
`limit`, `order`, `group`, `user` or `value` is created and queried as a quoted upper-case identifier on H2 and
PostgreSQL. The same quoting applies to other APP business columns.

A field named `id`, `version`, `rowKey`, `rowId`, `requestId`, `recordId` or ending in `Id`/`ID` without
`business("...")` produces the warning `SPP_TECHNICAL_FIELD_NAME`; it never fails the build. Add the business meaning
to silence it. A blank `business("")` is still an error.

## Where each rule belongs

The compiler enforces where business statements may appear. Keeping to these
places also keeps the sources short enough to review.

- A quantum transfer `a -> b : amount;` belongs in a `quantum update`. In an
  `atomic calculate` the compiler reports `QUANTUM_TRANSFER_IN_CALCULATE`;
  in a scenario a transfer is not valid syntax. Compute the amount in a
  calculation, call the quantum update from the scenario transaction and put
  the debit bounds on that call.
- Statistics, history and summaries are atomic `query` services. The SPP
  declares the result contract; the APP binds the query to SQL, for example
  through the MyBatis provider. See
  [bind a query to a query provider](../../docs/app-query-and-persist.md#bind-a-query-to-a-query-provider).
  Do not loop over rows in a calculation to build an aggregate.
- Performance is tuned in APP, PHY and the generator, never by rewriting the
  business source. The same SPP runs in every deployment; a faster store,
  pushdown or partitioning is chosen in APP/PHY.

## Legacy system interop

### Blank String fields

Use `BLANK` when business logic asks whether a String field is empty. String
equality compares the original value, including leading and trailing spaces. A scenario can also supply the canonical blank as a read key.

```spp
if (voucher.reference != BLANK) { voucher.previous = voucher.reference; }
voucher.reference = BLANK;
// In a scenario with Voucher as a participant and reference as its key
findVoucher by Voucher.reference = BLANK;
```

Without a declaration, `field == BLANK` accepts null and the empty string, and
`field = BLANK` writes the empty string. Declare the deployment default once in
APP or PHY. For example, a fixed-width deployment can accept three incoming
forms and always write one form.

```app
blank { read: null, "", spaces; write: spaces; }
blank RECEIPTS { read: null; write: null; }
blank RECEIPTS.reference { read: null, ""; write: ""; }
```

A field declaration overrides a table declaration, which overrides the
deployment default. Use the APP table name and SPP field name. A participant
field such as `blank Voucher.reference` can also be configured directly,
including for wire messages and provider roles. An APP `play` field with no
consumer override uses the mapped provider field’s representation. An explicit
`find … by` constant supplies the canonical form for the key. A SQL primary key
cannot match a canonical null. The `spaces` read form matches
one or more ASCII spaces (U+0020). Tabs, mixed text and other whitespace keep
their original meaning. Assigning `BLANK` with `write: spaces` requires a
declared width such as `String(30)` and writes exactly that many spaces.

Mark a key part blankable when a blank value is a legitimate key. The `key` marker is allowed
only on a primary key or index field of a mapped table and needs a non-null `write:` form.

```app
blank Rate.quoteType { read: null, "", spaces; write: ""; key; }
```

A blank value of that part is then a valid key for find and for insert, update and delete, whether it
is written as `""`, assigned `BLANK`, copied from an input or stored in the database. Reads and
writes use the canonical `write:` form. A part without `key` keeps a blank as a missing key, and
`find ... by Rate.quoteType = BLANK` still works for it. See
[Blankable key parts](../../docs/blankable-key-parts.md).

### APP collation

Place the collation declaration alongside the APP blank policy at module
level. For example, use IBM-037 ordering for legacy codes in the scenarios
and services deployed by the application.

```app
collation ebcdic;
```

The default, `collation binary;`, compares Unicode code points. With
`ebcdic`, each character is ordered by its unsigned IBM-037 byte value.
Characters outside IBM-037 follow all mapped characters, in Unicode
code-point order. Both sequences use the same right-padding rule. For
example, `"1" < "A"` is true with `binary` and false with `ebcdic`.
Deployments sharing generated domains must agree on any explicitly
declared collation.

### Fixed-width forms

An APP binding lets a legacy endpoint exchange a fixed-width record with a
generated participant. The scenario continues to take the same business role
when the endpoint retires. The custom-services sample declares this binding in
[reserves.app](../samples/custom-services/src/main/spp/reserves.app).

```app
formHeader SlipHeader {
    length width 2;
    code width 8;
}
form ReserveSlip as "RSV00001" length 63 {
    header SlipHeader;
    referenceCode at 11 width 12;
    amount width 17 decimal(15,2);
    postingDate width 8 date;
    entries occurs 2 { label width 5; units width 3 decimal(2,0); }
}
```

Call `ReserveSlipForm.write(slip)` to send bytes or `ReserveSlipForm.read(bytes)`
to construct the role. Bindings live in the domain’s generated `forms` package.
Use `form BindingName for Participant as ...` to name a second representation.
The header is optional. Within a shared header, `length` occupies two unsigned
big-endian bytes and `code` contains the declared form code. Readers verify
both when present. Ordinary header fields bind to participant properties.

Widths and one-based positions count bytes. Each omitted position follows
the highest occupied byte in its group. Gaps contain ASCII spaces. The last
occupied byte must equal the declared length. Text uses strict UTF-8 with
right-side ASCII space padding. Reads remove trailing padding. A field made
entirely of padding decodes to the empty string by default. A BLANK policy
accepting `spaces` decodes it to the canonical write value. Null and empty
text encode as padding. Fixed-width text cannot distinguish trailing data
spaces from padding.

Decimals use right-aligned signed text with a decimal point when scale is
positive. Width must accommodate the sign and all digits. Conversion rejects
overflow and values requiring rounding. A date maps an ISO calendar date
string (`2024-02-29`) to eight digits (`20240229`). A group’s positions are
relative to its start. Use `labels occurs 3 width 8;` for a scalar array or a
braced group for an array of participants. Both directions use the exact
declared count.

## Technical values: serial numbers, context identifiers and interceptors

A transaction serial number, a log number or a generated reference is a technical
value, not business. SPP never allocates or computes it. APP declares what the value
is and which field receives it; PHY binds the technical service that produces it.
Voucher or document numbers that carry business meaning stay in SPP.

### Serial rules

```app
technical services { movementSerialEngine; }

serial movementSerial using movementSerialEngine {
    scope operatorBranch, businessDate;   // one counter per scope value
    range 1..9999 wrap;                   // without wrap, the end is a SERIAL_EXHAUSTED rejection
    format "{operatorBranch}{businessDate:yyyyMMdd}-{seq:4}";   // optional
    gapless;                              // optional
}

tables contracts {
    table MOVEMENTS(CashMovement) {
        primarykey(CashMovement.movementCode);
        auto CashMovement.serialNumber serial movementSerial;
        auto CashMovement.logNumber context transactionLogNumber;
    }
}
```

* `scope` lists fields of the entity. A counter exists per combination of values; a
  date or date-time value counts as its calendar date, so a business-date scope resets daily.
  An empty scope is one global counter. A scope value that is blank is rejected
  (`SERIAL_SCOPE_VALUE_REQUIRED`).
* `range a..b` (default `1..Long.MAX_VALUE`) and `wrap` are applied by S++ to the number
  the engine returns. `format` placeholders: `{seq}`, `{seq:N}` (zero padded), `{scopeField}` and
  `{dateScopeField:yyyyMMdd}`. A rule with a format fills a `String` field; without one it
  fills an `int` or `long`.
* `auto Entity.field serial rule;` assigns the field on insert when it is still empty. SPP
  never mentions it and may read it afterwards. An SPP assignment to the field is a compile error.
* `gapless` allocates inside the business transaction, so a rollback leaves no gap. The rule's
  engine must implement `GaplessSerialEngine`, otherwise compilation fails. Without `gapless`
  an allocation is allowed to leave gaps.

### Context identifiers

`auto Entity.field context name;` fills the field from the trusted invocation context, never
from a business request. The names are `transactionLogNumber`, `auditLogNumber`,
`nonAccountingLogNumber` and `triggerSequence`. The ingress establishes them:

```java
RemoteServiceIngress.execute(service, request, callerId, requestSerial,
        Map.of("transactionLogNumber", "TL-0001", "triggerSequence", "42"));
```

They are available to every call under that ingress. A missing name is rejected with
`CONTEXT_IDENTIFIER_UNAVAILABLE`; the browser ingress supplies none. In tests, set them with
`InvocationContext.withIdentifiers(Map.of(...), () -> ...)`.

### The serial engine is a technical service

Which library or table produces the raw numbers is a PHY choice. The serial rule names its
engine, an ordinary technical service. Every implementation is bound the same way; there are no
engine-specific keywords:

```phy
phy {
    technical service movementSerialEngine {
        implementation: "com.servpp.technical.serial.CosIdSerialEngine";
        config mode = "segment"; config step = "100";
        config datasourceUrl = "jdbc:postgresql://db/app"; config driverClassName = "org.postgresql.Driver";
    }
}
```

| Implementation | Module | Gapless | Configuration (validated by the class) |
| --- | --- | --- | --- |
| `com.servpp.technical.serial.CosIdSerialEngine` | `appframe-serial-cosid` (optional; brings CosId 5.1.0, Apache-2.0) | no | `mode` `segment` or `snowflake`; segment: `step`, `namespace`, `initTable`, `datasourceUrl`, `driverClassName`, `username`, `password`, `maxCounters`; snowflake: `machine`, `namespace` |
| `com.servpp.service.serial.DbSequenceEngine` | `appframe` | no | `sequence`, `datasourceUrl`, `driverClassName`, `username`, `password`; one counter for all scopes |
| `com.servpp.service.serial.GaplessCounterEngine` | `appframe` | yes | optional `table`, `keyColumn`, `valueColumn` (default `SPP_SERIAL_COUNTER`, `COUNTER_KEY`, `COUNTER_VALUE`) |
| `com.servpp.service.serial.InMemorySerialEngine` | `appframe` | no | `store`; deterministic, for tests |

`GaplessCounterEngine` runs a locked `UPDATE ... SET v = v + 1` on the repository's business
transaction connection. It needs the counter table to exist:
`create table SPP_SERIAL_COUNTER (COUNTER_KEY varchar(200) primary key, COUNTER_VALUE bigint not null)`.
It can point at a legacy counter table; the stored value is the last number issued, and rows are keyed
by the counter key `rule/scope1/scope2` (`SerialValueService.counterKey`).
`CosIdSerialEngine` keeps one CosId segment generator per counter; a restart skips the unused rest of a
segment. CosId 5 stores its ranges in the tables `cosid_range`, `cosid_slot` and `cosid_namespace`
(created when `initTable` is true) under the key `namespace/counter`; it does not read the 4.x `cosid`
table, so an application moving from CosId 4 migrates its last values with the CosId `cosid-migration`
tool. Snowflake mode uses a static CosId machine slot (`machine`, 0 to 1023) without a restart state file.
Add the module to the application's dependencies only when you use it.

For deterministic tests and difftests bind `InMemorySerialEngine` and seed it from the same fixture as
the legacy counter: `InMemorySerialEngine.seed("store", SerialValueService.counterKey("movementSerial", "B01"), 41)`
makes the next number 42; `InMemorySerialEngine.reset()` clears every store.

### Plug in your own engine, or replace the whole serial

*Engine swap, keeping the S++ serial semantics.* Implement `SerialEngine` and bind it as above. The
engine returns the raw next number of one counter (starting at 1); S++ still applies range, wrap and format.

```java
public class MyEngine implements com.servpp.service.serial.SerialEngine {
    public void configure(java.util.Map<String, String> configuration) { /* validate your keys */ }
    public long next(com.servpp.service.serial.SerialRequest request) { /* request.counter(), request.scope() ... */ }
}
```

`SerialRequest` carries the rule name, the counter key, the scope values, the business date if the scope has
one, the range, whether the rule is `gapless`, and the business transaction connection.

*Full replacement.* Attach any technical service that implements `FieldValueInterceptor` to an entity insert:

```app
technical services { bankSerial; }
intercept CashMovement {
    insert: bankSerial -> serialNumber;
}
```

`produce(FieldValueContext)` receives the entity and field names, the target field's Java type, the record's
field values (`context.value("operatorBranch")`), the service's PHY configuration, the trusted invocation
context and the business transaction's connection (`context.connection()`). The returned value is converted to
the field type and stored when the field is still empty. The compiler rejects an unknown technical service, a field
SPP also assigns, a field of an unsupported type (use `String`, `int`, `long` or `decimal`),
an implementation that does not implement `FieldValueInterceptor`, and a field with two producers.

`auto ... serial` and `auto ... context` are sugar over this mechanism: they attach the built-in services
`SerialValueService` and `ContextValueService` as insert interceptors, so built-in and custom services share one runtime
path. The built-in serial is a technical service you can replace. `update` interception is reserved and
rejected for now.

Limits: values are produced when an insert service runs, inside the business transaction of the repository
resource; a gapless allocation outside one fails with `SERIAL_GAPLESS_REQUIRES_TRANSACTION`. The compiler checks
the engine's contract only when its class is on the generator's classpath; otherwise the same check runs at startup of the
first allocation.

## Scenario read bindings and transaction rejection

Use `readonly Scenario preview(Entry, Facts)` for a front-end inquiry.
It generates a normal scenario API entry and may call queries, checks and
calculations. The compiler rejects insert, update, delete and quantum calls
and explicit transaction blocks, including inside guarded branches.

Use `findBook by Selection, Publication;` in a scenario when `Selection`
and `Publication` each take the target role `Book`. Each listed participant
supplies the APP primary-key fields covered by its take mapping. For example,
`take Selection as Book { String code = requestedCode; }` binds `Book.code`
from `Selection.requestedCode`.

Bind a literal or named constant through a performer field with
`Publication.edition = CURRENT_EDITION`, or bind the target key directly
with `Book.edition = 3`. Every key field needs exactly one source. The compiler
rejects missing or duplicate sources, constants outside the mapped key,
participants without a take relation, and incompatible types or declared
widths. APP key order has no effect on which value supplies a field.

A declared keyed query, including a list query, binds its scalar condition
participant in the same way. The generated scenario sets the key fields
immediately before the read. The target keeps the bound keys, and list
queries fill the destination collection.

Use `unique findBook by Selection else CatalogError.DUPLICATE;` when a lookup
may match several books and the scenario expects at most one. The target must
be a scalar participant. Supply one or more take-mapped participants or field
constants, for example `unique findBook by Book.title = REQUESTED_TITLE;`.
Zero matches leave the participant absent. Use `require(Book, CODE)` in a
check if the scenario needs a book. One match identifies the participant.
A second match rejects the scenario with the wire value of the enum member in
`else`, or with `PERSISTENCE_NOT_UNIQUE` when the clause is omitted.

A non-primary-key lookup uses mapped APP columns and bounds the JDBC result
to two rows. Only the first row is hydrated. When the predicates cover the
primary key, the compiler warns that `unique` is redundant and uses the
single-row identity lookup.

A failing plain check or `identify` ends its enclosing bare block. Only an
explicit `serial { }`/`parallel { }` block, a `transaction { }` block or a
failure handler is a bare block; the bodies of `if`/`else` and of a guarded
check are transparent. When the enclosing bare block is the `transaction { }`
itself, the failure rolls the whole transaction back, exactly as
`,breakTransaction` does. A check inside an `if` body that sits directly in the
transaction therefore also rolls it back. To leave only part of the logic, wrap
it in an extra `serial { }`: a failing check there exits only that block and
the transaction continues and commits. Outside a transaction a failing check
only ends its block.

Use `,breakTransaction` to roll back the whole transaction from any depth,
including from inside a nested bare block.

### Automatic parallel updates

With APP `transactions { ordinaryUpdates: PARALLEL; }` the updates in a
transaction run in parallel by default in S++ Community: the official scheduler
is built in, orders quantum updates first, runs updates on disjoint
participants concurrently and waits for every started update before commit or
rollback. Updates on the same participant keep their order. A third party may
replace the scheduler through the `UpdateSchedulingProvider` SPI (see
[built-in technical services](builtin-technical-services.md#automatic-update-scheduling)).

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

## Quantum stores

S++ Community settles quanta in the same process with the `jdbcQuantum` store
(journal settlement over the application's database). A PHY `quantumStore` with
`adapter quantumService` (remote QService, `UNIFIED_SERVICE`) or another
adapter that only a closed module implements compiles in S++ Community but runs
only with the S++ Enterprise module spp-distributed, which documents its
transport security (mutual TLS, bearer token).

The runtime selects the quantum store in this order:

1. The store named by a PHY backend `quantumStore`.
2. Otherwise, the only declared store.
3. Otherwise, when every declared store uses the same adapter family that S++
   Community does not implement (for example one settlement store per
   domain), the extension factory for that adapter installs it. Without the
   module, the application still starts so that readiness can be inspected,
   but every quantum operation fails with an error such as
   `quantum store <name> adapter <adapter> requires spp-distributed on the classpath
   (open Basic supports the single-process LOCAL deployment only).`

A selected store of a kind that only a closed module implements is never
settled silently in the same-process journal. When several stores are
declared, a `localJdbc` backend that handles quantum semantics must name its
`quantumStore`; catalog validation reports it otherwise. When stores of
different kinds are mixed and no backend names one, the catalog selects no
store, so name it on the backend.

## APP cross-domain role bindings

Declare `play ConsumerRole by provider.ProviderType { consumerField = providerField; }`
in the APP for the consumer domain. The SPP role owns the business interface.
For a role with its own APP table, a binding of ordinary fields uses a local
SPP `Reference` to declare the provider facts. The consumer keeps its own
table and quantum storage. Petstore uses this form for Buyer and Merchant.

A field-less role inherits the provider type's facts. The generated consumer model names a collection's element
type (`Member[] items`) in the consumer domain, so a collection whose element type the consumer domain does not declare
stays with the provider domain: it is not inherited, mapping it in the `play` is the error
`PLAY_COLLECTION_FIELD_UNSUPPORTED`, and the consumer reads it through a service of the provider domain. A play inside
one domain is unchanged.

A scalar consumer enum with declared wire codes can bind to a provider
`String(n)`. For example, given `Enum ProviderOutcome { NOT_FOUND:"E1214","OLD", SUCCESS:"", UNRECOGNIZED:other }`,
map the fields directly in the consumer APP:

```spp
play ProviderResult by providerdomain.Admission {
    accountNumber = account;
    code = returnCode;
}
```

Reading `returnCode` constructs `ProviderOutcome(returnCode)`. Both `E1214` and
`OLD` resolve to `NOT_FOUND`. An unknown code such as `E9999` selects
`UNRECOGNIZED` and retains `E9999` for rejection, write-back and lookup.
Without an explicit `other` fallback, an unknown non-null code raises a runtime
error. Here a null provider code selects `UNRECOGNIZED`. A declared `null`
fallback takes precedence for null input. Writes and lookup
keys use the member's `getValue()`, so an alias writes the canonical code.

When another provider uses different codes, add a table to the affected field
in its APP binding. The SPP role and its business check stay the same.

```app
play ProviderResult by othercore.AdmissionResult {
    accountNumber = account;
    code = status { NOT_FOUND: "404"; SUCCESS: "OK", "200"; };
}
```

Both `OK` and `200` select `SUCCESS`. A write or provider lookup key uses
`OK`. A rejected `404` selects `NOT_FOUND`, whose business rejection code
is still `E1214`. An unmatched provider code selects the explicit `other`
member and keeps its original value, even if it matches a replaced SPP code.
Without `other`, an unmatched code raises a runtime error.

Each listed member replaces its entire alias list for this binding. An
omitted member keeps its declared SPP aliases, so a provider that changes
only success needs just `SUCCESS: "OK", "200";`. Each effective code must
belong to exactly one member, including inherited aliases.

You can also declare `Enum Outcome { NOT_FOUND, SUCCESS, UNRECOGNIZED:other }`.
When an ordinary member lacks declared codes, every play binding of that enum
field requires a table. An omitted ordinary member without aliases has no
provider representation. It cannot be read as that member, and writing it
raises an error. The `other` and `null` markers need no table entries.

For provider-owned quantum storage, each `play` maps all quantum fields and all parts of the
provider's primary key. The compiler uses the provider's APP primary-key order
and checks field types, quantum modifiers and numeric scale. Each mapped
quantum attribute uses the provider's storage, bounds, journal and automatic
reverse transaction. The played role has no quantum storage of its own.

Several `play` declarations for the same role are alternatives. For each
lookup, exactly one provider row must match. With zero matches, a role query
returns zero for the quantum fields and transfers fail with
`QUANTUM_PLAY_POSITION_NOT_FOUND`. Several matches fail with
`QUANTUM_PLAY_AMBIGUOUS`. Each provider's default primary-key query supplies
the role's read data. Switch the APP declaration to change providers between
deployments.

The consumer and providers must resolve every transfer endpoint to one quantum
store: either one unified LOCAL JDBC store, or (with spp-distributed) the same QService (`quantum {
system: UNIFIED_SERVICE; resource: r; }` in every deploying environment, one
`endpoint`, `namespace` and `serviceProtocol` in the PHY `quantumStore` of every
domain that declares one). A consumer domain whose quantum roles are all played by
other domains declares no store. With one QService every leg of the transaction
is netted into one ONE_PHASE command; the quantum stage settles first, before the
ordinary writes, and is reversed with a new `:reversal` command if a later stage
fails. Endpoints on different stores are reported as
`distributed cross-domain quantum transfer not yet supported (APP TCC pending)`.
The `play ... by` spelling is provisional. Same-domain SPP `take` continues to
define local role composition.

### Type-only service parameters

Declare `Entity ExternalLoss short loss, losses { ... }`, or put the same
`short` clause on a Role, Contract or Reference. Write
`atomic calculate register(ExternalLoss, ExternalLoss[])` and use `loss` and
`losses` in the body. The default scalar uses lower camel case, such as
`externalLoss`. An array appends `s` for each dimension, starting with the
optional array name for the first dimension. An unambiguous type spelling
(`ExternalLoss` or `ExternalLoss[]`) is still accepted in a body. Short names
take precedence. Argument-free calls prefer exact types and use a shared
player when a unique compatible participant is available.

Run `spp-basic explain SPP_EXPLICIT_PARAMETER_NAME` or
`spp-basic explain SPP_PARAMETER_SHORT_NAME_COLLISION` for signature errors.
`SPP_DUPLICATE_PARTICIPANT_TYPE` still applies to repeated participant types
of the same shape.

### Migrate existing SPP sources

Build the Basic SDK compiler, then run the migrator over one source project.

```sh
mvn -pl sdk-tools/compiler -am -DskipTests package
sdk-tools/migrate-participants /path/to/project --conflicts /tmp/spp-conflicts.tsv
printf 'ExternalLoss\tloss\nExternalLoss[]\tlosses\n' > /tmp/short-names.tsv
sdk-tools/migrate-participants /path/to/project --short-names /tmp/short-names.tsv \
  --apply --verify "mvn -B -o test"
```

The default prints a unified diff and leaves the input tree untouched.
`--summary` prints counts without the diff. Use `--manifest` to select source
files relative to the root. The conflict TSV lists repeated types and their
parameter names, differing aliases with counts and a suggested short name,
and parse errors. For differing aliases, the most frequent name is suggested.
Ties use the compiler default. Use distinct roles to resolve repeated participant
types. The TSV also identifies names that collide or would be captured by locals.

Supply a headerless, tab-separated `type<TAB>short` file with `--short-names`.
Prefix a type with its S++ domain, as in `ledger.ExternalLoss`, to override an
unqualified mapping. Use `Type[]` for an explicit array short name. The type
declaration must be in scope to install a custom name. The migrator refuses
generic words as short names, with one exception: `request` is accepted for a
Contract that a scenario takes as input, even when atomic services share it.
`--use-declared-names`
resolves the remaining aliases using declared names or compiler defaults.

For projects with statement templates, the migrator expands `include fragment;`
and `include fragment(formal=actual);` in memory using named files under
`spp/statements/`. The dry run retains the original include directives. When
a rename reaches a shared fragment, the TSV identifies the include that needs
an updated binding or fragment.

`--apply` requires a successful build in a temporary copy and a conflict-free
plan. Run it again to confirm zero edits.

### Same-domain role over an entity

A role can reuse its player's facts. For example, declare
`Role LossRegisteringOperator short registrar;` in SPP and select its player
in APP. Provide the key mapping and any field renames. Unmapped player fields
retain their names. A role with explicit fields can still project a subset of
the player.

When the roles are records of an entity of the same domain, write the `play` with
the consumer's own domain as the provider:

```app
play LossRegisteringOperator by cashvoucher.Operator { operatorNumber = operatorNumber; }
play LossReleasingOperator by cashvoucher.Operator { operatorNumber = operatorNumber; }
```

The mapping rules are those of a cross-domain play: field types, code tables and
quantum scales are checked and the entity's primary key must be fully mapped.
The roles are hydrated by the entity's default primary-key query, so a role needs no table
or reference of its own. Because the provider is in the consumer's transaction,
the deployment-environment agreement required between two domains does not
apply. A role cannot be played by its own type. Two roles that map the same
quantum field of the entity book the same position, so they can be the two ends of
one transfer. A role used for plain facts keeps working with `take` and its own
table as before; `play` is the table-free form.

A fieldless role can also declare its player in SPP with
`take Period as PeriodEnd;`. Calculation calls and scenario bindings can pass
a role to the player's type or to another role of the same player. The mapping
must provide the formal participant's facts. Shared-player binding supports
scalar and one-dimensional array arguments with matching dimensions. Changes
flow back to the caller's participant by the declared field mapping.

### Invoking a local atomic service in a test

Install the SDK and add the appframe testing artifact to the test module.

```xml
<dependency>
    <groupId>com.servpp</groupId>
    <artifactId>appframe</artifactId>
    <version>1.0-SNAPSHOT</version>
    <classifier>testing</classifier>
    <scope>test</scope>
</dependency>
```

Select the generated application and pass the generated request to the atomic
test entry. Here `applicationName` is the name declared in APP.

```java
import com.servpp.service.test.GeneratedApp;

// In src/test/java
var app = GeneratedApp.boot(dataSource, mapper).install(applicationName);
app.invokeAtomic("orders.calculateTotal", request);
```

Use `app.execute(scenarioName, request)` to test a scenario through its entry point.
The scenario owns the business checks and transaction boundary. Use a scenario
test to verify those guarantees across multiple atomic calls.

## Batch review and repair

Run `spp-basic check --source src/main/spp --format json` for JSON Lines on standard output. Each line contains one diagnostic. A successful check with no diagnostics produces an empty stream. Compiler logs go to standard error. Errors appear first, followed by warnings ordered by code, path and position. Each object's `count` is the number of diagnostics with its code.

The fields `code`, `severity`, `file`, `line`, `column`, `message`, `cause`, `fixHint` and `relatedLocations` describe the finding. Paths are relative to the checked source directory. Source locations are one-based. Project-level errors use an empty file and zero positions. Each safe edit contains a path, inclusive start and exclusive end in UTF-16 offsets, and replacement text. Apply the edits for a diagnostic together.

The [diagnostic reference](../../lang/src/main/resources/diagnostics) contains the rule, review rationale and examples for each code. Run `spp-basic explain CODE` to read the same page offline. Run `spp-basic fix --source src/main/spp --code CODE` to apply a single rule or `--all-safe` to apply all eligible edits. The command compares the source with the checked snapshot and recompiles after applying a batch. A warning may require human review even when other occurrences of the same code carry edits.

Quantum transfers in a for-each report `SPP_QUANTUM_LOOP_ENDPOINT` at compile time when an endpoint is not a participant parameter or an element of a loop over a participant collection parameter. At run time `QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED` and `QUANTUM_BOUND_REJECTED` roll the transaction back. `spp-basic explain` reads the page of each code. Inside the loop, `Type x = coll[field == expr && ...].one;` selects exactly one element by key (`.first` / `.last` take the first or last of several); it reports `PICK_COLLECTION`, `PICK_KEY`, `PICK_KEY_INCOMPLETE` and `PICK_REASSIGNED` at compile time and `PICK_MATCH_MISSING`, `PICK_MATCH_AMBIGUOUS` (`QUANTUM_MATCH_*` in a quantum update) at run time.

Set Java system properties `spp.lint.maxParticipants` (8), `spp.lint.maxCalculateStatements` (40) and `spp.lint.maxNesting` (4) to positive integers to configure the complexity warnings.
