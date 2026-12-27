# STORED_COLLECTION_OWNER_UNSUPPORTED

## Rule

A stored member collection (a collection of members kept in their own table with one link row per owner) is wired only on a service parameter that is the owner itself. Changing it through an array element, a local, a loop variable or a longer path, or changing a Role collection that takes the played participant's stored collection (`takeall`, or `mapsame` when the Role has no table of its own), is not supported yet and the compiler refuses it for every target.

Some of these writes were stored correctly before, when a later update or upsert persisted the object (an array element in the same transaction, an alias followed by `updateAccount`). They are refused too, because the compiler cannot tell them from the writes that lose the members; wiring them is planned. A local that is only an alias of the owner parameter (`Account x = account; x.holds += h;`) is refused as well, and so is a Role copy of the owner (`Dup copy = account; copy.holds += h;` after `take Account as Dup { takeall; }`), although changing a copy does not affect the source: the check does not tell copies from aliases yet.

An APP `persist … insert`, `persist … insertIfAbsent` or `persist … upsert` also fails at build time if the scenario can supply a stored collection from the request through a projected Role. For example, if `Slot.blocks` maps to `Shelf.blocks`, insert the owning `Shelf` with its members or append to `shelf.blocks` through a `Shelf` parameter.

## Example

```spp
Account to = accounts[code == request.taker].first;
to.holds += h;                       // STORED_COLLECTION_OWNER_UNSUPPORTED
to.holds = to.holds + h;             // STORED_COLLECTION_OWNER_UNSUPPORTED

take Account as Dest { takeall; }
dest.holds += h;                     // STORED_COLLECTION_OWNER_UNSUPPORTED
```

Change the collection through a parameter that is the owner (`account.holds += h;` with `Account` as a parameter). On the owner parameter itself use `+=` and `-=`: `account.holds = account.holds + h;` also replaces the stored members by a plain list, and is refused when the collection is stored. A Role that declares the collection itself and has its own APP table (or a default table) is its own owner and is not affected. Moving a member between two owners of one type is not yet expressible.

## Known limits of this check

- A local that is only an alias of the owner parameter is refused (the compiler does not track where a local came from).
- For assignments, only `+=`, `-=` and `c = c + h` / `c = c - h` are checked; assigning a whole other collection (`x.holds = other`) is not.
- The path must be exactly `parameter.collection`: a collection reached through a field of the owner (`account.guarantor.holds`) is refused.
- A take with several players (`take A, B as Role`) is checked against every player.
- A Role that declares its own collection and has its own table, or the default projection table, owns that collection and is not checked.
- The same diagnostic can be reported twice for one statement.
- A Role collection given by an expression mapping (`take Account as Dest { mapsame; kept = holds; }`) is not checked yet: `dest.kept += h` compiles, but the members are not stored.
