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
