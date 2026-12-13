# SDK test generation and mutation analysis (C18), design note and MVP

Status: MVP on branch `feat/sdk-testgen` (not merged; spp-basic main is frozen until 2026-12-14 07:00 Chicago).
Decision: pending-decisions C18 (direction decided 2026-12-02), test syntax E1–E6 (A-097), tracker row C18 `sdk-testgen`.

## 1. What C18 asks for

- The SDK generates tests **by rule, not by AI**, in four kinds: unit (all branches and boundaries), functional
  (normal path and every rejection code, automatic fakes, conservation assertion), interface (against the
  generated OpenAPI), integration (the same test under several deployments); plus mutation analysis.
- Expected business values come from the program's current behaviour and count only after the developer confirms
  them; interface and deployment-consistency checks are fully automatic.
- Billing (weekly allowance by analysed atomic service/scenario content hash, mutation analysis charged extra) is
  out of scope for the MVP; the tool already works per service, so the hash unit exists.

## 2. Shape of the solution

`sdk-tools/testgen` (artifact `spp-testgen`, main class `com.servpp.sdk.testgen.Main`) is a separate module. It
reads the domain through the compiler (`GeneratorUtil.readTranslationProject`, the same model the generator uses)
and the compiler's parse trees, and **emits ordinary `.spptest` files**. It does not touch `appframe`, the emitters,
the generator or the test runner: the generated suite runs through the existing goals (`sppcompile`,
`spptestcompile`, surefire, `spp test`), so it keeps working while NGR rewrites appframe and the emitters, and the
developer reads and confirms S++ tests, never Java.

```
.spp/.app/.phy ──compiler model + parse trees──► Generator ──► generated.spptest (rule-derived + probes)
                                                    │                     │ run once on the current build
                                                    │                     ▼
                                                    │        record probes, drop disagreements ──► generated.spptest
                                                    ▼                                                  │
                                                 Mutants ──one edit per scratch copy──► rebuild + run ─┘──► report.md
```

Commands:

| Command | Does |
|---|---|
| `spp-testgen list --source DIR --domain D` | services, participants, generable tests, mutants by operator |
| `spp-testgen generate --source DIR --domain D --application A --out FILE` | writes the rule-derived suite (recorded tests still as probes) |
| `spp-testgen run --demo DIR --examples-pom POM --domain D --application A --work DIR [--jobs N] [--limit K] [--only M001,..] [--maven-arg ARG]..` | generate, record, validate, mutate, report |

The business source is read-only: the demo is copied to `WORK/base` (pom + `src/main` only, the demo's own tests
left out), each mutant is one textual edit in its own copy `WORK/mutants/Mnnn`.

## 3. Test kinds

| Kind | Source in the model | Expected values | MVP status |
|---|---|---|---|
| **Unit: rule boundary** (`boundary`) | each `require(cond, Code)` of an `atomic check` | derived from the rule; then confirmed against the current build | works |
| **Unit: conservation** (`conservation`) | each straight-line `quantum update` (`a.x -> b.y : amount`) | derived from the transfers (every read sees the start positions); the runner asserts conservation on every run (E4) | works for scalar participants |
| **Unit: calculation** (`calculation`) | each `atomic calculate` over scalar participants; outputs = assigned participant fields | recorded from the current build (C18) | works; must be confirmed by the developer |
| Functional (scenario, every rejection code) | scenario call graph + checks it reaches | needs stored-entity seeding and generated fakes | **gap** (section 6) |
| Interface (OpenAPI) | generated OpenAPI | automatic | **gap**: `.spptest` has no `interface test` yet (E2) |
| Integration (deployments) | APP deployments | automatic (same result everywhere) | **gap**: `.spptest` has no `integration test ... deploy (...)` yet (E2) |

### 3.1 Rule boundary tests

For an atomic check whose body is a list of `require` statements:

1. Every condition is split at `&&`/`||`/`!`. For each comparison with a scalar participant field the generator
   collects candidate values: numbers `c - δ, c, c + δ` (δ = 1 for integers, one unit of the declared scale for
   `decimal(p,s)`), field-versus-field numbers around a common base, every member of an enum (plus unset), text
   `"X1"` versus unset (`BLANK`), both booleans. Constants and enum members are resolved through the model.
2. A baseline assignment that satisfies every `require` is found by bounded search.
3. Each candidate value of each field is applied to the baseline in turn. A small evaluator of the S++ condition
   subset gives the expected outcome: `accepted` or `rejected <first failing code>` (S++ defaults apply: an unset
   number reads 0, an unset text is blank).
4. Anything outside the evaluator's subset (loops, locals, participant identity such as `cart.buyer == buyer`)
   skips the service with a reason in the report: the generator never guesses.

### 3.2 Conservation tests

For a quantum update made of transfers between scalar participants, the start positions are set (sources 100,
targets 5, amount 30 and then the whole source), the end positions are computed from the transfers and asserted;
conservation itself is asserted by the runner after every unit run (E4). Updates that loop over a participant
collection are reported as not generated.

### 3.3 Recorded calculation tests

