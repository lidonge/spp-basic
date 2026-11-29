# SPP_ORDER_CLAUSE_TYPE

## Rule

`quantity`, `price`, `budget`, `makerRate` and `takerRate` must be numbers. `order` must be a String and `owner` a String or a number. A `tif` that is not the literal `gtc` or `ioc` must be an enum value whose enum has the members `GTC` and `IOC` (it may have other members; the engine refuses them at run time with `ORDER_TIF_UNSUPPORTED`).

## Example

```spp
Enum TimeInForce { GTC: "GTC", IOC: "IOC", FOK: "FOK", OTHER: other }
```

`tif: request.tif;` is accepted for this enum; `price: request.symbol;` (a String) and `tif: request.plain;` (an enum without `GTC` and `IOC`) are rejected.
