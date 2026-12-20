# S++ Community

The open-source compiler for S++, a language for business rules: you write the rules, the compiler generates Java, plain Spring Boot + MyBatis, or TypeScript (NestJS + Kysely). Apache-2.0, the full compiler, no account.

- **Short:** the compiler reports redundant code as a defect.
- **Safe with value:** a balance changes only by a transfer, `a.balance -> b.clearing : amount;`, applied together or not at all.
- **Checked:** AWS CardDemo, 44 COBOL programs converted, 3,558 cases compared with the original, 0 differences.

This repository keeps the name spp-basic until the planned rename to spp-community.

Website: [servpp.com](https://servpp.com/) · [Live demos](https://servpp.com/demos/) · [Read the book](https://servpp.com/book/) · [Get started](https://servpp.com/get-started/)

## Install

Put JDK 25 or newer on your PATH, then install the CLI on macOS or Linux.

```sh
curl -fsSLO https://github.com/lidonge/spp-basic/releases/latest/download/install.sh && sh install.sh && export PATH="$HOME/.local/bin:$PATH"
```

Run `spp --version` to check the installation. The CLI checks S++ and generates
code without Maven. If a new shell cannot find `spp`, add
`export PATH="$HOME/.local/bin:$PATH"` to its startup file.

See the [latest release](https://github.com/lidonge/spp-basic/releases/latest)
for Windows installation, the VS Code extension and a five-minute quickstart.

## Start here

- [S++ tutorial](docs/tutorial/spp-tutorial.md): check, generate, build and run your first scenario.
- [Business examples](examples/README.md): included Petstore and bank-deposit sources, basic by default.
- [SDK user guide](sdk-tools/docs/user-guide.md): editions, installation, CLI, VS Code and integration.
- [Built-in technical services](sdk-tools/docs/builtin-technical-services.md): paid-edition configuration, replacement and transaction boundaries.

Public documentation and release notes use English as their primary language.
Before publishing changes to the integrated examples, run
`python3 scripts/check_examples.py` to verify their reviewed import hashes,
English documentation, links, executable modes and license boundaries. Deliberate
source changes require reviewing and updating `examples/IMPORT.json`; do not
silently accept drift. Generated test/build output is not part of that inventory.
The technical-services manual describes optional components; it does not include
or relicense their implementation source.

S++ separates business behavior (SPP), application realization (APP) and physical
deployment (PHY). This source package contains the language tools, business
generator, basic JDBC runtime, offline command line, local language server and
VS Code extension source. Its own code is licensed under Apache-2.0; see
[third-party notices](THIRD-PARTY.md) for the exceptions and external dependencies.

## Build from source

JDK 25 and Maven 3.9 or later are required (the build uses `maven.compiler.release=25`; the system default JDK or Maven may be older, so set `JAVA_HOME` and `PATH` accordingly). Maven downloads external dependencies
from public repositories. The included `vendor/antlrmustache` modules build the
template engine from source; a sibling checkout or preinstalled S++ JAR is not needed.

```sh
mvn -B -Pbasic,basic-example clean install
java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar --version
```

Run the Maven command from the SDK root for standard verification. The
`basic-example` profile adds the custom-services sample and every demo listed
in `examples/pom.xml` to the same reactor. Maven regenerates and compiles their
Java and runs their tests with the SDK built from this checkout. Set
`MAVEN_OPTS=-Dmaven.repo.local=/path/to/repository` to use a separate local
Maven repository.

For Community release builds, use the exact Git tag as the Maven revision.
The CLI version and generated runtime dependency both use that revision.

```sh
release=$(git describe --tags --exact-match --match '[0-9]*.[0-9]*.[0-9]*' HEAD) &&
mvn -B -Drevision="$release" -Pbasic -pl sdk-tools/basic-cli,sdk-tools/language-server -am clean install
```

Before building generated Maven applications outside this source reactor, install
the basic compiler/runtime artifacts into your local Maven repository:

```sh
mvn -Pbasic -DskipTests install
```

The basic compiler requires no account and imposes no scenario quota or
deployment-topology license limit. Generated business code does not acquire a
license merely because this compiler produced it. Application authors choose
their own distribution terms and dependencies.

The [APP repository guide](docs/app-query-and-persist.md) covers named query
predicates, explicit write keys and the syntax migration command.

The [custom services example](sdk-tools/samples/custom-services/README.md)
demonstrates generated persistence, complete-field updates, optimistic version
conflict protection and an explicitly configured technical service. Official
request coordination, property tracking, partial-update selection and Seata
adapters are supplied separately. Automatic parallel update scheduling is
included and on by default when APP requests `ordinaryUpdates: PARALLEL`. Public interfaces
allow other implementations. Basic concurrency protection remains active without
those optional implementations.

## Technical services in the open source tree

Technical behaviour is added in APP and PHY, never in the business S++, and the same S++ runs with or without it. Two ready-made services are included.

| Feature | What it does | Manual |
| --- | --- | --- |
| Durable background insert (`DurableAsyncService`) | An APP `intercept ... before` hook accepts a single-row insert into a local persistent log and commits it later on a thread pool; unfinished calls are replayed after a restart. Native Java and Spring MyBatis. | [docs/durable-async-service.md](docs/durable-async-service.md) |
| Table read cache (`readCache`) | An APP table key `readCache: invocation \| caffeine \| valkey` answers primary-key reads from a cache; a commit invalidates what it wrote (Spring: the written keys; native: the tables). Off by default. | [docs/reference/app-performance-keys.md](docs/reference/app-performance-keys.md#row-caches-of-app-mapped-tables-readcache) |

## Deployment scope of open Basic

Open Basic runs a generated application in **one process** (`LOCAL` deployment): one
or more APP application domains in the same JVM, the standard central quantum store
(`jdbcQuantum`, journal settlement over the application's database) in the same
process, the in-process SAGA and TCC object-store paths, the compiler, generator,
CLI and editor tooling. Business S++ is identical in every deployment; the
deployment choice stays in APP/PHY, and the APP/PHY language itself is open.

The following APP/PHY features compile in Basic but need the separately supplied
closed module **spp-distributed** at run time:

| APP/PHY feature | Needs |
| --- | --- |
| `domainRoute` / `domainRpcToken`: domains of one application in several processes (`/spp/atomic`, `/spp/deployment`) | spp-distributed (multi-process runtime) |
| PHY backend `coordinator dtm` (distributed SAGA over DTM), TCC quantum settlement | spp-distributed (transaction engines) |
| PHY quantum store `adapter quantumService` (remote QService, `UNIFIED_SERVICE`) | spp-distributed (QService client) |
| APP `push` groups hosted in QService, `calc deploy` / `prefab deploy` | spp-distributed (QService tools) |
| PHY backend `adapter seata` | spp-distributed (parked Seata integration) |

Without the module these features fail with a clear message ending in
`requires spp-distributed on the classpath (open Basic supports the single-process
LOCAL deployment only)`. The closed modules plug in through public
`ServiceLoader` interfaces listed in [EXT-5](EXTENSION-CONTRACTS.md#ext-5-deployment-extensions);
other implementations may use them too. Open Basic carries no licence checks.

The versioned [extension requirements](EXTENSION-CONTRACTS.md) describe the public
contracts for custom request handling, update field selection, model tracking,
transaction stages and scheduling, with links to interfaces and acceptance cases.

For local editing, build the language-server and basic CLI JARs first, then:

```sh
cd sdk-tools/vscode
npm ci --ignore-scripts
npm run build:client
node tools/package-vsix.js --basic --vsce /path/to/@vscode/vsce/vsce \
  --cli-jar ../basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar \
  --language-server-jar ../language-server/target/spp-language-server-1.0-SNAPSHOT.jar
```

This source tree contains no Git history or commercial implementation. A
`PUBLICATION_BLOCKED.md` file, when present, identifies a review snapshot whose
release prerequisites are still incomplete. Do not present such a snapshot as a
complete public SDK distribution.

Signed basic VSIX releases can be checked from an independently trusted copy of
the verifier. Select the basic extension identity and expected version explicitly:

```sh
node sdk-tools/release/verify-vsix.mjs --artifact spp-tools-basic-0.1.2.vsix \
  --manifest manifest.json --signature manifest.sig --public-key /trusted/release-public.pem \
  --expected-version 0.1.2 --expected-extension servpp.spp-tools-basic
```

An ephemeral `local-test` signature requires `--allow-local-test` and establishes
only the local test chain. It does not turn a review build into an official release.

## Source ownership and downstream integrations

See [repository responsibilities](docs/repository-role.md). Basic fixes are
maintained here; downstream commercial workspaces consume a pinned revision.
