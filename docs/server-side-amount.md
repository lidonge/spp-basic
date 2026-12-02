# Server-side evaluation of a balance-dependent transfer amount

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

## Syntax in SPP (unchanged)

`A -> B : expr`. `expr` is the existing business expression restricted to what the wire grammar below carries:

- arithmetic `+ - * / %` with exact decimals; a quotient that does not terminate is taken at decimal128, as in
  every S++ calculation; `roundHalfUp|roundHalfEven|roundDown|roundUp(x, places)` (a division argument is divided
  straight to the places), `floor(x)`, `ceil(x)`, `abs(x)`, `min(x, y)`, `max(x, y)`;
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
- The reply of a command with `transfers` carries `appliedDeltas` next to `balances`: the net delta applied per
  touched position. The client needs them for its records, for the pre-settlement balance and to reverse the command
  (a reversal travels as fixed mutations with those deltas, which is exactly what the service stored).

## Evaluation semantics (`AmountResolver`)

1. Operands read the start-of-command balance; a position that does not exist is `QUANTUM_AMOUNT_OPERAND_MISSING`.
2. Exact `BigDecimal`. Division by zero, a result beyond the digit limits and `remainder` failures are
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

## Prefab functions (complex rules)

Rules that do not fit a small expression (fee tiers, cap tables) are written once in the APP layer as prefab
functions, verified by the compiler and deployed in advance to the QService parallel space, where they run as local
calculation functions.

**Declaration (proposal, APP layer):**

```spp
prefab fee_by_tier(decimal amount, decimal rate, decimal minimum) : decimal(18,2) {
    return max(roundHalfUp(amount * rate, 2), minimum);
}
```

A scenario uses it in an amount: `acct.balance -> bank.balance : fee_by_tier(acct.balance, req.rate, contract.minFee)`.
Reference data (tier tables) is passed in as parameters by the scenario; a prefab reads nothing else.

**Compiler checks:** the body uses only its parameters and the amount grammar (so it is pure, deterministic, free of
I/O, DB and external calls); arithmetic is exact decimal; there are no loops in v1 (bounded `for` over a fixed-size
array parameter is the planned extension, with a static trip count); parameter and result types are declared;
no recursion and no calls to other prefabs. The compiler embeds `name#hash` in the lowered expression.

**Artifact** (`<name>.prefab`): canonical text `spp-prefab/1 \n name \n version \n params \n canonical body`, content
hash = SHA-256 of that text (64 hex digits). Versions coexist; a call names one by hash.

**Deployment:** `spp-basic prefab deploy` (planned) sends the artifact to QService `PUT /prefab`; the service re-parses
and re-verifies it (never trusts the compiler), recomputes the hash and registers it; the same hash is idempotent.
LOCAL registers the artifacts in-process from the generated application. QService refuses a command naming an
unknown function or a mismatched hash.

## Limits and non-goals

- A fact the scenario derives from the amount (a receipt line) is derived from the provisional evaluation. Persist
  amounts as quantum movements, or read the settled value after the call; a settled-amount readback is future work.
- The snapshot rule is a change for statements that used to chain through updated balances in one body.
- No physical-level evaluation inside each replica's lock, no two-phase variant.

## Status

Implemented: the grammar and evaluator (`amount-expr`), the lowering of `A -> B : expr` when the amount reads a quantum
field, the LOCAL JDBC evaluation, the QService evaluation under the position gate, the capability and its refusal,
the stable codes, `appliedDeltas`, prefab artifacts (declaration as data, hash, registry, deploy by `POST /prefab`,
call by `name#hash`, refusal when unknown or mismatched).

Not yet: the APP `prefab` declaration syntax and its compiler checks (the artifact is built from the expression
grammar by `PrefabArtifact.of`), bounded loops in prefab bodies, the `spp-basic prefab deploy` command, durable
(file-mode) storage of deployed prefabs, LOCAL registration of prefabs from the generated application, evaluation in
each replica's own quantum lock, and a settled-amount readback for the scenario.

## Decisions (maintainer, 2026-12-02)

- Snapshot rule, provisional derived facts, and the QService position gate (sections above): accepted as written.
- Prefab functions: **not in the APP layer**. Maintainer: "A2 预制函数不要放在APP层，APP层不承载业务逻辑" (prefab functions must not live in the APP layer; APP carries no business logic). They are declared in the SPP business layer as pure calculation functions (same purity rules: parameters only, exact decimal, no I/O, no loops in v1, no recursion). The compiler verifies them and builds the hashed artifact; APP/PHY only register and transport the artifact to QService. The proposed APP `prefab` declaration above is withdrawn; the SPP declaration form is next work.
- Prefab declaration syntax (maintainer, 2026-12-02, option 1): a top-level SPP keyword `prefab` in function form,
  `prefab decimal(18,2) feeByTier(decimal amount, decimal rate, decimal minimum) { return max(roundHalfUp(amount * rate, 2), minimum); }`.
  Value parameters and a declared result type; the body is one `return` of an amount-grammar expression; usable only in
  transfer amount expressions. Distinct from `atomic calculate` services (participants, field updates, control flow).
