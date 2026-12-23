# SDK test generation and mutation analysis (C18), design note and MVP

Status: MVP (phase 1) plus phase 2 (section 7) on branch `feat/sdk-testgen2`, based on `ngr/main` (not merged; spp-basic main is frozen until 2026-12-14 07:00 Chicago).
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

Run 2026-12-13; full report and suite: `sdk-tools/testgen/pilot/`.

- Model: 94 atomic services in `petshop`; 186 candidate tests; 180 pass on the current build and are kept:
  102 boundary (22 checks), 2 conservation (`transferWalletFunds`), 76 recorded calculation tests (38 calculates).
  Services covered: 61 of 94.
- 6 rule-derived conservation tests dropped (the current build disagrees): `payOrderFunds`, `refundCancellationFunds`,
  `refundReturnFunds` move funds of `Merchant`, whose APP table has a platform primary key (`merchantRowId`) that a
  unit test cannot supply (the runner rejects the field: it is not a participant fact). This is a runner gap, not a
  business defect: unit tests of quantum updates need the runner to assign technical identity itself (done: the native
  runner now gives such participants a test key; `merchant-funds.spptest` of the petstore demo (`src/test/spp`) runs the three services on native, Spring and TypeScript). A technical key wins over an index field when naming the quantum key.
- Unit-test keys on Spring and TypeScript: the test emitters assign the same `T<n>` keys with the native rule
  (`SppTestPlatformKeys`, same premise: the service is one the native runner keys, `QuantumEmit` metadata provider;
  same table test: exactly one APP-only primary key column, its declared length or the generator's default varchar
  length). Those targets key such a participant by its performer identity (`SpringDomainEmitter.platformIdentityColumn`),
  so for each participant whose type a transfer leg names, the emitted test uses the identity the test gives, else
  writes the test key into the identity field; a leg is matched to the participant whose test key it names and checked
  against that participant's real key, and a leg naming no test key fails at run time with the type, the written key
  and the assigned keys. Boundaries: the identity field is left unset (as native leaves it) when the test or the service
  reads it, so the leg then checks the empty identity; Spring needs the role played by one performer with a String
  identity, a technical-key table without a performer stays `SPRING_TARGET_UNSUPPORTED`; the language allows one
  participant per type, so two keyed participants of one type cannot collide; an APP table annotation that changes the
  default varchar length is not read by the emitters (the native runner reads the generated DDL).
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

1. ~~**Functional tests per rejection code**~~ (done in phase 2, section 7.1; seeding stored entities is still open): generate `test ... scenario` with stored entities (`given Entity key`)
   and fakes for cross-domain calls (`fake d.service returns {}`), one per code a scenario can reach through its
   checks. Needs the key paths from APP and a fake shape from the provider's signature.
2. **Interface and integration kinds** need the E2 syntax (`interface test`, `integration test ... deploy (...)`)
   in the `.spptest` grammar and runner; that is appframe/runner work, deferred until the NGR rewrite lands.
3. **Collections**: checks and quantum updates that loop over participant collections (`StockLine[]`) are skipped by the
   generator. The runner side is done: unit `given xs [ { .. }, { .. } ]` gives the elements of a collection participant
   (native, Spring, TypeScript); the generator still has to emit it.
4. **Participant identity** (`cart.buyer == buyer`): needs the key fields from APP to build equal/unequal pairs.
5. **Survivor triage**: equivalent mutants are not detected automatically; survivors are listed for review.
6. **Billing by content hash** (C18) and a `spp testgen` subcommand in `basic-cli` once main reopens.

## 7. Phase 2: functional tests per rejection code, collections, the services phase 1 skipped

Still no new S++ or `.spptest` syntax: everything below emits the existing `test ... scenario` and `unit test ... for`
forms. Run 2026-12-13 against the NGR runner (`ngr/main` c1cfe616); suites and reports in
`sdk-tools/testgen/pilot/phase2/` (petstore `petshop`, bank-deposit `bankdeposit`). Mutation analysis was not rerun in
phase 2 (about 3 h per domain); the phase 1 figures in section 5 are for the phase 1 suite.

### 7.1 Functional tests (scenario level)

For every scenario the generator reads the call list in document order (an `if` ends the unconditional prefix) and
follows which request participant paths are still the caller's own values:

- A calculate taints the paths it assigns; any other step (implicit read/insert, query) taints the participant it is named
  for (`findBuyer` taints `buyer`), or every participant when the name does not say.
- A check whose rule paths are all untainted and whose participants are all scenario participants is *request-bound*.
  Its rule analysis is the phase 1 one (candidates, baseline, evaluator), reused unchanged.
