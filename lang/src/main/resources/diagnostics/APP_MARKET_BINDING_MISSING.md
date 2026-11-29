# APP_MARKET_BINDING_MISSING

## Rule

A `quantum order` service needs two APP bindings. The market participant named after `on` needs a `markets name for Market { ... }` block that maps which fact is the key, the payment and commodity asset, the price tick and the quantity tick, and the account position (`position Entity(key) quantumFact owner fact asset fact;`, plus an optional `feeAccount`). The service needs `order resource(unit) service;` in the scope, which names the engine unit the command goes to. The binding only maps names; ticks, asset codes and keys stay facts of the S++ participants. The rule also reports a binding item that is missing or names a fact the participant does not have.

## Example

```app
markets exchangeMarkets for Market {
    key symbol;
    payment paymentAsset;  commodity commodityAsset;
    priceTick priceTick;   quantityTick quantityTick;
    position Position(account) balance owner trader asset asset;
    feeAccount FeeAccount(asset) balance;
}
scope { local {
    order resource(tradingUnits) placeLimit;
    order resource(tradingUnits) placeMarket;
    order resource(tradingUnits) cancelResting;
} }
```
