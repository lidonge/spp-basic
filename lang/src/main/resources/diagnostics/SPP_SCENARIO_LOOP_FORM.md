# SPP_SCENARIO_LOOP_FORM

## Rule

A scenario loop has one form: `for (x : items, max N) { ... }`.

- The loop variable has no type. Its type is the element type of `items`.
- `items` names a one-dimensional participant collection: a `T[]` scenario parameter or an array field such as
  `batch.lines`. Filtering, projection or indexing belongs in a calculate before the loop.
- The loop variable must not reuse the name of a participant already in scope (a scenario parameter or the variable
  of an enclosing loop).
- A loop is sequential. It cannot stand directly in `parallel { }`.

## Review rationale

With one form, every scenario loop reads the same way. The element type comes from the header, so it cannot disagree
with the collection. The loop variable is a participant inside the body: calls take it like any other participant
(`checkLine(line)`, `findAccount by line`).

## Examples

### Wrong

```spp
Scenario review(Batch, Cursor, Account) {
    for (Line line : batch.lines, max 20) { findAccount by line; checkActive; }
}
```

### Right

```spp
Scenario review(Batch, Cursor, Account) {
    for (line : batch.lines, max 20) { noteEnd(line, cursor); if (!cursor.ended) { findAccount by line; checkActive; } }
}
```
