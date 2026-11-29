# SPP_ORDER_SINGLE_PER_TRANSACTION

## Rule

One order is one transaction: the order id is the id of the source transaction, and the idempotency key of the engine command is derived from it. A `transaction` block may therefore contain at most one call of a `quantum order` service. Ordinary transfers may share the transaction. Place a second order from a second scenario.

## Example

```spp
Scenario serial placeOrder(OrderRequest, Market, TraderContract, PayPosition, ReceivePosition, OrderTicket) {
    transaction {
        placeLimit(request, market, contract, pay, receive, ticket) bounds { pay.balance: [null, null]; };
        // a second placeLimit or placeMarket call here is rejected
    }
}
```
