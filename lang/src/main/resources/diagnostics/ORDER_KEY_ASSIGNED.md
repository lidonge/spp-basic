# ORDER_KEY_ASSIGNED

## Rule

An element's order key is fixed while the element is in an ordered collection. The compiler cannot see which
collection holds an element, so an assignment to the order key of any element type of an ordered collection (or of a
Role played by that type) is an error, except:

- the element is new in this body (`new T()`, a copy, or a take used as a value) and has not been added yet;
- this body has removed it, on every path, from every collection ordered by that key and has not added it back.

The check follows the static type of the receiver. A new element stops being new once it is added to any collection,
handed on by reference (`n = m;`, `o.item = m;`) or after any service call. A removed element counts as back once
anything is added to that collection or after any service call. Remove, assign and add back in one body.

Every path counts: a path that leaves a loop by `break` carries what it did to the statements after the loop, a path
that `continue`s carries it into the next iteration, and a switch case that does not end with `break` falls into the
next case.

Assigning a whole participant writes into the existing object: `item = other;` or `holder.item = other;` writes every
fact of `item` (a take writes the facts it maps, by name or by expression), including the facts of the participants it
holds and of the elements of its collections. If any of them is an order key, the same rule applies; an element of a
held collection has no name to remove, so that assignment is always an error.

There is no exemption for a participant fact that "never holds a member" (`settle.hold = h;` where `settle` is a
scratch participant). The compiler cannot prove it: a stored collection identifies its members by their storage key,
so a copy held in such a fact is the same member to it, and the fact may already hold an object when the assignment
runs. To keep a reference to a member for later services, select it again in each service
(`Hold h = payer.holds[eventNo == settle.eventNo].first;`) instead of assigning it to a participant fact.

A Role reached through a chain of players (a Role taken from a Role, or from an element type that is itself played by
another type) is checked at every link of the chain.

## Example

```spp
Role Item { int key; }
Role Group { Item[] items ordered by key; }
atomic calculate rekey(Group group, Item item) {
    item.key = 9;            // ORDER_KEY_ASSIGNED
}
```

Remove, assign, add back:

```spp
    group.items -= item;
    item.key = 9;
    group.items += item;
```

Removing an element that is not in the collection does nothing, so the same form works when the element may be in
only some of the collections. A key the storage allocates on the add (APP `number(T.key, ...) place`) is not an
assignment.

If an element is also in another instance of the collection (another owner) when its key changes, the result is
undefined; an implementation with a key index may fail a later lookup with `ORDER_KEY_CHANGED`.
