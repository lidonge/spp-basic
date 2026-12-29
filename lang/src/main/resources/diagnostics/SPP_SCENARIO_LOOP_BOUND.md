# SPP_SCENARIO_LOOP_BOUND

## Rule

A scenario loop `for (x : items, max N) { ... }` needs a constant bound: an integer literal or a `const int` of at
least 1. A missing bound, zero, a negative number or a non-constant name is an error. At run time a collection longer
than the bound refuses the request (`SCENARIO_LOOP_BOUND_EXCEEDED`).

## Review rationale

A scenario loop orchestrates atomic calls, so every item costs at least one call. The bound tells the reader, the
compiler and the platform the most work one request can cause. A collection longer than `N` is never cut short: when the loop
starts with more than `N` elements, the whole request is refused with `SCENARIO_LOOP_BOUND_EXCEEDED` before the first
item runs. The refusal is not a business failure: inside `transaction { }` nothing is written, and no `serial { }`
block, guard body, `if` or `fail(...) { }` handler around the loop takes it over (the handler does not run). A loop
inside a `fail(...) { }` handler that exceeds its bound refuses the request with `SCENARIO_LOOP_BOUND_EXCEEDED` too,
not with the code of the transaction that failed.

## Examples

### Wrong

```spp
Scenario review(Batch, Cursor, Account) {
    for (line : batch.lines) { noteEnd(line, cursor); if (!cursor.ended) { findAccount by line; checkActive; } }
}
```

### Right

```spp
const int MAXIMUM_LINES = 20;
Scenario review(Batch, Cursor, Account) {
    for (line : batch.lines, max MAXIMUM_LINES) { noteEnd(line, cursor); if (!cursor.ended) { findAccount by line; checkActive; } }
}
```
