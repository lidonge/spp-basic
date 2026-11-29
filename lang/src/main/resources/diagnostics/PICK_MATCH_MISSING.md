# PICK_MATCH_MISSING

## Rule

A default `pick` found no element of the collection carrying all the key values, so the transaction rolls back. A key value that is null matches nothing.

## Example

```spp
calculate mark(Slip slip, Slot[] slots) {
    for (Line line : slip.lines) {
        Slot held = pick slots by owner = slip.giver and kind = line.kind;
        held.rank = 1;
    }
}
```

When a line names a kind that `slots` does not hold, the service fails with `PICK_MATCH_MISSING` and the message names the collection and the key values. Use `pick first` or `pick last` when no match is a normal outcome: the local is then null and the service tests it. Inside a quantum update the same condition is `QUANTUM_MATCH_MISSING`.
