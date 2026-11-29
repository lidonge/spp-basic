# SPP_ORDER_CLAUSE_EXCLUSIVE

## Rule

A `market` order must write at least one of `quantity` and `budget`. A service may write both, so that one service serves a buy by amount and a trade by quantity without a branch in the scenario; the order engine requires exactly one of them to have a value at run time and refuses the order with `ORDER_SIZE_EXCLUSIVE` otherwise. Writing neither is a compile error because no value could ever make the order valid.

## Example

```spp
quantum order placeMarket(OrderRequest, Market, TraderContract, PayPosition, ReceivePosition, OrderTicket) {
    pay.balance => receive.balance on market market {
        budget: request.budget;      // a buy by payment amount
        quantity: request.quantity;  // or a trade by commodity quantity
        takerRate: contract.takerRate;
        result: ticket;
    }
}
```

Writing neither `budget` nor `quantity` is rejected. The scenario still checks that exactly one is present, so the engine diagnostic is a backstop.
