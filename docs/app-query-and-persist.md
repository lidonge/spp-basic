# APP repository queries and writes

Section B of the December 2, 2026 APP syntax decision defines these bindings.
They follow the business and deployment ownership rules in [CORE-1 and EXT-1](../EXTENSION-CONTRACTS.md).

For hosted push configuration, see [Performance keys (hosted push)](reference/app-performance-keys.md).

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

## Query a performer fact or a reference path

Use the existing APP `where` form. In the [directory sample](../sdk-tools/basic-cli/src/test/resources/query-paths),
`take Person as Member { mapsame; }` maps the member's code and email.
The member stores the code. The current email belongs to the person.

```app
tables entities {
    table PEOPLE(Person) { primarykey(Person.code); unique index byContact(Person.email); }
}
tables roles {
    table MEMBERS(Member) { primarykey(Member.code); current(Member.email); }
}
tables contracts {
    table TICKETS(Ticket) {
        primarykey(Ticket.number);
        foreignkey(Ticket.owner) references Member;
        index byAssignee(Ticket.owner);
    }
}
scope { local {
    repository member where (email == search.email) using records byEmail;
    repository ticket where (owner.email == search.email) using records byOwner;
} }
```

The first query finds a member by the performer's indexed email. The second
follows the ticket's owner to the member and then to the same person. A longer
path such as `member.account.number` follows two declared foreign keys.
Each step must be single-valued. A locally stored snapshot stays local.
A missing link cannot match. An unknown path, ambiguous performer or missing
key mapping produces `QUERY_COLUMN_UNKNOWN`.

Declare an index on the **owning table** of the final scalar and on each
referencing foreign key or mapped performer key unless a primary key or
declared index already provides the leading prefix. For a composite foreign
key, index the association to include all its key columns. A missing prefix
produces `QUERY_NOT_INDEXED` or `QUERY_RANGE_ORDER`. Use `unique index` only
when the business facts require uniqueness. An index, unique or not, whose path passes through
a collection (`index k(Stamp.many.code)`) or ends on one (`index k(Stamp.many)`, a `String[]`
too) is rejected at compile time, the same on native, Spring and TypeScript. For a unique index
"unique over which element, across which rows" has no answer; a plain index would index the
serialised array as one column, which no query uses. If the element type has its own table,
declare the index on that table. Native startup DDL emits
`CREATE INDEX IF NOT EXISTS` for ordinary APP indexes. No index on a dotted
path spanning multiple tables is needed.

Joined keys accept equality and `in`. Keep range and tuple bounds on the
result table. Generated SQL uses correlated `EXISTS` predicates. Ordering,
limits, the locked recheck in native, and the read revision all belong to the
result row. The normal read path remembers each result for later updates or
deletes. A delete with a read baseline checks the revision under lock.
A native serial retry reruns the predicate, so a change of owner can make the
previous row ineligible.

Native can follow a declared cross-domain Reference on the same database and
a stored performer link to an independent identity. The latter compares the
generated identity in the existing link with the performer's key. The link
is serialized text and has no additional reverse index. Spring MyBatis
supports local foreign keys and mapped performer keys in its relational table
model. External or independent performer joins are outside that model.
TypeScript Nest emits joined predicates over local foreign keys and mapped performer keys as correlated `EXISTS` subqueries (equality and `in`); external or independent performer paths report `TS_TARGET_UNSUPPORTED`.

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
- A column may also be compared with a named `const` of the column's type
  (`groupCode == HOME`, `sequence >= FIRST`, with `const String HOME = "H";` and
  `const int FIRST = 2;` in the SPP source) in place of a parameter field. The
  constant may be a string, a number or a boolean; it is not combined with `in`,
  and a where-term has no inline literal, so declare a `const`.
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

## Read each element of a collection by its own key

```app
optional repository dormants where (accountNumber == dormants.accountNumber)
    using dormantRecords for update lockDormants;
```

with `atomic query lockDormants(Dormant[]);`. When every where-term compares a
column with a field of the result collection itself, each element is read by the
key it holds and filled in place (an identity batch, not one filter):

- The terms must name every primary-key column of the stored type
  (`QUERY_KEYED_COLLECTION` otherwise); `first N` does not apply.
- Elements are read in ascending key order, so `for update` takes the row locks
  in that order (no lock-order deadlock between two such reads). The read runs in
  the caller's transaction.
- With `optional`, an element whose key matches no row stays unidentified and
  keeps its facts; the other elements are still read. Elements with the same key
  each read that one row. The collection keeps its order and size.
- Native, `spring-mybatis` and `ts-nest` emit it (`ts-nest` reads each element by its own key in key order).