Two input profiles per calculate (A: small distinct positive values and the first enum member; B: zero, blank and
the last member). A first run uses probe tests (`expect rejected SPP_TESTGEN_PROBE`, `expect x == "spp-testgen-probe"`)
whose failure message carries the actual outcome and values; the final suite asserts them. These are the current
behaviour, marked `[recorded]`, and must be confirmed (C18).

### 3.4 Self-validation

Rule-derived tests are run once against the unmutated build. A test the build disagrees with is dropped from the
suite and listed in the report ("rule-derived tests the current build disagrees with"): each is either an evaluator
limit or a real defect, and a person decides which.

## 4. Mutation analysis

Mutants come from the parse trees of the domain's atomic services and constants; each is one edit at an exact
source position:

| Operator | Mutation |
|---|---|
| ROR | `>`↔`>=`, `<`↔`<=`, `==`↔`!=` |
| LCR | `&&`↔`\|\|` |
| CRP | rule constant / numeric literal + one unit (const also − one unit) |
| RCR | rejection code replaced by another member of its enum |
| RQD | `require` deleted |
| QTD / QTA | transfer direction reversed / transfer amount + 1 |
| AOR | `+`↔`-`, `*`↔`/`, `+=`↔`-=`, `*=`↔`/=` |
| CNG | `if` condition negated |

A mutant that does not compile is *stillborn* and excluded. A mutant is *killed* when at least one generated test
fails (or the run times out), otherwise it *survives*. The report gives the score over all mutants of the domain
and over mutants inside services that have generated tests, per operator, and lists each mutant with its state
and one killing test. Mutants run in parallel scratch builds (`--jobs`).

The OSS demo waves (spp-examples PRs #73, #78) used hand-written mutant lists (`tools/mutate.py`) checked by a
difftest against the original program. This tool generates the mutants from the model and checks them with
generated tests, so it needs no oracle; the two are complementary (a difftest is the oracle for translations).

## 5. Pilot: petstore, domain `petshop`

Run on epyc (2× AMD EPYC 7571), 2026-12-13; full report and suite: `sdk-tools/testgen/pilot/`.

- Model: 94 atomic services in `petshop`; 186 candidate tests; 180 pass on the current build and are kept:
  102 boundary (22 checks), 2 conservation (`transferWalletFunds`), 76 recorded calculation tests (38 calculates).
  Services covered: 61 of 94.
- 6 rule-derived conservation tests dropped (the current build disagrees): `payOrderFunds`, `refundCancellationFunds`,
  `refundReturnFunds` move funds of `Merchant`, whose APP table has a platform primary key (`merchantRowId`) that a
  unit test cannot supply (the runner rejects the field: it is not a participant fact). This is a runner gap, not a
  business defect: unit tests of quantum updates need the runner to assign technical identity itself.
- Not generated (30 services, reasons in the report): checks with loops or locals (4), participant identity
  (`checkCart`, `checkOrderOwner`, `checkNewCustomer`), quantum updates over `StockLine[]` (6), calculates over
  participant collections or with no scalar output.
- Mutation analysis: 243 mutants, 0 stillborn.
  - **Inside services with generated tests: 119 of 125 killed = 95.2%.** The 6 survivors are `+=`→`-=` over a
    participant collection the profile leaves empty (5) and one literal in `priceLine` (`2`→`3`), i.e. the inputs
    never reach that code: collection inputs are the next step.
  - Over every mutant of the domain: 119 of 243 = 49.0%; the other 118 survivors sit in the 33 services without
    generated tests (scenario-level and collection logic), which functional tests (gap 1) are meant to cover.
  - By operator (killed/survived): ROR 34/28, RCR 29/13, RQD 29/13, CRP 18/22, LCR 4/4, CNG 2/17, AOR 1/21,
    QTD 1/3, QTA 1/3.
- Cost: one scratch build plus test run is about 50 s; 243 mutants took about 3 h at 4–8 parallel builds on a busy
  machine (`--jobs 4 -T 2`, one surefire fork each, under `heavy.sh`). `--resume LOG` continues an interrupted run.

## 6. Gaps and next steps

1. **Functional tests per rejection code**: generate `test ... scenario` with stored entities (`given Entity key`)
   and fakes for cross-domain calls (`fake d.service returns {}`), one per code a scenario can reach through its
   checks. Needs the key paths from APP and a fake shape from the provider's signature.
2. **Interface and integration kinds** need the E2 syntax (`interface test`, `integration test ... deploy (...)`)
   in the `.spptest` grammar and runner; that is appframe/runner work, deferred until the NGR rewrite lands.
3. **Collections**: checks and quantum updates that loop over participant collections (`StockLine[]`) are skipped;
   unit `given` takes one object per participant today.
4. **Participant identity** (`cart.buyer == buyer`): needs the key fields from APP to build equal/unequal pairs.
5. **Survivor triage**: equivalent mutants are not detected automatically; survivors are listed for review.
6. **Billing by content hash** (C18) and a `spp testgen` subcommand in `basic-cli` once main reopens.
