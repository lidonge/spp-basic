# CALC_BEFORE_QUANTUM

## Rule

A transaction cannot run a `calculate` service on a path that later calls a `quantum update`. Preparing inputs inside the transaction keeps it open longer. The diagnostic names the calculation and a later update on the same path.

During migration this is a warning by default. Use `-Dspp.rule.CALC_BEFORE_QUANTUM=error` to treat it as an error.

## Example

Move input preparation before the transaction. Keep calculations that use the result after the last quantum update.

```spp
price;
transaction {
    move bounds { origin.cash: [0, null]; };
    summarize;
}
```

This ordering rule permits query reads before the update and leaves transactions without quantum updates unchanged.
