# Server-side evaluation of a balance-dependent transfer amount

> NGR (12-12): Basic no longer sends amount text to a store. Generated code computes a balance-dependent amount
> from the balances its positions held when they were locked (`$q.amount`, QuantumEmit), and prefab calls are
> generated methods (`<Domain>Prefabs`). The `SERVER_SIDE_AMOUNT` capability, `SettlementCommand.transfers` /
> `AmountTransfer`, the boundary amount transfers and their evaluation in `JournalQuantumSettlement` and
> `SettlementQuantumAccessAdapter` are deleted. Hosted QService evaluation is to become generated code (task 6a).
> The design below is kept as history.

Requirement QT-2, builds on [QT-1](quantum-transfer.md). Status: design plus the implementation listed under
"Status" at the end.

## Why

`A.balance -> B.balance : A.balance * 0.5` read `A.balance` before the transfer. In a composed deployment the
read is a committed read and the transfer a later command, so two concurrent withdrawals both see 100 and both
move 50 (the account ends at 0, serialized it must end at 25). A transfer amount that depends on a balance
must be evaluated **inside the entanglement**, in the locked step, in every deployment mode. The compare-and-set
"balance still equals what I read" fallback is not adopted.

## One interface in every mode

The compiler lowers every transfer whose amount reads a quantum field into the same *amount transfer*:

```
from position, to position, expression text, operands ($name -> position), params (@name -> decimal)
```

The SDK ships it as part of the settlement command. The positions' fixed legs (transfers with a constant amount)
keep travelling as ordinary mutations. The store that holds the positions evaluates the expression itself, after
it has locked them and before it applies anything:

| Mode | Who evaluates | When |
| --- | --- | --- |
| LOCAL (JDBC journal) | `JdbcQuantumJournalStore`, through `AmountResolver` | after its sorted select-for-update, same transaction |
| QService | the service, through the same `AmountResolver` | after it excluded every other writer of the positions (see below) |

`AmountResolver`, `AmountExpr` and the prefab runtime live in one small dependency-free module,
`amount-expr` (`com.servpp:amount-expr`). Basic's `appframe` and QService's `core` both depend on it; the module
depends on neither, so there is no cycle. Same library means same scale, rounding, division and rejection codes.
A parity test runs one scenario in both modes and compares results and rejection codes.

The client-side body still evaluates the expression once with the same library so the scenario sees a provisional
result; the store's evaluation is authoritative, and the quantum fields of the scenario participants are refreshed
from it after settlement.

## Syntax in SPP

`A -> B : expr`. `expr` is the existing business expression restricted to what the wire grammar below carries:

- arithmetic `+ - * / %` with exact decimals; a quotient that does not terminate is taken at decimal128, as in
  every S++ calculation; `x.roundHalfUp(places)`, `x.roundHalfEven(places)`, `x.roundDown(places)`, `x.roundUp(places)` (a division receiver is divided
  straight to the places), `x.floor`, `x.ceil`, `x.abs`, `min(x, y)`, `max(x, y)`;
