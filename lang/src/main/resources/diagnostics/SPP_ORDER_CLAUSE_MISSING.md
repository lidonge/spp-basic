# SPP_ORDER_CLAUSE_MISSING

## Rule

Every clause the kind of order requires must be written. `limit` requires `quantity`, `price`, `tif`, `makerRate`, `takerRate` and `result`. `market` requires `takerRate` and `result`, and `quantity` or `budget` (see `SPP_ORDER_CLAUSE_EXCLUSIVE`). `cancel` requires `order`, `owner` and `result`.

## Example

```spp
quantum order placeLimit(OrderRequest, Market, TraderContract, PayPosition, ReceivePosition, OrderTicket) {
    pay.balance => receive.balance on market limit {
        quantity: request.quantity;
        price: request.price;
        tif: request.tif;
        makerRate: contract.makerRate;
        takerRate: contract.takerRate;
        result: ticket;
    }
}
```

Removing `price: request.price;` is rejected.
