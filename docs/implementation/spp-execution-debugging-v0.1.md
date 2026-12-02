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

Codex API session. The installed Codex version was `0.171.0-alpha.13`. The
exact model and serving runner identifiers were unavailable. Maven used
Temurin JDK `25.0.5.1+2`, Maven `3.9.16`, the dedicated NVMe Maven cache and
the maintainer's `heavy.sh` wrapper. The initial SDK install with
`-Pbasic -DskipTests` succeeded. The implementation uses existing Jackson
and JSR-45 infrastructure and adds no third-party dependency.