- For each rejection code of a request-bound check, one test `test "..." scenario S { request {..} expect rejected CODE;
  expect journal count 0; }`. The request is the violating assignment plus the baselines of the request-bound checks
  before it, so earlier checks pass.
- Per scenario, two **recorded** requests (typical values, zero/blank values; request-bound baselines overlaid). The
  outcome (`accepted` or `rejected CODE`) is recorded from the current build and marked `[recorded]`, like calculations.
- A scenario that calls another domain fails with `the scenario called d.s`; the harness adds `fake d.s returns {}` and
  runs it again (up to 4 rounds).
- Everything is run once on the unmutated build; a test the build disagrees with is dropped and listed in the report
  (for example `PARTICIPANT_NOT_IDENTIFIED` when an `identify` step needs a key the request did not carry).

The report gains a **Rejection codes** section: how many documented codes of the domain's `RejectionCode` enum have a
generated negative test, by test kind, and which have none.

### 7.2 Collection participants and nested participants

Unit tests can `given` a participant whose *fields* hold collections or other participants. A participant that is itself
an array (`StockLine[] stockLines`) takes `given stockLines [ { .. }, { .. } ]` (the demos' `collections.spptest` and, for assertions on output participants, the petstore `spp-native/collection-results.spptest` run
the services this way); when this phase was written the grammar took only an object there, and the runner bound it to
a list parameter only by default (empty list). So:

- New profile C for calculates and recorded checks: nested participants repeat the top-level values (identity such as
  `cart.buyer == buyer` holds) and every collection gets one element built the same way; profile D (checks only) makes the
  nested participants differ.
- Calculation probes also cover assigned collections (`cart.lines.size`, `cart.lines[0].quantity`) and assigned nested
  participants (their first four scalar facts), so calculates with only object outputs (`initialize*Agreement`) are covered.
- Checks the rule evaluator cannot read (loops, locals, participant identity) are no longer skipped: they run on the
  profiles and the outcome is recorded (`recorded-check`), including the code.

### 7.3 Results

| Demo | Tests passing on the current build | Atomic services covered (phase 1: 61/94 petshop) | Scenarios with a functional test | Documented codes with a negative test |
|---|---|---|---|---|
| petstore, `petshop` | 361: 102 boundary, 2 conservation, 156 calculation, 10 recorded-check, 38 functional, 53 functional-recorded | 79 of 94 | 27 of 28 | 21 of 27 |
| bank-deposit, `bankdeposit` | 305: 128 boundary, 2 conservation, 66 calculation, 24 recorded-check, 32 functional, 53 functional-recorded | 60 of 73 | 27 of 27 | 42 of 61 |

Run time of generate, record and validate: about 3 min per domain (mutation analysis excluded). The demos are not
changed; the harness copies the pom (and, for a demo without native-test wiring, adds the `spptestcompile`
goal and the JUnit Jupiter dependency in the scratch copy only).

Still not generated, with the reason (petshop, 15 services):

- 12 services take a participant **collection** as a parameter (`quoteOrder`, `captureCartLines`, `filterProducts`,
  `checkReservedInventory`, ...): not expressible in a unit test (see proposals).
- 3 quantum updates (`payOrderFunds`, `refundCancellationFunds`, `refundReturnFunds`) move funds of `Merchant`, whose APP
  table needs a platform primary key a unit test cannot supply (phase 1 finding, unchanged).
- Rejection codes with no negative test (petshop: `CUSTOMER_EXISTS`, `EMPTY_CART`, `INSUFFICIENT_STOCK`,
  `INVENTORY_ITEM_NOT_FOUND`, `RESERVATION_MISSING`, `SOLD_STOCK_MISSING`) are decided on stored facts or by a callee in
  another domain: they need stored entities (`given Entity key`) and typed fakes.

### 7.4 Proposals (not implemented; need the owner or the runner)

1. ~~**Array participants in unit tests**~~ (done): `given stockLines [ { .. }, { .. } ]` sets a collection parameter.
   The petshop and bank-deposit demos run the parked services with it; one of them (`initializeCatalog`) still needs a
   cross-domain fake, which a unit test cannot take.
2. **Interface and integration tests** (E2): `interface test` against the generated OpenAPI, `integration test ... deploy (...)`.
   Unchanged from phase 1; needs the grammar and runner.
3. **Seeding from APP keys**: give the generator the entity key paths of each `given Entity key` (from APP) and the typed shape
   of cross-domain replies (from the provider's signature) so the remaining codes get a negative test, and `identify`
   steps can be satisfied. Reads only existing model data; no new syntax.
4. ~~**Unit-test identity for quantum participants** (`merchantRowId` platform keys), as in phase 1.~~ (done in the native runner; Spring and TypeScript unit tests use the same keys.)
