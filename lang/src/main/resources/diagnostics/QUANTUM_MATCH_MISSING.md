# QUANTUM_MATCH_MISSING

## Rule

Inside a quantum update a `pick` found no element for its key values (or `pick first` / `pick last` found none). A transfer never silently skips a line, so the transaction rolls back and no leg is booked.

## Example

```spp
quantum update move(Slip slip, Slot[] slots) {
    for (Line line : slip.lines) {
        Slot source = pick slots by owner = slip.giver and kind = line.kind;
        Slot target = pick slots by owner = slip.taker and kind = line.kind;
        source.pieces -> target.pieces : line.units;
    }
}
```

A line whose kind has no position in `slots` rejects the slip. The scenario that hydrates `slots` must key every kind the slip names. Elements that no line picks are still locked with the others, in the one sorted order of the transaction.
