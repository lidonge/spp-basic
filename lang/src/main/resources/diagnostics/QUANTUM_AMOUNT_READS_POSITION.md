# QUANTUM_AMOUNT_READS_POSITION (warning)

A transfer amount reads a position that the same quantum update also transfers (A-536).

Quantum transfers may run in any order, and every read in a quantum update sees the snapshot taken when it starts.
Deciding an amount from a balance inside the update is therefore the wrong shape: S++ computes first, then runs the
transaction.

```spp
quantum update releaseAll(Order) {
    rest.hold -> rest.pay.balance : rest.hold;            // warning: the amount reads rest.hold
}
```

Compute the amount from facts, or in a calculate before the transaction:

```spp
quantum update releaseAll(Order) {
    rest.hold -> rest.pay.balance : rest.left * rest.unit; // a resting order holds left * unit
}
```

The warning does not change the generated code. Block-local variables are not positions and never trigger it.
