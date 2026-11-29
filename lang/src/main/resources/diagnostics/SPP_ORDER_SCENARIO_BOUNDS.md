# SPP_ORDER_SCENARIO_BOUNDS

## Rule

The pay endpoint of an order is a debited position, so the scenario call site must bound it, like any debited position of a quantum update (`SPP_QUANTUM_BOUND_REQUIRED` is the same rule for transfers). The bound is a fact of the business transaction, normally the negative credit line of the customer contract. No limit is written `[null, null]`. The receive endpoint is only credited and needs no bound; a cancel has no endpoints and needs none.

## Example

```spp
Scenario serial placeOrder(OrderRequest, Market, TraderContract, PayPosition, ReceivePosition, OrderTicket) {
    transaction {
        placeLimit(request, market, contract, pay, receive, ticket) bounds { pay.balance: [-contract.creditLine, null]; };
    }
}
```

The bound limits the worst-case debit of the order: after the debit the balance may not fall below the minimum.
