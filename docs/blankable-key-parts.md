# Blankable key parts

Requirement SPP-BLANK-KEY-1, revision 1. Extends the APP blank policy described in the
[user guide](../sdk-tools/docs/user-guide.md#blank-string-fields). The persistence ownership
boundary in [CORE-1, revision 1](../EXTENSION-CONTRACTS.md) is unchanged.

## Problem

Legacy data keys rows by composite codes in which one part is legitimately empty, for example a
rate keyed by (quote type, currency) with the empty quote type meaning "any". Until now a blank
String key part was a missing key. A find issued no query, an insert or update failed with
`PERSISTENCE_MISSING_KEY`, and only the explicit `find ... by x.f = BLANK` form could read such a
row. Business models worked around it with placeholder codes.

## Declaration

A key part is blankable only when APP says so. Add the `key` marker to the blank policy line of
the field:

```app
tables entities {
    table RATES(Rate) { primarykey(Rate.quoteType, Rate.currency); }
}
blank Rate.quoteType { read: null, "", spaces; write: ""; key; }
```

`read` lists the spellings that count as blank. `write` is the canonical form. The marker changes
nothing else about the policy. The field, table and deployment forms of the policy keep their
meaning, and a part without the marker keeps today's behavior in full.

### Compiler validation

`key` is a compilation error unless all of the following hold:

* the target is `Entity.field`, not a table name and not the deployment default `blank { ... }`;
* the field belongs to a mapped table and is part of its primary key or of one of its indexes;
* the field is a scalar String (the existing blank policy check);
* the canonical form is not `null`. A key part and an object id cannot hold null, so `write: null`
  is rejected. `read` may still include `null`, so a missing input value finds the canonical row.
  With `write: spaces` the field needs a declared width such as `String(2)`.

## Semantics

A blank value of a declared key part is a valid key value for both read and write. "Blank" is
what the policy reads as blank (`BlankStrings.matches`): `null`, the empty string and ASCII spaces
as far as `read:` lists them. A value the policy does not read as blank behaves as before. An
unlisted spelling that is only whitespace is still a missing key.

### Read

For a declared part, the repository reads the key part from the participant. If the value is a
blank spelling, it is replaced by the canonical form and the SELECT is issued. This holds for
every origin of the blank: `= ""`, a calculation assigning `BLANK`, a copied input field, a field
bound with `by`, a never-assigned (null) field when `read` includes `null`, and a blank stored in
the database. A row stored under `""` is therefore found by `""`, `null` and `"   "` alike, if the
policy reads those. The explicit form `by ..., x.f = BLANK` stays valid and gives the same result,
and it remains the only way to read a blank part that is not declared blankable.

A non-primary lookup (`unique findX by ...`) over a declared index field canonicalises the bound
value in the same way, so every blank spelling matches the canonical stored form.

For an undeclared part nothing changes: a blank part is a missing key and no SELECT is issued.

### Write

The generated write code (`RepositoryWrites.key` with the part's `BlankKey` constant) accepts a blank value of a declared part, in the same way for
insert, insert-if-absent, update, upsert and delete. The id is built from the canonical form. The
key field of the participant is set to the canonical form before the row is written, so the
stored key column is canonical whichever blank spelling the participant carried.

### Object id encoding

An object id is a pure function of the canonical key values, so no two different key tuples
share an id.

* A single key part: the id is the key string itself. The canonical blank is `""` or the padding.
  Because the key is the id, the blank id is faithful to the stored key and cannot equal the id of
  another key.
* A composite key: `CompositeObjectId.encode` writes `spp-composite:` followed by the parts,
  each base64url without padding, separated by `.`. Base64 of the empty string is the empty
  string, so a blank part is an empty segment, for example `("", "01")` becomes
  `spp-composite:.MDE`. The base64 of any non-empty string is non-empty, so the empty segment can
  only come from `""`. The padding form `"  "` becomes `ICA`. Decoding splits with limit -1 and
  checks the part count, so `("", "01")`, `("0", "1")` and `(" ", "01")` are distinct ids and
  every tuple decodes to exactly what was encoded.

No separate marker is written and a database that already holds `""` or padded keys needs no
migration. Which form a key part uses in the database is the choice of the `write:` form.

## Interaction with roles

A role participant is projected to the entity type before the repository is called, with the
entity-side field names. The declaration is on the entity field, so a find or a write through a
role of one take, or through a role with several takes (A-032), uses the entity's declaration
without further text. The explicit BLANK intent of a role is carried over the projection as well.

Not covered by the marker: the key of an APP `play` (the provider is queried with the consumer's
values, see the user guide on plays), the identity of a role stored through performer keys, and
snapshot-only object ids of the JSON snapshot repository. They keep their current behavior for a
blank key part.

## Generated metadata

For every key target of a repository query whose part is declared, the generated hydration rule
carries a `BlankKey(readsNull, readsEmpty, readsSpaces, canonical)`. The write rules carry a map
from key path to `BlankKey`. A part without the marker carries nothing, which is why undeclared
parts are unchanged.

## Acceptance

Tests with neutral names cover reading and writing a declared blank part through an entity
participant, a role and a role with several takes; the undeclared part (blank stays a missing
key, writes fail with `PERSISTENCE_MISSING_KEY`); the explicit BLANK override; a blank bound from
another participant; a unique lookup by a blankable index field; a find followed by an update of a blank-keyed row; the object id round trip
and absence of collisions; and the compiler validation above.
