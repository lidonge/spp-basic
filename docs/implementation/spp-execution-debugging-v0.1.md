# S++ execution debugging, V0.1

The 2026-12-02 S++ testing and debugging design, sections 4.1, 4.4 and
4.5, specifies execution traces, runtime S++ stacks and trace comparisons.
The starting revision `7991f8b` had JSR-45 mappings and native test assertion
reports. The basic SDK optionally omitted invocation logging. This work uses
the appframe invocation diagnostics channel and follows
[EXT-1](../../EXTENSION-CONTRACTS.md#ext-1-technical-service-lifecycle) for
technical observers. APP/PHY owns deployment settings.

Step 3 acceptance exercises a real Petstore stock receipt. A trace must
name the S++ check, query and transfer, report the query key and row count,
and show the movement from the supply balance to available stock. The
H2-backed inventory must increase by the same amount. A zero-quantity
receipt must show a failed require and stop before settlement. Opening an
exported trace in S++ Tools must resolve relative S++ source links.

| Governing file | SHA-256 |
| --- | --- |
| `AGENTS.md` | `154294754343203af3189daba5ea21ce91e4082476d85cdf559f241f7fd73f36` |
| `examples/AGENTS.md` | `0017ca6dcf57a2398f56e8de583c4fea836391b7b5f4c7fccb2e642387e61327` |
| `examples/demos/petstore/AGENTS.md` | `ee638ceee0d48c3b60b6bb901dec04fb1e196b36e74ef65530f3399845083c04` |
| Design V0.1 | `bb3bcfcf7e1cbfe51129e849bf6116849965b5289ff4d744f7d4c91a4203d507` |

A coding-agent API session. The installed agent version was `0.171.0-alpha.13`. The
exact model and serving runner identifiers were unavailable. Maven used
Temurin JDK `25.0.5.1+2`, Maven `3.9.16`, the dedicated NVMe Maven cache and
the maintainer's build wrapper. The initial SDK install with
`-Pbasic -DskipTests` succeeded. Runtime SMAP reading uses the JDK class-file
API. JSON traces use the SDK's Jackson dependency.


## Step 3b acceptance

The Step 3 commit is `aa02638`. Step 3b verifies that a runtime exception in
Petstore resolves to the actual SPP statement through the SMAP attached by
`sppdebug`. A rejected stock receipt names its source-level require and shows
the participant state. The default log keeps a business rejection on one
line. The test formatter can include the generated Java frames.

A failing native test compares its trace against the same case's latest
passing baseline. Two consecutive failures must both compare against that
baseline. The deployment comparison uses the same Petstore catalogue
request and H2 data via LOCAL calls and authenticated domain HTTP. The test
asserts that provider steps are present in both traces. The HTTP test hosts
both endpoints in one JVM. Its coverage applies to the routing and trace
protocol. Production multi-process recovery and QService are outside this
acceptance.

The packaged CLI compared a Petstore trace prefix with a controlled copy
whose require result was flipped. It exited 1 and printed the following
difference. The equal comparison exited 0 and a missing file exited 2.

```text
First divergence at step 2 (require petshop.checkStockReceiptQuantity) at petshop/catalogue/petshop-scene-receiveShopStock.spp:4
  passed
  expected: true
  actual:   false
```

The compared files had SHA-256 digests
`c1a6d213a12361f966f668950b6415e9b7756cf298c861c30dca1d1d839328c7`
and `ef7293c954e7c76e29ac7ae2bc3cae615a5cd19377b2868e7a778ad18ff65999`.


The native CLI probe compiled and passed one isolated Petstore case with
quantity 1. The same case then supplied null and ran with
`spp test --unit --file trace-probe.spptest --java-frames`. It exited 1,
mapped the exception to S++ line 4, and displayed its generated Java frame
at `SimpleCheckStockReceiptQuantity.java:80`. The report retained the
passing baseline and showed its first divergence at
`stockReceiptAgreement.quantity` (expected 1, actual null).

## Regression runs

| Command | Observed result |
| --- | --- |
| `mvn -Pbasic -fae install` | SDK reactor passed with 1,783 tests passed and 2 skipped. |
| `mvn -Pbasic -pl generator -Dtest=OptionalEnhancementsGenerationTest test` | Four tests passed after the final PHY catalog adjustment, including the domain-level setting check. |
| `mvn -f examples/demos/petstore/pom.xml test` | 72 passed, including 26 native cases and five new trace acceptance cases. |
| `npm run check` and `npm test` in `sdk-tools/vscode` | Syntax checks passed. 65 tests passed and 2 commercial-JAR cases were skipped. |

The Petstore receipt test verified a transfer of 2 units from the supply
balance. The trace showed available stock changing from 10 to 12, and the
subsequent H2 inventory query confirmed the increase. The VS Code suite
exercised link parsing and package assembly.

The final generator and CLI installation used
`mvn -Pbasic -pl generator,sdk-tools/basic-cli -DskipTests install`.
Regenerating Petstore with separate shop and product trace settings
preserved all 72 test passes. Its coverage report SHA-256 was
`4ac3c2e9b9743a4500d24e83b3e530b7b62cda740094120bc6e496816a128c64`.
