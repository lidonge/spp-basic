# SPP_SCENARIO_LOOP_INDEPENDENT_READ

## Rule

A read (a query, `find...by`, or an opaque provider query) inside a scenario loop must depend on the previous
item. It depends on the previous item when:

- it uses a value an earlier iteration wrote (a cursor, a running total, a flag such as `cursor.ended`), or
- a check on data read in the loop, or on a value carried from an earlier item, decides whether the read runs at all
  (item k + 1 is read only after item k passed the check).

A per-item read followed by a check that stops the loop at the first failure counts as depending on the previous
item. A read that only uses the loop variable or values fixed before the loop, with no such check, is an error. Read the set once with an array
query before the loop and loop over it in a calculate.

## Review rationale

One read per item is the shape the array-query rule forbids (SPP_QUERY_IN_LOOP). The scenario loop exists for the
case an array query cannot express: each step decides whether the next step happens. The compiler checks the reads it
can see: data flow between calls, conditions and checks. It is a tripwire, not a proof. A read hidden behind an opaque
provider counts as reading and possibly writing all of its arguments. Reviewers still confirm that the loop really
stops on the business condition, and that a set which can be read at once is still read with an array query.

## Examples

### Wrong

```spp
readonly Scenario survey(Batch, Account) {
    for (line : batch.lines, max 20) { findAccount by line; tally(line, batch); }
}
```

### Right

```spp
readonly Scenario review(Batch, Cursor, Account) {
    for (line : batch.lines, max 20) {
        noteEnd(line, cursor);
        if (!cursor.ended) { findAccount by line; identify(account); checkActive; tally(line, batch); }
    }
}
```
