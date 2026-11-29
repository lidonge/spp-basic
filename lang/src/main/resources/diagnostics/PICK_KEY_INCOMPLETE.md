# PICK_KEY_INCOMPLETE

## Rule

A `pick` whose element is a quantum transfer endpoint must key every field that identifies one position, so a key can never stand for several positions. The fields come from the position identity (the table primary key, or the play key of a role). The compiler lists the fields the pick leaves out.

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

Add the missing field to the key. A pick that only reads facts is not checked, and `pick first` or `pick last` keeps its meaning wherever the key does not need to be complete.
