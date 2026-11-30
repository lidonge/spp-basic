# QUANTUM_BOUND_REJECTED

## Rule

A quantum position left its declared bounds. Bounds are checked once per command, on the net resulting value of each position (together with the attribute's own bounds), in LOCAL and QService alike. A later leg can repay a position an earlier leg took below its minimum; only a final value outside its interval is rejected. The whole transaction rolls back and no leg is booked.

## Example

```spp
quantum update move(Slip slip, Giving[] givings, Receiving[] receivings) {
    for (SlipLine line : slip.lines) {
        for (Giving source : givings) {
            for (Receiving target : receivings) {
                if (source.kind == line.kind && target.kind == line.kind) {
                    source.pieces -> target.pieces : line.units;
                }
            }
        }
    }
}
Scenario serial transfer(Slip slip, Giving[] givings, Receiving[] receivings) {
    transaction {
        move(slip, givings, receivings) bounds { givings.pieces: [0, null]; };
    }
}
```

The bound names the scenario argument of the collection and applies to every member. A slip that would leave one giver below zero in total rejects the slip, and every leg is rolled back. A position that several legs touch is checked once, on its net value.