This is the named form of the retired `repository(argument(i, Type.key), result)`.

## Bind a query to a query provider

An atomic `query` service whose result is not a stored participant, such as a
statistics or aggregate view, binds to a query provider instead of a
repository predicate. The SQL, or whatever the provider runs, lives in the APP
layer. S++ declares only the contract.

```app
scope { local {
    query stats using mybatis "mappers/market.xml#stats" marketStats;
    query stat  using mybatis "mappers/market.xml#total" marketTotal;
} }
```

Syntax: `query <result> using <provider> "<reference>" <service>;`

- `<result>` names the result participant in the service signature, as a
  repository result does (`stats` for `Stat[]`, `stat` for `Stat`, or a
  member path). A collection receives a list of rows, a scalar receives at
  most one row; more than one row is `QUERY_SCALAR_AMBIGUOUS`.
- `<provider>` is the name of a registered provider. The built-in default for
  attribute-equality queries stays the `repository` statement above; nothing
  changes for it.
- The service must be a local atomic query.
- Switching provider changes this line and the provider module. The `.spp`
  source and the generated callers do not change.

### MyBatis provider (`mybatis`)

The reference is `resource#statementId`. The mapper XML is read from the class
path (put it under `src/main/resources`), then from the file system. Use plain
MyBatis 3 mapper XML:

```xml
<mapper namespace="market">
  <select id="stats" resultType="result">
    select market, sum(qty) as volume, count(*) as deals from trades
    <where>
      <if test="filter.market != null">market = #{filter.market}</if>
      <if test="filter.from != null">and trade_day &gt;= #{filter.from}</if>
      <if test="filter.to != null">and trade_day &lt; #{filter.to}</if>
    </where>
    group by market order by volume desc
    limit #{filter.pageSize} offset #{filter.offset}
  </select>
</mapper>
```

- Parameters are the query's inputs by signature parameter name:
  `#{filter.from}`, `<foreach collection="markets">`. A null input is bound as
  SQL NULL.
