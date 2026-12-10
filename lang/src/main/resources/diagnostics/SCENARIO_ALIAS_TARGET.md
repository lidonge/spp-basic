# SCENARIO_ALIAS_TARGET

`Scenario name = target;` names something that is not a calculate of the same domain.

An alias is the scenario that only calls one calculate with the calculate's own parameters:

```spp
atomic calculate flatPercentItemTotal(Cart, Promotion) { ... }
Scenario applyPromotion = flatPercentItemTotal;
```

The target must be a `calculate` declared in the same domain. For anything else (a check, a query, an update, a calculate of another domain) write the scenario with its parameters and body.
