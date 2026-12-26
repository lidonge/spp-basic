# QUANTUM_AMOUNT_READS_POSITION (error)

A quantum update reads a quantum value in an amount or a condition (an error by default): a balance it also
transfers, or a position it does not transfer.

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

Reading a position the update does **not** transfer is the same error. That position is neither locked nor sent with
the command, so the value was read before the transaction and can be stale when the transfers commit:

```spp
quantum update pay(Wallet, Sink, Charge) {
    if (charge.due >= 5) { wallet.cash -> sink.cash : 5; }   // error: charge.due is not transferred here
}
```

If another command lowers `charge.due` to 2 after the scenario read it, this update still moves 5. The rule covers
transfer amounts, if and loop conditions, the collection of a for-each or a pick, pick keys, and the block-local
variables that carry such a read; it follows aliases (`Hold k = slip.hold; k.reserved`), pick and for-each elements,
role paths (`o.pay.cash`) and aggregates (`accounts.cash.sum`), and a fact the update itself writes from such a read
(`ask.x = charge.due; ... : ask.x`). Choosing a transfer endpoint by a quantum value is the same read: a local picked by
a filter on a quantum field (`Hold h = account.holds[reserved > 0].first; h.reserved -> account.free : 1;`) decides
which position moves from a value read before the transaction, like a for-each over the same filter. Fix: decide before `transaction {` and pass the
decision in (a calculate the scenario runs first writes a fact), or, if the limit must hold at commit, make the position
part of this update's transfers and state the limit as `bounds` on the call or as `check(...)` on that position.

The same rule applies to filters on a collection chosen with `? :` or on the result of another filter.
For example, `(primary ? holds : spare)[reserved > 0].first` chooses a row by its quantum field.
If the checker cannot determine the element type and resolve a name in the filter, use a direct collection
path or assign the collection to a typed local before filtering.

A fact can also carry the choice of endpoint. Writing the selected row to `slip.hold` and transferring from
`slip.hold.reserved` still uses that choice. A local alias refers to the same facts as the original object.
After `Slip s = slip; s.total = charge.due;`, using `slip.total` as an amount reads the value of `charge.due`.

`check(...)` runs after the transfers under the lock, so a check that reads the positions the update transfers is
allowed (`check(wallet.cash >= 0)`); a check that reads a position the update does not transfer is this error too.

Reading parameters, request and contract facts, plain (non-quantum) fields and collection members such as `length`,
`exists` and `empty` is fine.

There is no exception: APP push group members are checked too. The only fix is to compute the value before
`transaction {`. In a push group the round computes inside QService: declare the calculate a member and schedule it
before the quantum update that moves the positions (the OPEX v0.11 matcher):

```app
push group OrderBook services recordBuy, recordSell, matchBooks, settleBooks, closeOrders, cancelOrder;
schedule matchBooks(config, market, report) after recordBuy, recordSell;
schedule settleBooks(market, report) after matchBooks;
schedule closeOrders(market) after settleBooks;
```

A calculate member runs only as such a scheduled step (`PUSH_GROUP_SERVICE` otherwise); a scheduled step runs in the
command of the member that schedules it, so a scenario cannot call it. `-Dspp.rule.QUANTUM_AMOUNT_READS_POSITION=warning` turns the error into a warning while a corpus is migrated; the code then
keeps its earlier behaviour (a read of an untransferred position sees the value read before the transaction). The flag
does not apply to an amount that reads a position the update does not transfer when the generator has no code shape for
that update: such a program never compiled, so it stays an error ("the migration flag does not apply").
