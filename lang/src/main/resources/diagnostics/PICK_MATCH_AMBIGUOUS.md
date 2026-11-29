# PICK_MATCH_AMBIGUOUS

## Rule

A default `pick` found more than one element carrying the key values, so the transaction rolls back instead of silently choosing one.

## Example

When `slots` holds two elements of the same owner and kind, `pick slots by owner = ... and kind = ...` raises `PICK_MATCH_AMBIGUOUS` with the collection name and the key values. If the original logic really takes one of several, say which: `pick first` takes the first match in collection order, `pick last` the last. Inside a quantum update the same condition is `QUANTUM_MATCH_AMBIGUOUS`.