- `^`, `e`, and the numeric properties `.abs`, `.sign`, `.ln` and `.clamp(lo, hi)`
  use the [SPP decimal math rules](tutorial/spp-tutorial.md#numeric-operators-and-properties);
- comparison `< <= > >= == !=`, `&& || !`, conditional `c ? x : y`;
- references to quantum fields of positions that take part in the same entanglement (the other endpoint, or any
  participant the service conserves);
- request constants, parameters and contract values (anything that is not a quantum field). A maximal sub-expression
  without a quantum field is evaluated by the scenario and travels as a decimal parameter.

Anything else (strings, enums, objects, calls to calculate services, numeric adapters) is a compile error
`SPP_QUANTUM_AMOUNT_UNSUPPORTED` when the amount reads a quantum field. There is no silent client-side fallback.
A transfer whose amount reads no quantum field keeps today's lowering (a constant of the request).

**Snapshot rule.** Every amount expression of one command reads the balances the positions hold when the command
starts, whatever the statement order. An earlier transfer of the same call does not change what a later one reads.
(Chained dependent amounts are separate calls, hence separate commands.)

## Wire form

Command (`LogicalQuantumServiceCommand`, `LogicalEntanglementCommand`), field `transfers`, omitted when empty:

```json
"transfers": [{
  "from": {"namespace":"commerce","attributeId":"Account.balance","objectId":"A"},
  "to":   {"namespace":"commerce","attributeId":"Bank.balance","objectId":"B"},
  "expr": "($a * @rate)",
  "operands": {"a": {"namespace":"commerce","attributeId":"Account.balance","objectId":"A"}},
  "params": {"rate": "0.5"}
}]
```

- `mutations` carries the fixed legs. Every position named by a transfer (endpoints and operands) must appear in
  `mutations`, with delta `0` when it has no fixed leg: that supplies its definition. The service sums
  `fixed delta + evaluated amounts` per position, then runs the usual netting, bounds, conservation and idempotency.
  `atomicGroupShape` is `NETTED_GROUP` and ignored: the shape is derived after evaluation.
- `invocationBounds` keep their meaning, net per command, and apply to the position's resulting value.
- The expression text is the canonical form of `AmountExpr` (fully parenthesized). Limits: 2000 characters,
  256 nodes, depth 32, intermediates up to 100 digits, the amount up to 38 digits.
  The compiler encodes literal roots and numeric properties as internal calls such as
  `math_root($a, 12)` and `math_ln($a)`. Use matching compiler and evaluator versions.
- The reply of a command with `transfers` carries `appliedDeltas` next to `balances`: the net delta applied per
  touched position. The client needs them for its records, for the pre-settlement balance and to reverse the command
  (a reversal travels as fixed mutations with those deltas, which is exactly what the service stored).

## Evaluation semantics (`AmountResolver`)

1. Operands read the start-of-command balance; a position that does not exist is `QUANTUM_AMOUNT_OPERAND_MISSING`.
2. Exact decimal arithmetic. Division by zero, a result beyond the digit limits and `remainder` failures are
   `QUANTUM_AMOUNT_ARITHMETIC`. No floating point anywhere.
3. A negative amount is `QUANTUM_TRANSFER_INVALID_AMOUNT` (the code the client-side body always used); zero moves
   nothing. The amount is normalized (trailing zeros stripped).
4. An amount with more decimals than the positions' storage scale is `QUANTUM_AMOUNT_SCALE`: write the rounding
   explicitly. The scale is the PHY definition of the quantum (QService) or the journal's 12 (LOCAL JDBC).
5. `from == to` is `QUANTUM_SELF_TRANSFER`.
6. An unparsable or ill-typed expression is `QUANTUM_AMOUNT_EXPRESSION_INVALID`; a prefab call is refused with
   `QUANTUM_FUNCTION_UNKNOWN` (name never deployed) or `QUANTUM_FUNCTION_HASH_MISMATCH` (deployed under other hashes).
7. A rejection fails the whole command; nothing is applied. QService answers `BUSINESS_FAILED` with failure code
   `AMOUNT_REJECTED` and a message that starts with the stable code above; the client raises the same
   `QuantumAmountRejection(code)` as the LOCAL store.

## Capability

`SERVER_SIDE_AMOUNT`, advertised in `GET /capabilities`. A settlement service without it refuses a scenario that needs
it with `QUANTUM_SERVER_SIDE_AMOUNT_UNSUPPORTED` before any command is sent (like bounds without `INVOCATION_BOUNDS`).
The LOCAL JDBC journal advertises it. A client never sends `transfers` to a service that did not advertise it.

## QService: the locked step

QService applies a command as physical transfers of fixed amounts, replicated to the spaces. The amount is therefore
fixed at the service's logical boundary, under a **position gate**: a striped read/write lock keyed by physical
quantum id, held by the coordinator owner (single owner by lease).

- A command with `transfers` takes the write side of every position it names, in sorted order, then reads the
  committed balances, evaluates, builds the fixed command, executes it, and releases.
- Every other command (logical or physical) takes the read side of the positions it touches while it executes.

So no writer can change a position between the evaluation and the application, and writers that do not depend on
balances still run concurrently with each other. A retry of a request key whose identity is already registered
returns the stored result (balances, deltas) and is never re-evaluated. Evaluation inside the spaces' own quantum
locks (so replicas evaluate independently) is a later optimization; the semantics above do not depend on it.

## Transfers in a quantum update

Declare transfers in a `quantum update` and invoke it from a scenario transaction. An
`atomic calculate` containing a transfer fails compilation with
`QUANTUM_TRANSFER_IN_CALCULATE`. An endpoint can be a
scalar parameter, a member of a parameter collection, or a quantum field reached through an
association on either. The update settles its executed legs as one conserved group. A physical
position reached by several paths contributes its net change once, including when both sides of a
transfer resolve to the same position. A call-site bound applies to the net result. A loop that
executes no transfers can still return calculated ordinary facts.

The custom-services example generates and runs `distributeHolds` against JDBC with repeated
recipient identities, a self-transfer and a skipped collection member.

An update can also credit a quantum field on an entity it created with `new`. Pass the entity
to an APP `persist insert` in the same LOCAL transaction. When the insert assigns the durable key,
the JDBC repository creates the position at zero and binds the pending credit to that key. The row,
the initial position and the conserved transfer share one commit. A rejected transfer rolls all three
back. If a funded row never reaches an insert, the transaction fails with
`QUANTUM_CREATED_ROW_NOT_INSERTED`. This path uses a shared JDBC transaction for the repository and
quantum ledger.

The custom-services example `fundNewHold` uses an APP-assigned key and verifies both the committed
values and rollback when the payer bound fails.

## Prefab functions (complex rules)

Declare reusable amount expressions in SPP as prefab functions. The compiler verifies the body, and the
runtime evaluates the compiled artifact. QService needs the artifact deployed in its parallel space.

**Declaration (SPP business layer, top-level keyword `prefab`):**

```spp
prefab decimal(18,2) feeByTier(decimal amount, decimal rate, decimal minimum) {
    return max((amount * rate).roundHalfUp(2), minimum);
}
```

A service can use it in a transfer amount or to initialize a numeric local. A local initializer runs on
the application JVM against the same name and hash. The resulting value can be reused for a business
fact and a transfer amount.

```spp
decimal(18,2) fee = feeByTier(Ask.amount, Ask.rate, Ask.minimum);
```
Reference data (tier tables) is passed in as arguments; a prefab reads nothing else. `prefab` and `return` are
contextual words (they stay usable as names). A call needs at least one argument (the call syntax of the language).

**Compiler checks** (stable rule ids, each reported with `file:line:column`):

| Rule | Meaning |
|---|---|
| `SPP_PREFAB_IMPURE_REFERENCE` | the body reads anything but its parameters (a field, a constant, a local name, another prefab, itself, a foreign function) |
| `SPP_PREFAB_BODY_SHAPE` | the body is not exactly one `return` (empty, several statements, loops, local variables, assignments, `if`) |
| `SPP_PREFAB_PARAMETER_TYPE` | a parameter is not a numeric/decimal value type |
| `SPP_PREFAB_TYPE_MISMATCH` | the result type is not numeric, the returned expression is not numeric (comparison, string), a result scale is invalid, or a call passes a non-numeric argument |
| `SPP_PREFAB_DUPLICATE` | the name is declared twice, is an amount built-in, or a parameter name repeats |
| `SPP_PREFAB_MISUSED` | a call outside a local initializer or transfer amount, including conditions and checks |
| `SPP_PREFAB_UNKNOWN` | a transfer amount names a function that is neither an amount built-in nor a declared prefab |
| `SPP_PREFAB_ARGUMENTS` | the call passes a wrong number of arguments |

Arithmetic is exact decimal; there are no loops in v1 (a bounded `for` over a fixed-size array parameter is the planned
extension). The compiler lowers a call to `name#hash(...)` in the wire form, even when the amount reads no balance
(the store evaluates every prefab call).

**Artifact** (`<name>.prefab`): canonical text `spp-prefab/1 \n name \n version \n params \n canonical body`, content
hash = SHA-256 of that text (64 hex digits). Versions coexist; a call names one by hash.

The generator writes the verified artifacts as `META-INF/spp/[domains/<domain>/]prefabs/<name>.prefab` (canonical
text) and `prefabs.properties` (`prefab.N.name/hash/text`). The hash covers name, version, parameter names and body;
the declared types are checked by the compiler but are not part of the artifact (the wire carries no types), and the
declared result scale is not enforced at run time (the store scale rule applies: round explicitly).

**Deployment:** `spp-basic prefab deploy --url URL [--token-file FILE] [--insecure] [--source/--output/... as generate]`
compiles the sources, re-verifies each generated artifact (a tampered file is refused before anything is posted) and
posts `{name, version, parameters, body, hash}` to QService `POST /prefab`; the service re-parses and re-verifies it
(never trusts the compiler), recomputes the hash and registers it. The same hash is idempotent (200); a declared hash
that is not the content hash is 409, an invalid artifact 400; any non-200 fails the command with a per-artifact report.
https is required unless `--insecure` (development, excludes a token). LOCAL registers the artifacts in-process at
startup from `prefabs.properties` of the generated application (`QuantumPrefabs`; a hash that does not match the text
fails the startup). Both modes refuse a command naming an unknown function or a mismatched hash
(`QUANTUM_FUNCTION_UNKNOWN`, `QUANTUM_FUNCTION_HASH_MISMATCH`).

## Limits and non-goals

- A fact the scenario derives from the amount (a receipt line) is derived from the provisional evaluation. Persist
  amounts as quantum movements, or read the settled value after the call; a settled-amount readback is future work.
- The snapshot rule is a change for statements that used to chain through updated balances in one body.
- No physical-level evaluation inside each replica's lock, no two-phase variant.

## Status

Implemented: the grammar and evaluator (`amount-expr`), the lowering of `A -> B : expr` when the amount reads a quantum
field, the LOCAL JDBC evaluation, the QService evaluation under the position gate, the capability and its refusal,
the stable codes, `appliedDeltas`, prefab artifacts (hash, registry, deploy by `POST /prefab`, call by `name#hash`,
refusal when unknown or mismatched), the SPP `prefab` declaration with its compiler checks and rule ids, artifact files
in the generated resources, LOCAL registration at startup, and `spp-basic prefab deploy`.

Tests: `PrefabDeclarationTest` (lang: lowering, hash stability, every compile error), `ServerSideAmountTest`
(fee tier with a minimum gives the same result in LOCAL and QService mode; unknown and mismatched hashes refused in
both; startup registration refuses a forged hash), `PrefabDeployCliTest` (deploy twice is idempotent, a new body is a
new version, tampered file, 409/400 from the service, token and https rules, unreachable service).

Not yet: bounded loops in prefab bodies, a parameterless prefab call (the call syntax needs one argument), durable
(file-mode) storage of deployed prefabs in QService, types in the artifact hash (needs a wire change), evaluation in
each replica's own quantum lock, and a settled-amount readback for the scenario. A call of an invalid prefab also
yields a `SPP_QUANTUM_AMOUNT_UNSUPPORTED` follow-up error; impure-reference errors point at the `return` statement.

## Decisions (maintainer, 2026-12-02)

- Snapshot rule, provisional derived facts, and the QService position gate (sections above): accepted as written.
- Prefab functions: **not in the APP layer**. Maintainer: "A2 预制函数不要放在APP层，APP层不承载业务逻辑" (prefab functions must not live in the APP layer; APP carries no business logic). They are declared in the SPP business layer as pure calculation functions (same purity rules: parameters only, exact decimal, no I/O, no loops in v1, no recursion). The compiler verifies them and builds the hashed artifact; APP/PHY only register and transport the artifact to QService. The proposed APP `prefab` declaration above is withdrawn; the SPP declaration form is next work.
- Prefab declaration syntax (maintainer, 2026-12-02, option 1): a top-level SPP keyword `prefab` in function form,
  `prefab decimal(18,2) feeByTier(decimal amount, decimal rate, decimal minimum) { return max((amount * rate).roundHalfUp(2), minimum); }`.
  Value parameters and a declared result type; the body is one `return` of an amount-grammar expression; usable only in
  transfer amount expressions. Distinct from `atomic calculate` services (participants, field updates, control flow).