- `resultType="result"` (or the row class's simple name) is the declared row
  type of the S++ result. Columns map to properties, and `snake_case` columns
  map to `camelCase` properties.
- Optional conditions, date ranges, ordering and pagination use dynamic SQL
  (`<if>`, `<where>`, `<choose>`, `LIMIT/OFFSET`). Aggregates, `GROUP BY`,
  `COUNT`, `MIN/MAX`, time-window bucketing and subqueries are plain SQL.
- The statement runs on the connection of the business transaction when one
  is open, otherwise on a short-lived connection of the application data
  source. The provider never commits and has no cache between calls.
- Enum-typed row properties and input properties are stored by wire code, as
  the default repository stores them: a generated S++ enum is written as
  `getValue()` and read back through its decoder, a plain Java enum by its
  constant name. No mapper configuration is needed.
- Each statement resolves `resultType="result"` against its own binding: only
  the statement named in the reference is parsed, so other statements of the
  same mapper (other row classes, aliases unknown to this binding) do not
  interfere. One mapper file may hold the statements of several services.
- A row whose columns are all NULL maps to an instance with default
  properties (`returnInstanceForEmptyRow`), not to `null`. Null columns leave
  the property at its default (setters are not called on NULL).
- A bad reference (`QUERY_REFERENCE`, `QUERY_MAPPER_UNREADABLE`,
  `QUERY_STATEMENT_UNKNOWN`) fails at the first call.

TypeScript Nest reads static MyBatis `<select>` statements under the source
directory at generation time. Use bound `#{...}` parameters. For an optional
equality filter, write `where (#{filter.market} is null or market = #{filter.market})`.
Expand `<include>` fragments directly into the statement.

### Reading a rejection from an APP endpoint

A business rejection of a query or scenario does not throw. The call returns
normally and the rejection is recorded on the trace. An APP endpoint reads it
from the capture opened around the call:

```java
try (var capture = ExecutionTrace.capture()) {
    var result = service.stats(filter);
    SppFailure failure = capture.failure();   // null when the call was accepted
    if (failure != null) return rejected(failure);   // map to the endpoint's error response
    return ok(result);
}
```

Technical failures (bad mapper, SQL error) do throw, as `IllegalArgumentException`
or `IllegalStateException`; check `capture.failure()` only for business
rejections.

### Writing another provider

A provider implements `com.servpp.service.query.QueryProvider`:

```java
public interface QueryProvider {
    String name();                              // the word after "using"
    QueryExecutor bind(QueryBinding binding);   // validate reference, prepare executor
}
// QueryExecutor: List<?> execute(QueryCall call)
```

`QueryCall` carries the input participants by name, the declared row type, and
`withConnection(...)` for providers on the application's JDBC resource. Register
the provider in `META-INF/services/com.servpp.service.query.QueryProvider` or
with `QueryProviders.register(...)`. Plain JDBC, jOOQ or a non-SQL store can sit
behind the same APP line.

The first use is verified by `GeneratedAppQueryBindingTest` (H2, list and
single row, and a second provider on the same contract) and
`MybatisQueryProviderPostgresTest` (PostgreSQL 16: `GROUP BY`, optional filter,
date range, `ORDER BY` with `LIMIT/OFFSET`, subquery, single row; opt in with
`-Dspp.test.postgres.url=jdbc:postgresql://host:port/db`).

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

TypeScript Nest applies `upsert`, `insertIfAbsent` and `delete` to an array of
stored participants without a version declaration. All rows use the enclosing
transaction, so a rejected row rolls back preceding writes in that transaction.
On an explicit `insert`, `number(...)` can fill a missing or blank direct
business String field before the primary-key check.

A number is the prefix, a hyphen and a UUIDv7 (RFC 9562), on every target, so a number carries its issue time.
Numbers increase only inside one process run: across instances and across restarts no order is guaranteed.
The order of numbers is not the order of business events and must not be used as a sort key.

## Upgrade note: business numbers are UUIDv7

**Format of `number(...)`.** A number issued now is the prefix, a hyphen and a UUIDv7. Before, it was a UUIDv4 on every
target, and a UUIDv1 on a stored member collection on MySQL. The length and the character set are the same, so no column
changes. Numbers already stored stay valid as they are. Client code that checks the version digit of a number (the 15th
character is `4`) must accept `7`, and should not check it at all. A number carries the time it was issued, to the
millisecond, and anyone who holds the number can read it. Numbering a member of a stored collection no longer asks the
database for an identifier: it is issued in the process, as on the other numbering paths.

## Upgrade note: a duplicate order key in a stored collection

In a stored collection whose members have a system-wide key, two members with the same order key (two `+=`, or two
members supplied with the owner's insert) are refused with the business rejection `MEMBER_WRITE_FAILED`, the code native
already answered, and the owner row is rolled back with it. On the `spring-mybatis` and `ts-nest` targets the reply is
HTTP 400; before, these two targets answered with a database error (HTTP 500).

A member whose key is held by another owner is refused with `MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS`, and that check comes
first for each member, in array order: when an earlier member already repeats an order key, `MEMBER_WRITE_FAILED` is
answered first.

## Upgrade note: an upsert that inserts the owner stores its members

**`persist … upsert` on an owner of stored member collections.** When the upsert inserts the owner row, it now stores
the members the request carries inside the owner, on every target, exactly like the built-in insert. Before, it accepted
them and stored none. A member without its key (`MEMBER_KEY_REQUIRED`) or with a key that is already used
(`MEMBER_KEY_NOT_UNIQUE`, `MEMBER_WRITE_FAILED` or `MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS`) now rejects the whole request and rolls the owner back;
before, such a request was accepted. Inside a SAGA stage, an upsert that inserts an owner with members now fails with
`MEMBER_TRANSACTION_REQUIRED`, as the insert does. An upsert that hits an existing owner row is unchanged: it writes only
the changed members this call read from storage, and the members the request carries are accepted but not written. On
the TypeScript target the upsert of such an owner with ordinary columns learns in the same statement whether it inserted
the row, from PostgreSQL's `xmax` system column (`RETURNING (xmax = 0)`); this is a PostgreSQL implementation detail,
not a documented guarantee, and a partitioned table refuses it, so the owner table must not be partitioned.

## Upgrade note for empty numeric selections

For native, Spring and TypeScript, check callers that distinguish an empty reply field from zero or rely on
the previous stored value. Earlier versions could write zero for an empty selection, let a missing number pass through an ordinary
local variable, or fail while evaluating a nested conditional.

When both `bonus` and `opt` are optional, `shelf.opt = shelf.blocks[active].bonus.max;` writes null if no
selected block has a bonus. Both `.min` and `.max` skip missing values. A supplied zero counts as a value.
Reading an optional number through `.first` or `.last` also preserves null when the element or its field
is missing. A valid position preserves the stored field value. An invalid position still rejects the request.

A conditional copies the selected branch to the destination. For example, if `block.bonus` is missing,
`shelf.opt = shelf.revs > 0 ? block.bonus : 1.00;` writes null for a positive revision and 1.00 otherwise.
An ordinary numeric destination takes zero for a missing value. In `decimal(15,2) x = block.bonus;`
followed by `shelf.opt = x;`, the local has already converted a missing bonus to a present zero.
Numeric locals without an initializer start at zero. Arithmetic and numeric comparisons still use zero.

Hosted push groups now match local execution for optional numeric selections. For example,
`shelf.opt = shelf.blocks[active].first.bonus;` writes null when no block matches or the first
match has no bonus. The same rule applies to `.last`, `.min`, `.max` and the selected branch of
a conditional. Ordinary numeric destinations, arithmetic and numeric comparisons still use zero.

## Retired forms

`argument(index, path)`, `platform(...)`, `singleton(...)`, `persist(operation, target, ...)` and
`repository(target, ..., result)` no longer parse. Use `repository <result> where (...)`,
`persist <participant> <operation> keys (...)` and the participant-named `snapshot(entry.field)`,
`number(entry.field, "P")` and `compareVersion(entry.version)`. The compiler reports a retired form
as `SPP_LEGACY_SYNTAX` with the new spelling.

### Optimistic conflicts in serial steps

The native, `spring-mybatis` and `ts-nest` generators retry a serial read, calculation and ordinary versioned write together after a confirmed rollback with `PERSISTENCE_VERSION_CONFLICT`. Each retry restores the step's inputs and reloads the row.

A step that ends at a quantum transfer is retried the same way after the transfer's bound rejected the move, `QUANTUM_BOUND_REJECTED`. An amount computed before the transaction from a position that another request moved in between is stale; the retry reads the position again and computes a new amount. For example, with `atomic calculate all(Wallet, Ask) { ask.amount = wallet.cash; }`,

```spp
Scenario sweep(Wallet, Sink, Ask) { readWallet; readSink; all; transaction { draw bounds { wallet.cash: [0, null]; }; } }
```

replays the read, the calculation and the transfer when another sweep emptied the wallet first. A rejection that persists through the budget reaches the caller unchanged, with the attribute, value and bounds of the last attempt. Only the rejection raised by the transfer's own bound check is retried. A `require` or check that names the code `QUANTUM_BOUND_REJECTED` is an ordinary business rejection and makes one attempt. Earlier committed transactions stay committed. A direct serial sequence ends at its transaction. A separate nested commit, an unknown outcome, cleanup failures and other errors are outside this policy. Keep external side effects outside the retryable sequence.

A strict insert that returns `PERSISTENCE_ALREADY_EXISTS` ends the attempt.
A unique constraint alone provides no evidence that a read in the step
became stale. The engine returns the duplicate code without replaying the
step's reads or their technical hooks. In native JDBC, if an
`insertIfAbsent` loses a concurrent creation and a subsequent checked write
confirms the collision on its own key, the established
`PERSISTENCE_VERSION_CONFLICT` path can still reload the row. On that replay,
an after-read hook fires again only for a query that reads the colliding
repository row. For duplicate
requests managed at scenario entry, see [local order keys](local-order-keys.md).

The default is three retries after the initial attempt. Set the domain APP budget to zero for one attempt. Exhaustion returns the technical code through the rejection path. For example, to allow one retry and expose HTTP 409, declare

```app
@optimisticRetry(retries="1") { }
@rejectionStatus(PERSISTENCE_VERSION_CONFLICT="409") { }
```

Spring MyBatis applies the same rule and budget. It restores the step's participants, their read baselines and their identification, then reads again. A step that runs inside a caller's Spring transaction is not replayed, because its rollback is not yet confirmed. A scenario whose whole body is one replayable transaction opens that transaction for each attempt instead of holding one for the whole call. A failed attempt rolls back all of its writes on both targets, including writes to other rows in the same transaction.

TypeScript Nest applies the same rule and budget (bound-rejection replay included): after a confirmed rollback it replays the step on `PERSISTENCE_VERSION_CONFLICT` or on the settlement bound check's own `QUANTUM_BOUND_REJECTED`; a step that borrows the caller's transaction runs once, and exhaustion rethrows the last rejection. Read-only scenarios and distributed modes make one attempt.

### Played rows and explicit writes

A local repository query returning a played collection uses the single mapped player's APP table and index. Use stored columns or [indexed query paths](#query-a-performer-fact-or-a-reference-path-a-552). The provider APP can be loaded after the consumer. A declared `take ... as ... { mapsame; }` can supply a query's Reference input.

For native MyBatis results with one APP player, select the entire player key under its mapped role property names. Generated code reads mapped quantum fields from the local JDBC ledger using that key. This path requires a ledger-backed journal and direct key mappings. An explicit persist service with no transaction modifier inherits the domain's `default at resource` even when no implicit CRUD service uses it. An unprovisioned ledger value raises `QUANTUM_FACT_NOT_PROVISIONED`.
