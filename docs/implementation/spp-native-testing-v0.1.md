# Native S++ testing and source mapping, V0.1

The 2026-12-02 S++ testing and debugging design specifies native unit and
functional tests in sections 3.1, 3.2 and 3.5 and JSR-45 source locations in
section 4.2. This implementation covers the first two steps in E6. Baseline
`909a673` used hand-written Java acceptance tests and generated Java source
locations. The implementation commits are `d54da66`, `8d08e4d`, `bac3a36`,
`e0e4665` and `03d0f3d`.

The [SDK guide](../../sdk-tools/docs/user-guide.md#native-s-testing) documents
the test syntax and execution. [Petstore](../../examples/demos/petstore/src/test/spp)
exercises checkout, pricing, reservation outcomes, return and cancellation,
and direct atomic checks and persistence. Runtime acceptance requires the
expected reply and stored facts, concrete ledger movement and journal counts
where declared, and conservation for each execution. Intentional negative
cases exercise an atomic call from a functional test, a missing cross-domain
fake, and an expected-versus-actual mismatch. All three must exit nonzero and
name the test source line.

## Execution evidence

Codex API session. Installed CLI version `0.171.0`. The exact model identifier
and serving runner version were unavailable. Maven used Temurin JDK
`25.0.5.1+2`, Maven `3.9.16`, the dedicated NVMe Maven cache and the server's
`heavy.sh` wrapper.

| Governing file | SHA-256 at implementation start |
| --- | --- |
| `AGENTS.md` | `154294754343203af3189daba5ea21ce91e4082476d85cdf559f241f7fd73f36` |
| `examples/AGENTS.md` | `0017ca6dcf57a2398f56e8de583c4fea836391b7b5f4c7fccb2e642387e61327` |
| `examples/demos/petstore/AGENTS.md` | `ee638ceee0d48c3b60b6bb901dec04fb1e196b36e74ef65530f3399845083c04` |
| Design V0.1 | `caed4e95af96826a6eb3eada0d321d0bf987be94174fb04c562d708ed8b3e2a8` |

| Command | Observed result |
| --- | --- |
| `mvn -Pbasic -fae test` | SDK reactor passed. 1,779 cases passed and 2 were skipped. |
| `mvn -Pbasic -DskipTests install` | Final SDK installation passed. |
| `mvn -Pbasic -pl lang,generator -Dtest=SppTestCompilerTest,BusinessCalculationGenerationTest,ScenarioConditionGenerationTest,AsciiIntegerTextGenerationTest test` | 23 targeted tests passed after the final test discovery and mapping adjustments. |
| `mvn -f examples/demos/petstore/pom.xml test` | 67 passed using default discovery, including 21 native functional cases, 5 native unit executions and 41 legacy Java cases. |
| `npm run check` and `npm test` in `sdk-tools/vscode` | Syntax checks passed. 64 tests passed and 2 requiring a commercial CLI JAR were skipped. |

The full Petstore coverage report recorded 628 of 853 executable lines
and 185 of 406 condition outcomes.
The report paths are relative to the application's S++ input directory.
`coverage.tsv` SHA-256 was
`beaaa7757e72a6f778e27944c6e691a30efb407a65fbff70c3cf5ca5eec3fc03`.
The probed `SimpleCheckStockReceiptQuantity.class` SHA-256 was
`9c78964aaebb1b01a35f574d6b19f7a4b38265f56fb7808da58a701ed7e7e937`.

| Source | Line | Recorded result |
| --- | ---: | --- |
| `petshop/catalogue/petshop-scene-receiveShopStock.spp` | 4 | The `require` condition took both branches in the full native run. |
| `petshop/catalogue/petshop-scene-receiveShopStock.spp` | 21 | Neither branch of the scenario check ran. |
| `petshop/payment/petshop-scene-payShopOrder.spp` | 4 | The scenario's buyer check ran. |

The filtered CLI run selected one case with `spp test --unit --file
services.spptest --name "Zero stock"`. It reported one pass, zero failures and
25 skipped cases. The same stock receipt `require` showed a hit on the false
outcome. The three intentional failures in a temporary `.spptest` file
reported exit 1 and source lines 5, 10 and 16 with expected and actual values.
The temporary file was removed.

## Debugger spike

JDI on JDK 25 reported Java and SPP strata for the generated
`SimpleCheckStockReceiptQuantity` class. A JDI request for
`locationsOfLine("SPP", "petshop-scene-receiveShopStock.spp", 4)` resolved to
Java line 74. The running generated service hit the installed breakpoint. The
SMAP keeps Java as the default stratum.

Debugger for Java 0.60.0 lists Java as its breakpoint language. Its Java
Debug Server 0.53.2 resolves `setBreakpoints` through JDT's Java compilation
unit lookup. The installed manifest and server source indicate that the
extension needs S++ breakpoint translation. The runtime experiment used JDI
directly. [Extension manifest](https://github.com/microsoft/vscode-java-debug/blob/0.60.0/package.json#L50-L59)
[Breakpoint request](https://github.com/microsoft/java-debug/blob/0.53.2/com.microsoft.java.debug.core/src/main/java/com/microsoft/java/debug/core/adapter/handler/SetBreakpointsRequestHandler.java#L285-L317)
[JDT source lookup](https://github.com/microsoft/java-debug/blob/0.53.2/com.microsoft.java.debug.plugin/src/main/java/com/microsoft/java/debug/plugin/internal/JdtSourceLookUpProvider.java#L152-L169)

## Limits

All original Petstore Java tests remain. The native ports use typed
cross-domain fixtures, including explicit stock movements. The generated
application executes the transaction boundaries and writes the H2 ledger.
The Java tests cover real provider implementations, injected faults,
persistence layouts, optional idempotency behavior, concurrency and restart
paths that native tests do not model. Full Petstore parity is still open.
Interface and deployment integration tests, execution trace reports, and
S++-aware editor breakpoints are later design steps. H2 results apply to local
execution.

The implementation uses the JUnit and ASM dependencies identified in the
[third-party notices](../../THIRD-PARTY.md#native-testing-and-source-maps).
