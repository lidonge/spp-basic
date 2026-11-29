# QUANTUM_BOUND_REJECTED

## Rule

A quantum position left its declared bounds. In a for-each each leg is checked as soon as it is applied, so a later leg cannot repay a position an earlier leg took below its minimum. The whole transaction rolls back and no leg is booked.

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

The bound names the scenario argument of the collection and applies to every member. A leg that would leave one giver below zero rejects the slip, and the earlier legs are rolled back. A position that several legs touch is checked after each of them.
