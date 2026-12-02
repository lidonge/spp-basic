# Invalid repository key order

Equality predicates cover a leading key prefix. A following range or membership predicate uses the next columns of the same key.

Place equality predicates first and write the tuple columns in key order. Both sides of a tuple need the same number of fields.
