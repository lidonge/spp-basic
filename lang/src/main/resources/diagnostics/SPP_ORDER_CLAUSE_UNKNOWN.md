# SPP_ORDER_CLAUSE_UNKNOWN

## Rule

A clause is written that the kind of order does not have, or is written twice. A `market` order has no `tif`, `price` or `makerRate`: it is always immediate-or-cancel, so a good-till-cancel market order cannot be written. A `limit` order has no `budget`. Clause names are `quantity`, `budget`, `price`, `tif`, `makerRate`, `takerRate`, `result` (place) and `order`, `owner`, `result` (cancel).

## Example

```spp
quantum order placeMarket(OrderRequest, Market, TraderContract, PayPosition, ReceivePosition, OrderTicket) {
    pay.balance => receive.balance on market market {
        budget: request.budget;
        quantity: request.quantity;
        takerRate: contract.takerRate;
        result: ticket;
    }
}
```

Adding `tif: request.tif;` to this `market` order is rejected.
