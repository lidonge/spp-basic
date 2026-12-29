# SPP_QUERY_IN_LOOP

## Rule

A query or find service is called inside a `for` or `while` body. This is a warning.

## Review rationale

Each iteration costs one database read. Calling a query in a loop is an inefficient way to read data, and how a
read is served belongs to the technical layer. Read the set once with an array query (`find...by` over a
set, or an `atomic query` with an array participant) and loop over the result in a calculate. APP and PHY then
choose how to serve that one read (index, batch, cache) without changing the business source.

The typed validator also rejects a query called from an atomic body (`[data-access]`). A scenario may loop only
with the bounded orchestration loop `for (x : items, max N)`, and only when each read depends on the previous item
(SPP_SCENARIO_LOOP_INDEPENDENT_READ).
This warning reports the same shape early, in lint and editor overlays, with the array-query advice.

## Examples

### Wrong

```spp
domain ledger;
Entity Entry { int postingNumber; }
Role Batch { Entry[] entries; }
atomic calculate perRow(Batch batch) { for (Entry e : batch.entries) { findEntry; } }
```

### Right

```spp
domain ledger;
Entity Entry { int postingNumber; }
Role Batch { int count; }
atomic query entriesOf(Batch batch, Entry[] entries);
atomic calculate total(Batch batch, Entry[] entries) { for (Entry e : entries) { batch.count += 1; } }
readonly Scenario summarize(Batch, Entry[]) { entriesOf; total; }
```
