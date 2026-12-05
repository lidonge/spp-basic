# QUANTUM_TRANSFER_IN_CALCULATE

A transfer changes conserved balances. Declare it in a `quantum update` and call
that service from the scenario transaction. Put debit bounds on the call. Keep
ordinary calculations in an `atomic calculate`.

```spp
Role Payer { quantum decimal balance; }
Role Recipient { quantum decimal balance; }

quantum update settle(Payer, Recipient) {
    payer.balance -> recipient.balance : 5;
}

Scenario serial pay(Payer, Recipient) {
    transaction {
        settle(payer, recipient) bounds { payer.balance: [0, null]; };
    }
}
```
