# SPP_NUMERIC_UNASSIGNED

Assign a numeric variable or field before you read it.

A numeric local declared without a value (`int count;`) and a numeric field of an object made with `new T()` start at their default: 0 for the variable, 0 or null for the field. Reading it before any assignment usually means a statement is missing or out of order. This is a warning only; the calculation behaves as before.

An earlier assignment counts, even inside a branch, so the warning does not fire on a path you guarded. Quantum fields are not checked: they start at 0 and only move through `a -> b : x`.

```spp
atomic calculate total(Order) {
    BigDecimal(12,2) sum;
    sum = 0;                    // without this line, sum += ... warns
    for (Line line : order.lines) { sum += line.amount; }
    order.total = sum;
}
```
