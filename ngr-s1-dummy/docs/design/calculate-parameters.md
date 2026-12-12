# N1: calculate with value parameters and a return value (design note, for review)

Status: design only, nothing implemented. Owner item N1 of the A-369 syntax consolidation. Needed by recursion (N2) and by
the Kill Bill / Formance / Fineract demos (about 4 to 15 lines each of duplicated arithmetic).

## What is missing today

A `calculate` takes participants only (`atomic calculate fee(Account a, FeeAgreement f)`); it communicates by writing
facts of those participants. Three gaps showed up in the OSS demos:

1. A calculate cannot take a value (a `decimal`, an enum, one element of a collection) or return one.
2. A calculate cannot be called with one element of a collection; the caller must copy it into a participant first.
3. A prefab call is only allowed as a local initializer.

## Proposal

```
atomic calculate prorate(decimal amount, int days, int period) : decimal(15,2) {
    return (amount * days / period).roundHalfUp(2);
}
atomic calculate settle(Invoice invoice) {
    invoice.due = prorate(invoice.amount, invoice.days, 30);
}
```

* Parameters may be scalar types (`decimal`, `int`, `long`, `boolean`, `String`, `Date`, an enum) or one participant
  element. A return type after `:` makes the calculate usable as an expression; one `return` expression, no side effects
  on anything except its participant parameters (as today).
* Calls: calculate-to-calculate only (the front-end-only scenario rule is unchanged). The call is an expression anywhere a
  numeric/text expression is allowed, not only a local initializer.
* Purity: a calculate with a return type and no participant parameters is a pure function; the compiler marks it so and
  may inline it. A calculate that writes participant facts stays a statement-style calculate; it cannot also return.
* Recursion (N2) is deferred: the call graph must stay acyclic until a termination rule is agreed.
* Participant element argument: `settle(lines[n == 1].one)` passes the element (alias, as a pick local does today). No
  need to list every participant of the loop element.

## Compiler impact

Grammar: `calculationDeclaration` gains parameter types and `: returnType`; `return expr;` statement in calculate bodies.
Validator: type-check arguments, acyclic call graph, pure-function rule. Emitters: Java/Spring/TS/hosted push render a
static method; the numeric renderer already renders prefabs as static methods, so the prefab path is the template.
Estimated effort: the largest single item of the consolidation; start after the migrations are merged.

## Open questions for the lead

1. Is a returned participant element allowed, or scalars only (recommended: scalars only at first)?
2. May a pure calculate be used inside a quantum amount expression (recommended: yes, it is still a calculate)?
3. Should prefabs be rewritten as sugar for this (recommended: yes, one mechanism).
