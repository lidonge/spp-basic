# SPP_QUANTUM_LOOP_ENDPOINT

## Rule

A quantum transfer names a local value as an endpoint. The compiler must know which positions the transaction locks before the body runs, so an endpoint is a participant parameter, or the element of a for-each over a participant collection parameter.

## Example

The transfer below moves pieces between two positions of the same collection. Every position the loop can reach belongs to `slots`, which the scenario hydrates and the transaction locks up front.

```spp
quantum update move(Slip slip, Slot[] slots) {
    for (Slot source : slots) {
        for (Slot target : slots) {
            if (source.owner == slip.giver && target.owner == slip.taker) {
                source.pieces -> target.pieces : slip.units;
            }
        }
    }
}
```

These forms are rejected, because the endpoint is chosen while the body runs.

```spp
quantum update bad(Slip slip, Slot[] slots) {
    for (Slot source : slots) {
        Slot target = source;                      // a local copy is not a locked position
        source.pieces -> target.pieces : slip.units;
    }
}
```

Choose the positions in the scenario instead. Read them with a plural find (or key them in a calculation and find them), pass the collections to the quantum update, and select the pair inside the loop with an `if` over their facts. Two role collections of one player work the same way: `for (Giving source : givings) { for (Receiving target : receivings) { ... } }`. A for-each over a collection that is a fact of another participant (`slip.lines`) or over a local collection does not name locked positions either; pass the collection of positions as a parameter. A query inside the loop is refused earlier by `data-access`.
