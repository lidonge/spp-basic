# SPP_SCENARIO_LOOP_BODY

## Rule

The body of a scenario loop holds only atomic calls (with or without a guard body), `identify(...)`, and `if` / `else`
of those. A `transaction`, `try`, `serial`, `parallel`, a nested `for`, or a call with a result target inside the body
is an error.

- The body reads or checks something. A loop of only writes or only calculations is an error: per-item writes are an
  array update, per-item computation is a loop in a calculate.
- `identify(x)` of the loop variable is an error: an element of the collection is always present. Identify what the
  loop read for it, or check one of its fields.

### v1 limits

- A loop runs in a LOCAL, XA or AT transaction, or outside a transaction. A loop in a SAGA or TCC transaction, or in a
  transaction whose updates mix modes, is an error.
- A member of a push group is never called inside a loop (`PUSH_GROUP_SERVICE`): a group member runs once per command.

## Review rationale

The loop repeats one business step per item. A transaction belongs around the loop (all items commit or roll
back together) or before or after it, never inside it. If the transaction were inside, each item would commit on its
own and a later failure would leave a half-done batch. When a check fails or a call fails, the whole loop stops, the
same as in a scenario without a loop. Inside `serial { }` the check ends the enclosing serial block.

A loop that neither reads nor checks has no step that decides whether the next one happens. The same work already has
one way to be written: an array update for the writes, a calculate loop for the computation.

## Examples

### Wrong

```spp
Scenario apply(Batch, Cursor, Account) {
    for (line : batch.lines, max 20) {
        transaction { findAccount by line; checkActive; countUse; updateAccount; }
    }
}
```

```spp
Scenario countAll(Batch) {
    for (line : batch.lines, max 20) { tally(line, batch); }
}
```

### Right

```spp
atomic calculate countAll(Batch) { for (Line line : batch.lines) { batch.visited = batch.visited + 1; } }

Scenario apply(Batch, Cursor, Account) {
    transaction {
        for (line : batch.lines, max 20) {
            noteEnd(line, cursor);
            if (!cursor.ended) { findAccount by line; identify(account); checkActive; countUse; updateAccount; }
        }
    }
}
```
