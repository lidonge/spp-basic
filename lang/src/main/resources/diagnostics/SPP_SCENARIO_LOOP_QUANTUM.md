# SPP_SCENARIO_LOOP_QUANTUM

## Rule

A quantum update cannot run inside a scenario loop. A loop also cannot sit in a transaction that holds a quantum
update (a nested `REQUIRES_NEW` transaction is its own boundary and does not count).

## Review rationale

A quantum transaction holds only transfers and their final record. Reads, checks and calculations come
before it. Repeating transfers item by item would make the transaction longer and the number of transfers depend on
the request. Several transfers in one transaction are written as several transfers (`a -> b : x; c -> d : y;`). A
variable set of movements is an array update over a collection prepared by a calculate.

## Examples

### Wrong

```spp
Scenario pay(Batch, Account) {
    transaction { for (line : batch.lines, max 20) { findAccount by line; move; } }
}
```

### Right

```spp
Scenario pay(Batch, Legs) {
    planLegs(batch, legs);
    transaction { moveAll; }
}
```
