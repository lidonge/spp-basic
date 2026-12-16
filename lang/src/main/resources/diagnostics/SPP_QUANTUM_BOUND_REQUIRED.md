# SPP_QUANTUM_BOUND_REQUIRED

## Rule

A quantum update call may debit a position, the source endpoint of a `->` transfer (including the elements of a for-each over a collection parameter, an element chosen by a pick such as `slots[code == k].one`, and a graph path such as `desk.slot.pieces`, which is bounded by that same path). The scenario must say what limit applies to that position in this transaction, so the call needs an explicit entry in its `bounds { ... }` block for every debited parameter attribute. A limit is never attached to the account: it belongs to the business transaction and is read from the customer contract in the scenario. Credit-only positions need no entry.

When a debit has no limit, write it explicitly as `[null, null]`. A missing entry is a compile error.

## Example

```spp
quantum update move(Slip, Giving[], Receiving[]) {
    for (Giving source : givings) {
        for (Receiving target : receivings) {
            source.pieces -> target.pieces : slip.units;
        }
    }
}
Scenario transfer(Slip, Giving[], Receiving[]) {
    transaction {
        move(slip, givings, receivings) bounds { givings.pieces: [0, null]; };
    }
}
```

`givings.pieces` is debited, so it is bounded; `receivings.pieces` is only credited and needs no entry. Bounds are named by the scenario argument passed to the debited parameter. The same call with `[null, null]` states that the debit is unlimited.
