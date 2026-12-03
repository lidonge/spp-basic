# APP repository queries and writes

Section B of the December 2, 2026 APP syntax decision defines these bindings.
They follow the business and deployment ownership rules in [CORE-1 and EXT-1](../EXTENSION-CONTRACTS.md).

## Read a participant

```app
repository account where (id == lookupKey.id) using accounts for update optional findAccount;
```

`account` and `lookupKey` are parameters in the SPP query signature. An APP
binding can use an explicit signature name, the default lower-camel type name,
or the type's declared short name. The bare name `id` on the left is a field on
the stored result type. The expression on the right supplies its value.

A scalar lookup selects one row. Use `first 1` to select the first of several
matches in ascending key order. An optional miss leaves the scalar participant
unidentified. `for update` uses the caller's enlisted transaction. A bounded
locked read selects candidate keys and rechecks the predicates when it locks
those rows.

## Read an ordered collection

```app
repository events where (accountId == account.id and sequence >= cursor.sequence)
    first 50 using ledger nextEvents;

repository accounts where ((branch, accountNumber) > (cursor.branch, cursor.accountNumber))
    first 100 using ledger nextAccounts;

repository items where (office in offices) first 250 using stock itemsForOffices;

repository bids where (market == order.market and price >= order.limit)
    first 256 descending using orderBook for update findBids;

repository codes using referenceData listCodes;
```

- Use `and` between predicates. Put equality predicates first, followed by
  one range comparison or one `in` predicate. A range can compare a single
  column or a tuple of consecutive columns. The columns must cover a leading
  prefix of a primary key or declared index.
- `>`, `>=`, `<`, and `<=` return ascending results by default. A range orders by
  its range columns and then by the primary key. Other queries return primary
  key order. Add `descending` after `first N` to reverse the range columns.
  The primary-key tie breaker remains ascending. Descending reads use the same index
  prefix validation and range diagnostics. `first N` takes a positive integer
  literal and applies to the ordered result.
- Supply one-dimensional scalar values to `in`, such as `String[]` for an office
  code. Blank and duplicate entries are handled before binding. JDBC splits
  large sets into batches of up to 1000 values and applies the limit after
  merging the ordered rows.
- A missing argument, an undeclared blank key, or a set with no usable values
  returns an empty result without a query. Declared blankable fields
  canonicalize the forms their key policy accepts before comparing them.
  [Blankable key parts](blankable-key-parts.md)
- Use an unfiltered declaration only for a small reference table, such as a set
  of codes. It fills a collection.

## Write by key

```app
persist entries insert keys (accountId, sequence) insertEntries;
persist entry insertIfAbsent keys (accountId, sequence) ensureEntry;
persist entry update keys (accountId, sequence) compareVersion(entry.version) updateEntry;
persist entry upsert keys (accountId, sequence) saveEntry;
persist entries delete keys (accountId, sequence) deleteEntries;
```

The write applies to each row of the named participant or collection. List
the key columns explicitly. A version check, business number, or argument
snapshot names the signature parameter and field, for example
`snapshot(entry.accountId)` or `number(entry.receiptNumber, "RC")`.

## Migrate existing declarations

```sh
spp-basic migrate-app-syntax path/to/sources --dry-run
spp-basic migrate-app-syntax path/to/sources
```

The command reads the APP and SPP source together and reports planned or applied
edits with located failures. A signature extension requires one take-mapped
provider available to every implicit scenario caller. Declarations with
unresolved signatures, mappings, or key prefixes stay in compatibility form.
Exit status 2 means the report contains unresolved declarations or source parse
errors. Legacy `argument(index, path)` targets produce a compiler warning.
