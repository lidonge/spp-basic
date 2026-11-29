# SPP_ORDER_ENDPOINT

## Rule

The two endpoints of `pay => receive` must each be a scalar numeric quantum fact of a participant parameter (`pay.balance`). They must be different participants of different types: declare two roles over the position (`PayPosition`, `ReceivePosition`) so the debited and the credited account are told apart. The direction (buy or sell) is derived at run time from the asset of the pay position, so no side is written.

## Example

```spp
Role PayPosition short pay;
Role ReceivePosition short receive;
take Position as PayPosition;
take Position as ReceivePosition;
```

Rejected: `pay.balance => pay.balance`, an endpoint that is an ordinary (non-quantum) fact such as `receive.frozen`, and two parameters of the same type.
