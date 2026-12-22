# OPEX v0.11 serial replay

The v0.11 fixture is in `generator/src/test/resources/opex-trading-v011`.
It implements sections 2, 4 and 8 of the OPEX two-books design
(`design-v0.11-two-books.md`, SHA-256
`35b0fc16cc82117b3bc2bf93a1b7bb002bfe46616bc5bc230a8ed43a59d58671`).
The Basic implementation starts at `1691d9b` and follows Extension Contracts
revision 1, CORE-1. The v0.9 fixture is kept for regression.

## Result

The R4 capture used the v0.9 JDBC fixture from Basic `1ef7aff` and the same
32-case, 129-command index and input files as `verify-opex-hosted.sh full`.
The migrated v0.9 fixture matched all 129 reference checkpoints, including both
multi-market cases. The v0.11 replay ran each command to completion with the APP
`after` schedule executing a round after each accepted record. It compared
result, diagnostic, available and reserved balances, fills, order status
and filled quantity, events, and aggregate depth. It also checked the H2
journal positions against the generated service results after every command
and reconciled each market's cash against the two books. The replay projects
historical order states from generated fill and cancel reports and verifies
each live order's reported remainder against the book.

**109 checkpoints matched in every field. All 20 changed checkpoints are
accounted for below.** The first comparison exposed a replay adapter defect
in multi-market depth. The adapter now uses the R4 capture's global side,
price and acceptance ordering. All nine depth-only differences disappeared.
The capture showed identical fee amounts wherever both versions executed the
same trades, including the fee precision case.

| Intended rule | Capture checkpoints and effects |
| --- | --- |
| Return buy price improvement as soon as a trade settles | `cancel-improved-bid-remainder` 2–3 and `s3-self-trade-sweep` 3 move the price improvement from reserved to available quote. The self-trade still executes. |
| Immediate credit can fund a later order | `s1-terminal-release-after-improved-partial-gtc` 2–5 credit 10 quote at step 2. The 5-quote buy at step 3 can rest and remains on the book through step 5. |
| First-round FOK succeeds if the order can fill completely | `s11-unsupported-constraints` 2 and `s2-fok-rejection` 2–4. Both crossing FOK directions fill. Step 3 in the latter case carries forward the state from the earlier fill. |
| Market buy is IOC with a required positive cap | `s09c-market-bid-ioc-freezes-zero` 2 rejects the missing cap. `s3-funded-market-buy` 3 rejects the 240-quote commitment against a 225 balance. At step 4, a cap of 110 reserves 220, fills at 100 and 110, and releases the unused 10. |
| Market sell is IOC | `s09a-market-default-min-order` 2 fills at the resting bid. `s09b-market-ask-ioc` 3 sweeps two bids and cancels one remaining unit. `s09d-market-gtc-and-no-liquidity` 1 rejects GTC and step 2 accepts IOC and cancels its full unfilled quantity. `s3-market-ask-ioc-and-depth` 2–3 fills the available maker and cancels the subsequent unfilled order. |

For budget constraints the fixture treats the budget as a cap on gross quote
executed in the first round. An IOC budget can buy or sell only whole lots
within its cap. FOK with a budget requires the full quantity within the cap.
The FOK preflight uses the round's actual price and time priority so fresh
orders competing for the same available quantity cannot all claim it.
Each failed FOK reverses its entry legs before the plan is recomputed.
The serial entry exposes the failure through its scenario check.

## Reproduction

Use the 32 files listed in `opex2spp/slice1/cases/index.txt`. Use cases from
`qsvc-oqe/core/src/test/resources/oqe-golden/scenarios` for names absent from the
slice directory. Copy these inputs into separate `cases` directories under
the reference, migration and v0.11 scratch directories. The tests write
traces beside each `cases` directory.

- In a Basic checkout at `1ef7aff` run the Maven command below with
  `-Dtest=OpexLocalRuntimeTest -Dopex.replay.cases=<reference>/cases`. The test
  produces `traces/*.oqe.trace`. Repeat at `034fcd40` with the migration case
  directory to check the v0.9 migration (the test and its fixture were removed
  together with the APP `pushdown` form).
- On this branch use
  `-Dtest=OpexV011RuntimeTest -Dopex.v011.cases=<v011>/cases`. The test produces
  `v011-traces/*.jsonl`. The default run also checks IOC quantity caps,
  FOK failure with unchanged balances, and FOK and IOC with quote budgets.

```sh
mvn -B -ntp -Pbasic -pl generator -am test -Dsurefire.failIfNoSpecifiedTests=false
```

Append the test and cases options to the Maven command. Compare corresponding
JSON objects in case-index order and in each case's command order. SHA-256 of
compact JSON with sorted keys and a newline after each checkpoint was
`e8374540ce3ab183c8d9189eb60dd3bc929184aec874955a6c1637da32ce9cf5` for both
v0.9 runs and
`0068963d17b89394d8f5a63c2db820a58dee0743cab01f198645250bef4d60fc` for v0.11.
These digests cover the 129-command capture.

## v0.11d deployment

The APP selects the ring with `bind BookQueue.items : ring;`. The binding
applies to both sides because both use the same queue declaration. Remove it
to use the ordinary list implementation. Ordered insertions keep their
declared sort order. Ring iteration observes the current tail, and local
quantum rollback restores the ring checkpoint and quantum values. Retirement
checks apply to touched members.

Unsized decimal fields use the existing SQL default of 17 digits and scale 2.
OPEX amount fields use 18 digits at scale 10. Its maximum order configuration
uses scale 4 and the composite timestamp and acceptance priority retains its
explicit 38-digit declaration. The matching gateway uses a signed long for
each order size and price after division by the pair's left- or right-side
fraction. The quantity `1000000000.0000000001` now exceeds the fixture's
range and fails validation or returns `DECIMAL_OVERFLOW`.

The v0.11d changes continue from Basic `051f15fb` and QService `076e4c95`
under extension contract revision 1, CORE-1 and EXT-2. They update the
existing fixture and its runtimes. The earlier translation record below
describes the original v0.11 fixture.

## Execution record

Codex used the GPT-6 coding agent with a native `gpt-6-luna` draft from the
four Leadkit SPEC cards. The primary agent's deployment identifier was
unavailable. The workspace's AGENTS.md SHA-256 was
`154294754343203af3189daba5ea21ce91e4082476d85cdf559f241f7fd73f36`.
The Leadkit APP draft passed the Basic CLI check with zero review holes.
Leadkit's test and triage workflows require a native difftest descriptor.
This Basic fixture has no OPEX descriptor in the Leadkit checkout, so the
tests use the R4 capture comparator and generated-service H2 assertions.
The execution covers serial matching and local database effects. It leaves
production concurrency, a continuous scheduler, and distributed recovery
outside the verification scope.
