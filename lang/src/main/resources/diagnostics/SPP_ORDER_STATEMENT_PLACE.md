# SPP_ORDER_STATEMENT_PLACE

## Rule

An order statement (`a.fact => b.fact on Market limit|market { ... }` or `cancel on Market { ... }`) is an intent, not a transfer. It is allowed only as the body of a `quantum order` service, and that body is exactly one order statement. The statement is refused in a `quantum update`, a calculate or a check; a `quantum order` body with no statement or with several statements is refused; and the market after `on` must be a participant parameter of the service.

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

These are rejected: `=>` inside `quantum update`, two statements in one order service, an empty body, and an `on` market that is not a parameter.
