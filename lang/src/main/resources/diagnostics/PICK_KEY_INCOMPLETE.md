# PICK_KEY_INCOMPLETE

## Rule

A `pick` whose element is a quantum transfer endpoint must key every field that identifies one position, so a key can never stand for several positions. The fields come from the position identity (the table primary key, or the play key of a role). A field need not be keyed when every element of the collection already shares it: the query that hydrates the collection is keyed by it through a scalar argument in the APP repository declaration (`repository held where (owner == key.owner) findHeld;` with `findHeld(Slot key, Slot[] held)`), in every scenario that calls the service. The compiler lists the fields that are neither keyed nor fixed; when it cannot see how the collection is found, they must be keyed.

## Example

With `primarykey(Slot.owner, Slot.kind)`:

```spp
quantum update move(Slip slip, Slot[] slots) {
    for (Line line : slip.lines) {
        Slot source = pick slots by owner = slip.giver;      // kind is not keyed: PICK_KEY_INCOMPLETE
        Slot target = pick slots by owner = slip.taker and kind = line.kind;
        source.pieces -> target.pieces : line.units;
    }
}
```

Add the missing field to the key, or let the hydrating query fix it: if the collection is found by a query keyed by `owner` through a scalar key participant, `pick slots by kind = line.kind` is complete. An equality bound by a scalar parameter fixes the field across the selected rows. Range and membership predicates can return multiple values for a field. A pick that only reads facts is not checked, and `pick first` or `pick last` keeps its meaning wherever the key does not need to be complete.
