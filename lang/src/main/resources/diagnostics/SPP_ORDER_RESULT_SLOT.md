# SPP_ORDER_RESULT_SLOT

## Rule

The `result` clause names a participant of the service that the order engine fills in place inside the same transaction. It must have the fixed slots: `orderId` (String), `status` (an enum with the members `NEW`, `PARTIALLY_FILLED`, `FILLED`, `CANCELED`, `REJECTED`), `remaining` (number) and `fills` (a collection of a participant with the number slots `price`, `quantity`, `amount`, `fee` and the String slot `feeAsset`). The same slots serve a cancel.

## Example

```spp
Role OrderFill short fill { BigDecimal(30,10) price; BigDecimal(30,10) quantity; BigDecimal(30,10) amount; BigDecimal(30,10) fee; String(8) feeAsset; }
Role OrderTicket short ticket {
    business("Order number") String(24) orderId;
    OrderStatus status;
    BigDecimal(30,10) remaining;
    OrderFill[] fills;
}
```
