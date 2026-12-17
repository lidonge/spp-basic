# QUANTUM_UPDATE_STATEMENT

## Rule

A `quantum update` moves quantities and nothing else (decision A-534). Its body may hold only:

- transfers `a -> b : amount`;
- the control flow that selects them: for-each, `if`/`else`, `switch`, `break`, `continue`, and `.one`/`.first`/`.last` picks;
- block-local variables (counters, remainders, amounts), which read their own running value;
- `new` rows that are themselves transfer endpoints, with the facts that initialise the row and the `+=` that attaches it.

Every other statement is this error: a write to a fact of a request, report or entity (`report.done = true;`,
`order.left -= q;`), a line appended to a report (`report.fills += {...};`), a `new` row that no transfer reaches,
or a service call.

Every read inside the update sees the snapshot taken when the update started: an earlier transfer of the same
update does not change what a later condition, local or amount reads. Only block-local variables read their running
value.

## Example

```spp
quantum update release(Cmd, Order, Report) {
    report.reduced = min(rest.left, cmd.size);          // QUANTUM_UPDATE_STATEMENT
    rest.hold -> rest.pay.balance : report.reduced * rest.unit;
    rest.left -= report.reduced;                        // QUANTUM_UPDATE_STATEMENT
}
```

Compute the facts in a calculate that the scenario calls before the transaction, keep only the transfer in the
update, and write the results afterwards:

```spp
atomic calculate planRelease(Cmd, Order, Report) {
    report.reduced = min(rest.left, cmd.size);
    rest.left -= report.reduced;
}
quantum update release(Order, Report) {
    rest.hold -> rest.pay.balance : report.reduced * rest.unit;
}
```

Until every program in the corpus is migrated the rule is reported as a migration warning, and such a body keeps
the legacy running reads (every read sees the snapshot only once the body holds transfers only).
`-Dspp.rule.QUANTUM_UPDATE_STATEMENT=error` makes it a compile error. Members of an APP `push group` (the
QService-hosted matcher round) stay a warning in both modes until that matcher is migrated.
