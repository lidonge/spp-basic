# QUANTUM_AMOUNT_READS_POSITION (error)

A quantum update reads a balance it also transfers (A-536, error since A-546).

Inside a quantum update, amounts are parameters or precomputed results only. A quantum group is one transaction and
its transfers are unordered; every read sees the snapshot taken when the update starts. Reading a balance that the same
update transfers is ambiguous:

```spp
a -> b : a / 2;
a -> c : a / 2;
```

Read as a snapshot, c receives half of the original `a`. Read sequentially, c receives a quarter. Both readings are
plausible, so S++ rejects the code and the developer states the intended amounts, computed before `transaction {`:

```spp
rest = a;  toB = rest / 2;  rest -= toB;  toC = rest / 2;   // before transaction {
a -> b : toB;
a -> c : toC;
```

The check follows block-local variables. A local assigned from a read of a transferred position is tainted, and using
it in a transfer amount or in an if/loop condition is the same error. Conditions that read a transferred position
directly are errors too.

```spp
quantum update releaseAll(Order) {
    rest.hold -> rest.pay.balance : rest.hold;            // error: the amount reads rest.hold
    decimal x = rest.hold;                                // x is tainted
    if (x > 0) { ... }                                    // error: the condition uses a tainted local
}
```

Fix: compute the value before `transaction {` (a calculate the scenario runs first) and pass it in, or compute the
amount from facts:

```spp
quantum update releaseAll(Order) {
    rest.hold -> rest.pay.balance : rest.left * rest.unit; // a resting order holds left * unit
}
```

Reading a position the update does not transfer, or reading parameters, is fine.

There is no exception: APP push group members are checked too. The only fix is to compute the value before
`transaction {`. In a push group the round computes inside QService: declare the calculate a member and schedule it
before the quantum update that moves the positions (the OPEX v0.11 matcher, A-536):

```app
push group OrderBook services recordBuy, recordSell, matchBooks, settleBooks, closeOrders, cancelOrder;
schedule matchBooks(config, market, report) after recordBuy, recordSell;
schedule settleBooks(market, report) after matchBooks;
schedule closeOrders(market) after settleBooks;
```

A calculate member runs only as such a scheduled step (`PUSH_GROUP_SERVICE` otherwise); a scheduled step runs in the
command of the member that schedules it, so a scenario cannot call it. `-Dspp.rule.QUANTUM_AMOUNT_READS_POSITION=warning` turns the error into a warning while a corpus is migrated.
