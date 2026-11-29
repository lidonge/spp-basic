# QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED

## Rule

A quantum update received a participant collection whose members do not each identify one distinct position. A member without its complete key, or two members (in one collection or in two collections of the same player) with the same key, are refused and the transaction rolls back.

## Why

Every collection member is a position the transaction locks and conserves. Two members with one key would be two copies of one position, and each copy would book its own movement.

## Example

A slip with two lines of the same document type keys the giver once per line.

```spp
for (SlipLine line : slip.lines) {
    Giving source = new Giving();
    source.owner = slip.giver;
    source.kind = line.kind;
    givings = append(givings, source);   // a repeated kind adds the same position again
}
```

Key a position once, however many lines move it. Test whether the kind is already in the collection before appending, as the flow does for its document types. Both lines then move the one position inside the loop.
