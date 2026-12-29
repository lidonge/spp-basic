# S++ 语法速查表 (authoritative syntax cheat sheet)

The 26.12 changes for the nullable-number and enum-fallback rule cover nullable numeric fields and explicit enum fallbacks.
Date literals, enums with values, `s.isBlank`, set literals, `.empty`, filter `.length` and `.sum` are available.
Earlier examples were checked on 2026-12-13 on `ngr/main` at `392a7070` with `fix/decimal-unset-reads-zero`
(inside a minimal domain; `Account` etc. stand for your own types). **Anything not on this sheet is unverified: do not guess; grep `docs/`
or ask.** If a construct here stops compiling, fix this file (`docs/spp-cheatsheet.md`).
Check: `java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar check --source <dir>` (add `--environment <env>` for multi-domain
sources); `spp-basic explain <CODE>` explains a diagnostic.
For [staged analysis](tutorial/top-down-modelling.md), use `spp-basic check --stage scenarios|model|flow|full` (default `full`) and `spp-basic req --source DIR --lang zh|en --out FILE.md`. The early stages and `req` defer APP-backed `find by` key checks to `full`.

## 1. Files and sections

A domain = `.spp` (business) + `.app` (technical mapping) + `.phy` (facilities). Each file starts `domain x;`.

| Construct | Example |
|---|---|
| Entity (stored, identity) | `Entity Account short account, accounts { String code; decimal(15,2) balance; }` |
| Role (fields come from its player when field-less) | `Role Origin short origin;` &nbsp; `Role View { String code; }` |
| Contract (request / agreement facts) | `Contract Transfer short transfer { long amount; }` |
| Reference (other domain's entity, read) | `Reference BillingAccount from cardbilling.BillingAccount { String accountId; }` |
| Enum | `Enum Reason { KNOWN, OTHER:"Other" }` gives `OTHER` no special meaning. In `Enum Rej { BAD, UNKNOWN: other, MISSING: null }`, unknown codes retain their raw text and null selects `MISSING`. With only `: other`, null selects that member too. |
| Constant | `const int LIMIT = 10;` `const int NOT_FOUND = -1;` |
| Check (`require`; never changes facts) | `atomic check present(Account) { require(account, Rej.NOT_FOUND); }` |
| Calculate (changes in-memory facts) | `atomic calculate bump(Account) { account.balance += 1; }` |
| Query (bodyless; APP binds it) | `atomic query listA(Account, Account[]);` |
| Implicit CRUD (every Entity has it; never declare) | `findAccount; insertAccount; updateAccount; deleteAccount;` |
| Quantum update (only place for `->`) | `quantum update move(Origin, Dest, Transfer) { origin.cash -> dest.cash : transfer.amount; }` |
| Scenario (front-end entry; orchestration only) | `Scenario pay(Account, Req) { findAccount by Req; identify(account); transaction { updateAccount; } }` |
| Read-only scenario | `readonly Scenario showAccount(Account, Req) { findAccount by Req; identify(account); }` |
| Scenario control | `if (req.amount > 0) { present; } else { identify(account); }` `serial { a; b; }`; scenarios are serial by default, only write `Scenario parallel s(..)` (`Scenario serial` is `SPP_LEGACY_SYNTAX`) |
| Transaction | `transaction { .. }` `transaction REQUIRES_NEW { .. } fail { handler; }` |
| Roll back from any depth | `present, breakTransaction;` (a failing plain check directly in `transaction {}` already rolls back; wrap it in `serial { }` to leave only a sub-block) |
| Guarded call | `present { updateAccount; };` |
| Scenario loop (bounded, sequential) | `for (line : batch.lines, max 20) { noteEnd(line, cursor); if (!cursor.ended) { findAccount by line; identify(account); checkActive; } }` — body: atomic calls, guarded calls and `if` only, with at least one read or check; each read depends on the previous item (a carried value, or a check that stops at the first failure; `SPP_SCENARIO_LOOP_INDEPENDENT_READ`); more than `max` elements refuses the whole request (`SCENARIO_LOOP_BOUND_EXCEEDED`; no `fail` handler, guard or `serial` takes it over), never truncates; no quantum update in or around it; v1: LOCAL/XA/AT transactions only, no push group member call in the body |
| Keyed read | `findAccount by Req;` `findX by A, B.field = CONST;` `findAccount by Account.code = "X";` `unique findAccount by Req else Rej.BAD;` |

Parameters are **types only**: `f(Account, Req)`; the body uses the short name (default lowerCamel type name; arrays add `s`).
`f(Account a)`, `key Account a` and `f(Account, Account)` are compile errors: model the second participant as a Role (`take Account as Dest;`). A stored member collection (a collection of members kept in their own table, e.g. `Hold[] holds` of an entity) is written only through a parameter that is its owner: changing it through an array element, a local, a loop variable, a longer path (`selection.account.holds`) or a Role that took it by `takeall`, or by `mapsame` without a table of its own, is not supported yet (`STORED_COLLECTION_OWNER_UNSUPPORTED`; writes that a later update stored are refused too until this is wired, and so is a Role copy of the owner); on the owner parameter use `+=` / `-=` (`account.holds = account.holds + h` is refused too when the domain also changes that collection with `+=` / `-=`; without them it compiles, but replaces the stored members by a plain list). An expression-mapped Role collection (`kept = holds;`) is not checked yet and its writes are not stored. So `to.holds += h; from.holds -= h;` between two owners of one type is not expressible yet. A changed ordinary field of an existing stored member (e.g. `hold.amount` set by a calculate) is saved by the owner's built-in update, in the same transaction and under the member row's version check; changing a member's key before that update fails with `MEMBER_KEY_CHANGED` (a key that also orders the collection cannot be assigned at all, `ORDER_KEY_ASSIGNED`). The built-in insert of the owner (and an APP `persist … insert` or `insertIfAbsent` that inserts the row) also stores the members a request supplies inside the owner, in the same transaction and the way `+=` stores one (same order key, by the rules of `+=` on that target; each member carries its key, `number(...)` there is the compile error `APP_MEMBER_NUMBER`; a rejected member rolls the owner back); an `insertIfAbsent` that finds the row stores nothing. Passing request members through a projected Role to `persist … insert`, `persist … upsert` or `persist … insertIfAbsent` is a build error on all targets (`STORED_COLLECTION_OWNER_UNSUPPORTED`); write them through the owner itself. An APP explicit persistence `upsert` that inserts the owner stores the members the request carries exactly like the built-in insert (a member without its key is `MEMBER_KEY_REQUIRED` and the whole request is rolled back). An APP explicit persistence `upsert` that hits an existing owner row writes only the changed ordinary fields of the stored members this call read from storage, exactly like the built-in update; the members the request carries are accepted but not written, and a stored member is not replaced by a request copy. An `insertIfAbsent` that hits an existing row writes nothing, members included. Nothing saves member changes at commit: a change after the owner's last update in the transaction is not stored. Inside a SAGA stage, members supplied with the owner are not supported yet (fails with `MEMBER_TRANSACTION_REQUIRED`). The owner of `+=` / `-=` must be a stored view: read from storage (a find, or a repository read of the service, which also covers the other keyed participants of that read service) or inserted with a key, with or without supplied members; an owner that was never stored, has no key, or whose insert was rolled back is refused with `STORED_COLLECTION_OWNER_REQUIRED` (HTTP 400 on every target).
A member joining a stored collection (owner insert or `+=`) without its key, or with a text key that is the empty string, is refused with `MEMBER_KEY_REQUIRED` and the owner rolls back (not trimmed: `" "` is a key; a `-=` of an empty key goes through). An owner whose primary key is a foreign key (`primarykey(Shelf.rack); foreignkey(Shelf.rack) references Rack;`) stores its members under the referenced key facts only: one fact as its text, several as their composite object id (`spp-composite:` + base64url parts joined by `.`); a missing part reads no members; a referenced key that is itself a foreign key is a compile error.
A scenario that updates needs a `Contract` participant. A scenario loops only with `for (x : items, max N) { .. }`. Service and type names that differ only in the case of the
first letter clash (`view` vs `View`).

**A complete minimal domain (all three files compile together):**

```spp
domain ledger;
Entity Account { String code; String owner; quantum long cash; quantum long hold; }
Role Origin short origin;   Role Dest short dest;
take Account as Origin;     take Account as Dest;
Contract Transfer short transfer { long amount; }
Role TransferPlan short plan { long sweepAmount; }
atomic calculate planSweep(Dest, TransferPlan) {
    plan.sweepAmount = dest.cash;
}
quantum update move(Origin, Dest, Transfer, TransferPlan) {
    origin.cash -> dest.cash : transfer.amount;
    dest.cash -> origin.hold : plan.sweepAmount;
}
Scenario transferCash(Origin, Dest, Transfer, TransferPlan) {
    findDest;
    identify(dest);
    planSweep;
    transaction {
        move bounds { origin.cash: [0, null]; dest.cash: [0, null]; };
    }
}
```
```app
domain ledger;
application basicLedger { environment develop { deploy ledger; transactions { mode: LOCAL; resource: ledgerResource; } } }
tables entities { table ACCOUNT(Account) { primarykey(Account.code); index byOwner(Account.owner); } }
// Indexes are exactly the declared ones (no per-column index is derived from a composite one); declare what a query needs.
// Table keys also: concurrency: snapshot;  readCache: invocation|caffeine|valkey;  storage: fillfactor=70, autovacuum_vacuum_threshold=200;  (storage = PostgreSQL table parameters, whitelisted; PHY quantumStore: config valueTableStorage/journalTableStorage = "name=value,...")
transactions { default at resource ledgerResource; }
scope { local { transferCash; } }
play Origin by ledger.Account { code = code; cash = cash; hold = hold; }    // role played by an entity (here, or provider.Entity)
play Dest by ledger.Account { code = code; cash = cash; hold = hold; }
```
```phy
domain ledger;
phy { environment develop {
    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
        config datasourceUrl = "jdbc:h2:mem:l;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; config table = "records"; }
    backend ledgerDb { adapter localJdbc; at ledgerResource; repository records; quantumStore q;
        config datasourceUrl = "jdbc:h2:mem:l;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; }
    quantumStore q { adapter jdbcQuantum; config datasourceUrl = "jdbc:h2:mem:l;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver";
        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore"; config journalTable = "journal"; config valueTable = "vals"; }
} }
```
Quantum positions addressed by technical account number (QService): `quantumStore q { attribute Account.cash account Account.code; }` names the business account field; see `docs/quantum-account-numbers.md`.
**Performer and reference keys.** Use `repository member where (email == search.email) byEmail;` for a current performer fact and `repository ticket where (owner.email == search.email) byOwner;` for an association. Declare `index byAssignee(Ticket.owner)` beside the foreign key and index `Person.email` on its owner. A leading primary key also suffices. Joined keys accept `==` and `in`. Native and Spring MyBatis return ordinary rows with their read revisions. Nest emits local paths as correlated `EXISTS`. See [path rules and target limits](app-query-and-persist.md#query-a-performer-fact-or-a-reference-path-a-552).

A collection read keyed by its own elements: `optional repository rows where (key == rows.key) using store for update lockRows;` (`atomic query lockRows(Row[]);`; every primary-key column; each element read in place, ascending key order for the locks, missing keys stay unidentified; native + Spring, TS refuses), see `docs/app-query-and-persist.md`.
A `bind` to a check, calculate or query (also of another domain of the application) may be called inside `transaction { }`, also in a checked block, also a `for update` query: it runs on the block's connection, sees its writes and holds its locks to the block's end.
A repository where-term may compare a column with a named `const` of the same type instead of a parameter field: `repository rows where (groupCode == HOME and sequence >= FIRST) homeFrom;` with `const String HOME = "H"; const int FIRST = 2;` (String, number or boolean constants; not with `in`; there is no inline literal, declare a `const`).
Aggregate / history / summary = an S++ `query` service + SQL in APP (MyBatis), never a calculate over found rows:
`scope { local { query tots using mybatis "mappers/x.xml#totals" totalsFor; } }` (service `atomic query totalsFor(Account, Totals[]);`, `Role Totals short tot, tots {..}`). For the Spring target the mapper XML must live under the `--source` directory (e.g. `<source>/mappers/x.xml`); elsewhere the build fails with "unreadable APP MyBatis query mapper".

### Technical services (native Java)

Native Java and Spring MyBatis also support a [durable background insert](durable-async-service.md) through a named before hook on an ordinary single-row insert.

```app
technical services { entryPrimary; feeReplicas; }
intercept findEntry { before: entryPrimary; }
intercept findFee { before: feeReplicas; }
```

```phy
phy {
    technical service entryPrimary { implementation: "com.servpp.service.technical.PrimaryRead"; }
    technical service feeReplicas { implementation: "com.servpp.service.technical.postgres.ReplicaRead"; }
}
```

Use `intercept scenarios`, `intercept services` or named targets. Hooks run in declaration order in `before`, `after` and `failure`. A query (including implicit `find`) allows one `SELECT_READ_SOURCE` hook in `before`. Bind primary for read-your-writes and locking. Replica pools use [native pgJDBC and HikariCP configuration](tutorial/spp-tutorial.md#choose-a-read-source-for-one-query). Regenerate after each binding change.

Quantum updates and their delegates reject interception by default, including global matches. Observation requires `--allow-quantum-intercept` or `-Dspp.allowQuantumIntercept=true` and noncritical `QUANTUM_OBSERVER` hooks. Scenario observation stays outside this boundary.

## 2. Types and literals

| Type / literal | Notes |
|---|---|
| `int long boolean` (numbers: `decimal`) | ints `12`, `1_000`; decimals `0.5`, `3.0` (digits.digits); sign only on a const: `const int N = -1;`. Removed (`SPP_LEGACY_SYNTAX`): `short float double char BigInteger`, hex/octal/binary/`L`/`1e3`/`.5`/`'a'`, bit operators, `++ --` (write `x += 1`) |
| `String`, `String(10)`, `"x"` | `BLANK` is the abstract empty text (`x == BLANK`, `x = BLANK`, or `x.isBlank`, which is `x == BLANK`); APP decides padding |
| `decimal(15,2)`, `decimal(15,0,DOWN)`, `decimal(18,3)` (`BigDecimal` is `SPP_LEGACY_SYNTAX`) | declare scale and rounding on the field/local; plain `a / b` rounds once on assignment (default DOWN, with a warning) |
| `Date` (no zone) | dates use operators (section 3). Literal `Date("2026-12-10")` or `Date(2026, 12, 10)` (an invalid day is a compile error when constant, `SPP_DATE_INVALID` rejection at run time); `const Date Cutoff = Date("2026-12-31");`; `isDate(y, m, d)` tests parts. Keep a date in a `Date` field: the 8-digit-int helpers `isGregorianDate dateYear dateMonth dateDay dateEpochDay addUtcMonths` are `SPP_LEGACY_SYNTAX` (use `d.year`, `d.month`, `d.day`, `d + n months`) |
| `DateTime` (an instant, UTC, ms) | Literal `DateTime("2026-12-10T10:00:00Z")` (only this form: upper-case `T`/`Z`, optional `.S`–`.SSS`; a bad constant is a compile error, a bad text at run time rejects `SPP_DATETIME_INVALID`); `DateTime(d)` is midnight UTC of a Date; `const DateTime Launch = DateTime("2026-12-10T10:00:00Z");` (a `const Date` cannot be built with `DateTime(...)` or the reverse). Requests and replies carry it as that text; replies always `.SSS`. Stored as `timestamp(3) with time zone` (no APP column override). Inside array elements, nested participants and `DateTime[]` it is stored as the same text. In a filter compare the field itself (`legs[dep >= t]`); `legs[dep.date == d]` is refused (compare a range or loop). Not a primary key, unique index, business number or ordering key. Primary keys and unique indexes also exclude DateTime fields reached through a participant path; an index (unique or not) over a path through a collection or on an array (`Stamp.many.code`, `Stamp.tags`) is rejected for any type; declare it on the element's own table. Not in quantum services or push groups |
| `quantum long x` / `quantum decimal(16,0) x` | changed only by `->` |
| Optional numeric fields | `int? count;` `long? quota;` `decimal(15,2)? amount;` preserve null in requests, stored rows and `xs += {...}`. A supplied zero is present. `shelf.opt = shelf.blocks[blockNo == "9"].first.bonus;` keeps an optional destination empty when the optional field has no value or the filter matches nothing. The same rule applies to `.last`, projected `.first` / `.last`, and `.min` / `.max`. A conditional copies only the chosen branch, so `shelf.opt = shelf.flag ? block.bonus : 1.00;` can keep a missing bonus. Ordinary numeric destinations, including locals, take 0. A numeric local without an initializer starts at 0. Arithmetic and numeric comparisons also use 0 for a missing number. Hosted push groups follow the same rules for these selections. See [upgrade notes](app-query-and-persist.md#upgrade-note-for-empty-numeric-selections). APP can declare `nullable Rate.amount, Rate.quota;` for an unchanged model. |
| `T[]` | arrays of participants, numbers, Strings, enums |
| Enum member / convert | `Rej.BAD` and `Rej(text)`. Without a fallback, an unknown code is invalid and a missing input field stays null. |
| Enum with values | `Enum Period(int months, int days) { MONTHLY(1, 0), WEEKLY(0, 7) }`; `p.months` is that member's value (compile-time table, literals only; every member gives every value) |

## 3. Operators (there is no function library: text, dates and math are operators)

| Group | Forms |
|---|---|
| Arithmetic | `+ - * / %` `x ^ 2` (power, right assoc: `2 ^ 3 ^ 2` = 512; `x ^ 0.5` root) `x.ln` `x.abs` `(a - b).abs` `x.sign` `x.floor` `x.ceil` `x.roundDown(n)` `x.roundUp(n)` `x.roundHalfUp(n)` `x.roundHalfEven(n)` `x.clamp(lo, hi)` `e` `min(a, b)` `max(a, b)` `+= -= *= /=`. One receiver = member form; `abs(x)`, `floor(x)`, `roundDown(x, n)`, `x.round(n)`, `\|x\|` are `SPP_LEGACY_SYNTAX` |
| Compare / logic | `== != < <= > >=` `&& \|\| !` `c ? a : b` `a ~= b` (String, ASCII case ignored) |
| Membership | `x in arr` (numbers, Strings, enums) `s in t` (substring) `d in [d1, d2]` (Date, or DateTime `t in [a, b]`; inclusive; numbers: `n >= 1 && n <= 5`) |
| Constant set | `x in {A, B, C}` and `x not in {A, B, C}`: elements are enum values (`Phase.SAVED`), literals or named constants of x's type; mixed types or non-constants are compile errors; emits an equality chain |
| Array filter | `lines[status == Status.OPEN]`: inside `[]` a bare name is an element field, and a path of single-valued participant fields may follow it (`lessons[slot.start >= lesson.slot.end]`, `slot.room.code`; reads like `m.slot.start` in a loop, so guard with `slot != null &&` where the loop would; a path through a single-valued participant that is not set rejects with `PARTICIPANT_MISSING`, the last field unset reads as no value); a path through an array, a property at its end (`slot.on.year`) or a first name that is also a local or participant is an error; `==` is the only equality (`=` is an error), the condition must be boolean; a local with the same name as an element field is a compile error |
| Filter terminals | `.first` `.last` (null when nothing matches) `.exists` `.empty` `.length`; `lines[cond].first.code` is the field of the first match or no value; a path through a middle participant that is not set rejects `PARTICIPANT_MISSING`; a participant saved in a local from `.first`/`.last` is empty when nothing matched: test `!= null` first, or the path through it rejects `PARTICIPANT_MISSING` |
| Projection, aggregates | `lines.amount` (array of the field), `lines[cond].amount.sum` (exact decimal, 0 when empty), `.min` `.max` (no value when empty: guard with `.exists`); array members win over an element field of the same name; every chain is one loop, no intermediate array |
| String | `s<i>` one char `s<i:j>` i inclusive to j exclusive `s<:j>` `s<i:>` `s.length` `a + b` `s.isAsciiDigits` (one or more ASCII digits, including leading zeros) `s.isDigital` (also accepts `-12.50`) `#s` (text as number) `s.isBlank` `s.lower` `s.upper` (ASCII A-Z/a-z only, like `~=`; other characters unchanged; unset text is ""); `isAsciiDigits(s)` and `parseUnsignedInteger(s)` are `SPP_LEGACY_SYNTAX` (use `s.isAsciiDigits`, then `#s`) |
| Date | `d + 5 days` `d - 2 months` `d + 1 year` `(b - a) / 1 day` (or `month`, `year`) `d.monthEnd` `d.monthStart` `d.yearEnd` `d.daysInMonth` `d.year` `d.month` `d.day` `d.dayOfWeek` `d.isLeapYear` `"on " + d` |
| DateTime | `t + 90 minutes` `t - 2 hours` `t + 30 seconds` `t + 1 day` `t + n hours` (whole n, else `SPP_DATE_AMOUNT`) `(b - a) / 1 minute` (`second`, `hour`, `day`, `n minutes`; floors, so a `b` 61 seconds before `a` gives `-2` minutes; `Date` division keeps truncating toward zero) `== != < <= > >=` `t in [a, b]` `t.date` (the UTC day; `t.date.year` for parts). No months/years, no `t.hour`, no `"at " + t`, no `t += 1 hour` (write `t = t + 1 hour`), no Date/DateTime mixing (write `t.date` or `DateTime(d)`); leaving 0001–9999 rejects `SPP_DATE_RANGE` |
| Array | `xs.length` `xs += {amount: 5, code: "FEE"}` (new element, other fields default, quantum 0) `xs += x` `xs -= x` `x.copy` (snapshot; `copy(x)` and `append(xs, x)` are `SPP_LEGACY_SYNTAX`) `for (Line l : xs) { }` |
| Ordered element key | The order key of an element is fixed while it is in an ordered collection: `xs -= x; x.key = k; xs += x;`, in one body. Assigning it otherwise is `ORDER_KEY_ASSIGNED` (checked by the receiver's type, since the compiler cannot see which collection holds an element). Allowed: a new element before it is added (`Item m = new Item(); m.key = k; xs += m;`, or `xs += {key: k}`), and the take source of an added copy. A Role played by the element type counts as the element. A key the storage allocates on `+=` (APP `number(T.key, ...) place`) is not an assignment. Every path counts (`break`, `continue`, switch fall-through); assigning a whole participant parameter through a take (`item = ticket;`) writes every fact it maps, nested ones included, and replacing a whole collection parameter (`rows = xs;`) writes into its existing elements. A participant fact assigned through a path (`p.f = v;`, the selected-member slot) moves the reference only; the member it held keeps its key and position. |
| Participant fact | `p.f = v` (a participant assigned to a participant fact) points `p.f` at `v` on every target. The old object is untouched; a later write through `p.f` changes `v`. Write `p.f = v.copy` for a snapshot. When the right side finds nothing (`p.f = xs[c].first`), `p.f` becomes empty. References may form a cycle while a scenario runs (`a.peer = b; b.peer = a`). A reply (and a trace) cuts it where it closes: written depth first, a fact whose value is an object already on the path is left out (`a` is written with `peer: b`, and `b` there without its `peer`); an object reached twice on different paths is written in full both times. A stored participant must not hold one: storing it fails inside the transaction with `PARTICIPANT_REFERENCE_CYCLE` (status 500) and nothing is stored; break the cycle first (`b.peer = xs[c].first`) or store the key instead of the object. `.copy` of a cycle copies the cycle |
| Flow in a calculate | `long n = 0;` `Line l = new Line();` `if else while for switch break continue` |

`s<i>` and `s<i:j>` are **String substring operators** (zero-based code points; out of range rejects `SPP_TEXT_RANGE`; strings are not arrays and arrays have
no slice). Write a space in `s<i> == t`. `#s` rejects `SPP_TEXT_NOT_NUMBER` for invalid input. Guard it with `s.isDigital` for decimals or `s.isAsciiDigits` for digits only. Null and empty strings fail both checks. `d + 5` (no unit), `5 days + d`,
`d += 5 days` are errors. String and date operators are compile errors in quantum amounts.
**Positional index**: `xs[i]` and `xs[i].f` read the element at position `i` (from 0). The brackets hold a filter when the expression is boolean (`xs[status == OPEN]`) and a position when it is a number (`xs[0]`, `xs[page.at + 1]`); the position cannot use element fields. A position outside the array (or not an integer) rejects `SPP_ARRAY_RANGE`: test `xs.length` first. `xs[i] = v` is not supported.

## 4. Data idioms

| Need | Write | Not |
|---|---|---|
| Project a participant | `take Account as View { mapsame; }` then `View v = account;` | `v.code = account.code; v.owner = account.owner;` |
| Rename / compute while mapping | `take Req as Account { String code = acctCode; }` `take Account as Line { mapsame; debit = dir == DEBIT ? amt : 0.00; }` | hand copies |
| Capture / restore a scalar | `take Account as Image { mapsame; }` `take Image as Account { mapsame; }` then `image = account;` / `account = image;` | field copies |
| All source facts + own | `take Funds as Wallet { takeall; quantum long amount; }` | |
| Append a line | `page.lines += {debit: 1.00};` | `Line l = new Line(); l.debit = 1; page.lines += l;` |
| Append a projected object | `Line line = account; page.lines += line;` | |
| Participant path through an unset link | `deal.owner.parent.level` rejects `PARTICIPANT_MISSING` when `owner` or `owner.parent` is not set (read or write; the last field unset is no value, a `!= null` test and `.first` keep their behaviour); `Org o = orgs[...].first; o.parent.level` rejects when no element matched, so test `o != null` first; inside a quantum update paths are not checked this way and an empty link fails as it always did | |
| Nested selection in a native local | `Book picked = shelf.bins[slot == 1].first.books[rank == 2].first;` Each selection keeps its element type. | |
| One element by key | `Item hit = items[acct == "A"].one;` (exactly one, else rejected; quantum endpoint) `items[acct == "A"].first` `.last` (no value when none) | search loop, `pick` (`SPP_LEGACY_SYNTAX`) |
| Scenario that only calls one calculate | `Scenario applyPromotion = flatPercentItemTotal;` (same domain, takes the calculate's parameters; still a scenario) | `Scenario s(A, B) { calc; }` wrapper |
| Keys from other participants | `findAccount by Selection, Pub;` (keys flow through `take`; APP declares the primary key) | setting key fields by hand |
| Constant key | `findAccount by Selection, Pub.edition = CUR;` (left of `=`: a scenario participant, or the result's own column: the receiver, its type or the type it is taken from, e.g. `findReadLink by req, LinkRecord.slot = READ;` with `take LinkRecord as ReadLink { takeall; }`, also with a receiver `findLinkRecord(checked) by req, LinkRecord.slot = W;`) | positional keys |
| Absent / present | `require(!payment, Rej.EXISTS);` `identify(account);` (scenario) | one-line presence checks |
| Persist | `transaction { insertPayment; updateAccount; deleteAccount; }` | SQL, DB calls |
| Null / default | `x == null` and `x != null` also work in filters. For `decimal(15,2)? amount;`, `xs[amount != null]` includes zero and excludes missing amounts. An omitted ordinary numeric field defaults to 0. An unset boolean defaults to false. An omitted participant list is empty. | |
| Unset lists and numbers | A list or number a request leaves out is not null: `for` over an unset list runs zero times, `+=` on an unset ordinary number reads it as 0, also on a nested participant (`bag.pivot.load += 3`) and in list elements. Native, Spring and TypeScript targets agree (fixture `unset-fields`). A nullable `decimal(15,2)?` stays null. | |
| Call a calculate per element | `for (Item i : cart.items) { priceItem(i); }` (a call without an argument list binds only the caller's own parameters, by type; a loop variable is not a parameter, so pass it) | `priceItem;` inside the loop (`Calculation participant binding missing or ambiguous`) |
| Total over two list levels | `for (Item i : cart.items) { cart.fees += i.details[kind == Kind.FEE].total.sum; }` (a projection reads a scalar field of a one-level array; `cart.items.details[..]` through an array-valued field is not supported) | `cart.items.details[kind == Kind.FEE].total.sum` |
| Rejection code | `require(c, Rej.BAD)` or an enum value `require(c, req.code)` | `require(c, "BAD")` (rejected) |

## 5. Quantum

- `a -> b : x` is the **only** way to change a quantum field; `=`, `+=`, `++` on one is a compile error (`P0-a`).
- `->` is legal **only inside a `quantum update`**: not in a calculate (`QUANTUM_TRANSFER_IN_CALCULATE`), not in a scenario (syntax error). A calculate computes
  the amounts into facts; the quantum update moves them; the scenario calls it inside `transaction { }`.
- Keep the transaction short. Compute inputs before entering it. On each path through a transaction, a `calculate` may run only after the last
  `quantum update` (`CALC_BEFORE_QUANTUM` warns by default and becomes an error with `-Dspp.rule.CALC_BEFORE_QUANTUM=error`). Checks and query reads may precede the update. For example,
  `price; transaction { move bounds { origin.cash: [0, null]; }; summarize; }` prepares the amount outside and calculates the summary inside.
- A guard or empty loop can skip every transfer. A native update then makes no booking. An independent failed check still rejects the command.
- A native top-level `check(...)` in a quantum update can use a local threshold computed in the body. It sees the final balances before booking.
- Multi-leg = several transfers, one per line (see the domain above). There is no multi-leg syntax.
- **A quantum update holds only transfers, the control flow that selects them (for-each, if, switch, break, continue, picks), block-local variables and `new` rows that are transfer endpoints**. Writing a request/report/entity fact, appending a line, a `new` row no transfer reaches or a call there is `QUANTUM_UPDATE_STATEMENT`: compute those facts in a calculate before the transaction or after the update. (A migration warning until the corpus is migrated, with legacy running reads for such a body; `-Dspp.rule.QUANTUM_UPDATE_STATEMENT=error` makes it an error.)
- **Compute the amount before the transaction.** In the ledger example, `planSweep` reads the destination balance and writes `plan.sweepAmount` before settlement. Reading a position the same update transfers to derive an amount or select a leg triggers compile error `QUANTUM_AMOUNT_READS_POSITION`. The rule follows block-local variables and applies inside APP push groups. The migration flag is `-Dspp.rule.QUANTUM_AMOUNT_READS_POSITION=warning`.
- **One update is one command.** Permitted position reads in amounts, guards and local initialisers see the opening value. Block-local variables keep their current values. The legs net as one group, and bounds apply to the net result. A top-level `check(expr)` evaluates the result after staging the legs. A subsequent scenario step can read the settled balance.
- Every debited position needs a call-site bound: `bounds { origin.cash: [0, null]; }` (`[null, null]` = unlimited), else `SPP_QUANTUM_BOUND_REQUIRED`. This also covers a source reached through a pick (`Slot s = slots[code == k].one; s.pieces -> ...`, bound `slots.pieces`) or a longer graph path (`desk.slot.pieces`, `asks.receive.balance`): the bound names that path, is enforced on the position it reaches (overdraft = `QUANTUM_BOUND_REJECTED`, nothing moves). A read-compute-transfer step is replayed after that rejection within the `@optimisticRetry` budget (section on optimistic retries).
- Native played roles can alias a stored position. Their deltas net against one opening value. A skipped transfer does not require its missing scalar player. Targets (native, Spring, TypeScript) do the same for a skipped branch: only a transfer that executes needs its players identified (TypeScript identifies a leg only under the guards of the transfers that use it). `take Account as View { mapsame; }` copies the current value of a quantum fact to a plain Role fact of the same name and type (never the reverse: `held = account;` through a take that would map a quantum source fact onto a quantum Role fact is a compile error, because a quantum fact of a Role is a position of its own player, not a value; leave it out of the take or map it to a plain Role fact). Composite-key players work on every target, TypeScript included (lookup, lock, settlement legs).
- One position reached by several paths in a call: every declared interval applies, the highest lower and lowest upper bound win, whatever the declaration order.
- Idempotency on the JDBC store: same request key + same request (versioned SHA-256 fingerprint) replays the saved receipt; same key with a changed amount expression, operand or bound = `IDEMPOTENCY_PAYLOAD_MISMATCH`, nothing applied.
- Two positions of one entity = two Roles of it. The same endpoint on both sides is an error; different fields of one object are fine (`origin.cash -> origin.hold`). Two endpoints that resolve to the same stored position at run time are rejected with `QUANTUM_SELF_TRANSFER`, even for amount 0 (an aggregate update may net such a leg to zero when it also moves between distinct positions).
- Collections: `quantum update moveSlip(Slip, Giving[], Receiving[]) { for (SlipLine l : slip.lines) { Giving s = givings[owner == slip.giver && kind == l.kind].one; Receiving t = receivings[owner == slip.taker && kind == l.kind].one; s.pieces -> t.pieces : l.units; } }`
  with APP `scope { local { quantum resource(ledgerResource, Slot.pieces) moveSlip; } }` (`take Slot as Giving; take Slot as Receiving;`).
- **Across domains** (one shared quantum store): the provider domain owns the position. The consumer declares a field-less role and plays it in APP, then
  finds it and uses its fields as endpoints, so one update moves both domains' quanta and is conservation-checked as a whole:
  SPP `Role CardBalance; take Payment as CardBalance { mapsame; }` `findCardBalance by Payment;` &nbsp; APP `play CardBalance by cardledger.CardBalance { accountId = accountId; fees = fees; }`
  (verified in spp-credit-card: `check --source src --environment testing`, 12 domains, 77 scenarios).
- **Rollback and reversal (冲正)**: no undo log, no two-phase. On failure the runtime reverses the executed transfers. A *business* reversal is its own
  quantum update with the arrows flipped: `quantum update payBack(Origin, Dest, Transfer) { dest.cash -> origin.cash : transfer.amount; }`.
  The JDBC journal stores the limits of each settlement and an automatic reversal is checked against them; an older journal row without limits is refused with `ORIGINAL_BOUNDS_MISSING`. Upgrade a PostgreSQL journal first: `docs/quantum-journal-postgresql-upgrade.md`.
- **Push group array parameters (APP `push group G services ...;`)**: a member may take a one-dimensional array of per-call values (`Plan[] plans`: elements without a primary key or quantum field; fields are numbers, decimals, booleans, enums or text). The array is read-only: reading `p.take`, filtering `plans[...]`, `.first`/`.last` work; writing an element field, writing through a local that names an element, appending to or replacing the array, or passing it to a calculate that writes it is refused with `PUSH_GROUP_CODEGEN_UNSUPPORTED` naming the member and the array (read the field values you need into number, decimal, boolean or text locals and work with those, or keep the member out of the group). A local of the element type that is set from the array or an element anywhere in the member (any branch, any loop pass) counts as the element. In a push group a calculate's array parameter takes only a per-call array or a filter of one; a resident collection such as `account.notes` passed to it is refused. Also refused in a push group: a `DateTime` element field, a two-dimensional array, an array on a scheduled member. One pushed call's JSON request body is limited to 1 MiB (about 0.75 MiB of encoded input); a larger call fails before it runs (technical error, state unchanged). A local run has no such limit.
- **OpenAPI tags (APP)** group operations by domain. Use `@parameter(tag="Payments") { payInvoice; }` to override the group in Spring, Nest and native OpenAPI. The optional `tag` key can accompany `method` and `path`.
- **Several routes for one scenario (APP)**: list the scenario in more than one `@parameter(...) @payload(...) { s; }` block; each block is its own operation (path, method, tag, request/response projection) on native, Spring and Nest. The first block is the primary one (its projection shapes `.spptest` replies). A further block needs an explicit `path` and `@payload` request on Spring/Nest. Two blocks with the same method and path on one scenario are a compile error. A projected route may target a scenario with a collection participant (`EntryView[]`): it starts empty and the scenario fills it.
- **Spring (`spring-mybatis`) and TypeScript (`ts-nest`) targets** lower transfers, `if`, `each`, `pick`, blocks and top-level `check(...)` inside a quantum update. Both enforce the amount-reads-position rule and use the quantum snapshot rule opening values for supported balance reads. Each update has its own net bounds. A failed post-transfer `check` produces `QUANTUM_CONSTRAINT_REJECTED`. Spring also rejects a balance-dependent amount inside a collection loop. Move calculations and ordinary fact writes to scenario steps outside the update. Composite foreign keys, composite-key transfer legs and several repositories on one datasource work (`docs/design/emit-typescript-nest.md`).

## 5b. Native tests (`.spptest`)

- Repeating `given Entity key { ... }` in one native test replaces the earlier quantum value for that key, including an explicit zero, on the local journal. Against a quantum service (central) a repeat with the same value does nothing and a different value is `QUANTUM_FIXTURE_REPLACEMENT_UNSUPPORTED: <attribute>/<key>`.
- `number(Role.field, "P")` goes on the service that appends the member (`x.coll += m`), not on the implicit update `updateX`, which appends none (`APP_MEMBER_NUMBER`).
- A stored collection member (default `SPP_<ROLE>` table) is identified by its array, owner and key: `Block[] blocks ordered by blockNo unique` needs blockNo unique per owner only, in every array that holds it (`MEMBER_KEY_NOT_UNIQUE`). One member in two arrays at once (`holds += h; queue += h;`) needs `number(Hold.eventNo, "P")` or an APP key (`SHARED_MEMBER_GLOBAL_KEY_REQUIRED`). Remove-then-add moves a member (quantum values zero). With `number(...)`/APP key the key is system-wide and reuse under another owner is `MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS` (native, Spring and TypeScript). A member read from storage in the same call is never refused.

- **Collection participant in a unit test**: `given bands [ { code = "A"; rate = 1.35 }, { code = "B"; rate = 1.50 } ];` gives one object per element, with the same value syntax as `fake` (`cases` values may appear inside the elements; a trailing comma and `[]` are allowed). An object for a collection participant is an error (`participant bands is a collection: use [ ... ]`), so is an array for a scalar one (`participant quote is not a collection`), an array holding anything but objects, and a second `given` of the same array participant (`repeated given bands`; the arrays are never merged). A functional `given Entity key` takes one object per key. Native, Spring and TypeScript. Assertions on a field of a participant after the rule ran (`expect shopOrder.subtotal == 120`, `expect goodss.size == 1`) work on all three targets. A test that needs a capability only one target has goes in a directory the other targets are not given (the petstore pom keeps a `src/test/spp-native` execution for such tests; that directory is empty now, and all petstore tests, merchant-funds included, live in `src/test/spp`).
- **Technical keys in a unit test**: a participant of a quantum update whose APP table has a technical (platform) primary key (`primarykey notnull String merchantRowId;`) gets a test key (`T1`, `T2`, ... in the order of the service signature; numbers for a numeric column; the bare number when a text column is too short for `T1`), so a unit test of a quantum update names only business facts. Only unit tests of quantum services key participants (a unit test of an `atomic calculate` keys none). The sequence restarts at 1 in every test and every `cases` row; a participant the test does not `given` is keyed too. A true business gap (a quantum position with no key at all) is still the `Quantum object identity ... is incomplete` rejection; a collection participant gets no test key. A participant with a technical key is always named by its test key, even when the test also gives an index field or its identity (`given merchant { customerNumber = "M-1" }` is still `Merchant "T1"`); a leg naming a key no participant has (`Merchant "M-1"`) fails when the test runs. Native, Spring and TypeScript read the same `.spptest` the same way: Spring and TypeScript key such a participant by its performer identity, so their emitted test checks the leg against the identity the participant has in the test (the identity the test gives, else the test key written into the identity field; the field stays unset, as on native, when the test or the service reads it). Spring needs the role played by one performer with a String identity (a technical-key table without one stays `SPRING_TARGET_UNSUPPORTED`).

- `domain d; application app;` then `test "name" scenario s { request { x = { f = 1 } } expect accepted; }`. A plain domain test requests scenarios of its own domain only.
- **Journey across domains**: when the application deploys several domains, one test may `request other.scenario { .. }` for any domain of that deployment; cross-domain
  calls then run for real (a `fake other.query returns { .. }` still wins for the call it names), and `expect Entity "key".field == v` reads entities of any domain.
  A domain not deployed in the test's application is refused (`is outside the test domain`).
- A `take` used as a value (`dup = src;`, `Dup copy = src`) copies array, list and model facts by value on every target (native, Spring, TypeScript): changing the copy, in place or with `+=`, never changes its source, and a later find of the source never changes the copy. Scalars and single enums are plain values. This is not about a Role played by take: its stored collections alias the player row's collections.
- A played role (`play R by Entity { .. }`) takes codes only for the enum fields it maps; unmapped uncoded enums of the player stay with the player.
- Native, Spring and TypeScript bind same-named model, array and enum facts from the provider's wire representation to the consumer's types. An incompatible fact fails the cross-domain read.
- A field-less role played from **another domain** does not inherit a collection (`Block[] blocks`) whose element type the consumer domain does not declare: the consumer model could not name it. Mapping such a collection in the play is `PLAY_COLLECTION_FIELD_UNSUPPORTED`, and a calculate reading it gets the same hint; reach it through a service of the owner domain. Other collections, and every collection of a same-domain play, are inherited as before.
- A same-domain played role may use the built-in `update<Role>` (insert and delete stay refused): the mapped facts are written back to the player's own row in the same transaction, other player facts are kept. Errors: the play must map the player's primary key; a scenario may not also update or delete that player (two writes to one row). Mapped enums need codes. Spring and TypeScript support APP role plays within a local application.
- A role played by an entity of **another domain** always reads (and transfers on) the declared provider's table; a same-named entity table of the consuming domain is never used in its place. A played participant collection is not supported and is rejected.

## 6. Service call rules (compiler-enforced)

- Only the front end calls scenarios; a scenario never calls a scenario (`Scenario b cannot call Scenario a`); no helper scenarios.
- A scenario calls atomic services. Atomic services never call each other **except calculate calls calculate** (a check calling a calculate is `[service-call]`).
- No independent read in a loop: read the set with an array query, loop in a calculate (`[data-access]` for a query in a calculate loop). Scenario loops are only bounded and dependent: `for (x : items, max N) { .. }` where each step decides whether the next one runs (a cursor, a stop flag, a check on what was read); `while` in a scenario stays an error.
- No bare DB operation, in-domain or cross-domain: all reads/writes go through the owning domain's atomic service or implicit CRUD.
- `require` belongs in `atomic check`; a calculate may not `require`. A quantum update takes only `check(expr)` on a quantum attribute (`check(origin.cash >= 0);`), not `require`.
- Aggregates are queries (section 1). Serial numbers, packed-code slicing and display text belong to APP/PHY, not SPP.

## 7. Reserved words and rejected names

Keywords are contextual: every keyword (`domain const Enum Entity Reference Role Contract from business String short take as takeall mapsame Scenario serial parallel atomic quantum query check calculate update insert delete require if else while for switch case default break continue new transaction REQUIRED REQUIRES_NEW NESTED identify bounds other boolean char DateTime int long float double decimal BigDecimal BigInteger`) is a legal field, local, member (`x.update`), enum value and argument name. A keyword still starts a declaration or statement, and keeps its meaning in a type position (`int x;`), so a type or service cannot be named after one.
Still reserved: `null true false` (literals), and a field named `class`/`Class` (its Java accessor `getClass()` would override `Object.getClass()`). Also contextual: `in by first last pick unique fail self readonly ordered retire prefab when and play day days month months year years Date length abs ln sign key max`.
Names are escaped for the target (Java, TypeScript) and quoted for SQL, so `limit order group user value select table` and similar SQL words are fine as field names.
`id`, `version` and any name ending `Id`/`ID` (also `rowKey rowId requestId recordId`) without a business meaning give the warning `SPP_TECHNICAL_FIELD_NAME`; the build continues. Give one to silence it:
`business("Transaction number from the channel") String transactionId;`. Technical identity and versions belong in APP/PHY.

## 8. Common mistakes: do instead

| Wrong | Right |
|---|---|
| "S++ has no substring" | `s<i>`, `s<i:j>`, `s<:j>`, `s<i:>`, `s.length` |
| "`s<i:j>` is an array slice" | String operator; arrays have no slice |
| `substring(s,1,3)`, `s.size()`, `Math.pow(a,b)` | `s<1:3>`, `s.length`, `a ^ b` |
| field-by-field copy between participants | `take ... { mapsame; }` and `View v = account;` |
| `Line l = new Line(); ..; xs += l` for a literal line | `xs += {f: v};` |
| `a -> b : x` in a calculate or a scenario | put it in a `quantum update` |
| `x.key = k;` on an element of `T[] xs ordered by key` | `xs -= x; x.key = k; xs += x;` in one body |
| `account.cash += 5;` / `= 5;` | `a.cash -> b.cash : 5;` |
| scenario calls scenario; check/update calls a service | one scenario composes atomics; only calculate calls calculate |
| query in a calculate loop; `while` in a scenario | array query in the scenario, loop in a calculate |
| independent per-row read in a scenario loop | array query before the loop |
| scenario loop with only writes or only calculations | array update; loop in a calculate |
| scenario loop in a SAGA/TCC or mixed-mode transaction (v1) | a LOCAL, XA or AT transaction around the loop |
| typed loop variable in a scenario: `for (Line line : batch.lines, max 20)` | `for (line : batch.lines, max 20)` |
| `f(Account a)`, `f(Account, Account)` | `f(Account)`; second one = second Role. Writing a stored collection through that Role (`takeall`, or `mapsame` without a table of its own) or an array element is not supported yet (`STORED_COLLECTION_OWNER_UNSUPPORTED`). |
| `require(c, "text")` | `require(c, Rej.CODE)` |
| `pick xs by k = v`, `pick first/last ..` | `xs[k == v].one` `.first` `.last` |
| `TypeName.field` (`Account.balance`) for a participant | the short name: `account.balance` (`SPP_LEGACY_SYNTAX`) |
| `n in [1, 5]` for numbers | `n >= 1 && n <= 5` |
| `String transactionId;`, `int version;` (warning) | `business("..") String transactionId;` or move to APP/PHY |
| expecting `p.f = v` to copy `v` into the participant fact | `p.f = v.copy` |
| scenario `view` next to `Role View` | names differing only in first-letter case clash: rename |
| service `priceBand` next to `enum PriceBand` | a service and a type whose names differ only in the case of the first letter clash: choose distinct names |
| `whole = total / n * n;` to round down to a multiple of `n` | a division yields a decimal, so the product does not truncate; assign the quotient to a `decimal(p,0,DOWN)` local first, then multiply |
| aggregate as calculate over found rows | `atomic query` + APP `query .. using mybatis` |
| APP `schedule round(group, reserve) after record;` where `Reserve` has a primary key and a quantum field but no `group value` (`RESIDENT_SOURCE_MISSING`, push and non-push alike; the old implicit form is removed) | add the line the error names: `group value Book Reserve on Group.book;` (Owner = the one trigger parameter whose single primary key locates the resident; several candidates: the business chooses; in a push group both the owner key and the resident's key must be `String` or an enum, `PUSH_KEY_NOT_STRING`) |

### Native played queries

- A local repository returning a role array uses its mapped player's indexed table. A declared `take` can supply a cross-domain query Reference.
- For MyBatis, select every directly mapped player key. The generated query fills mapped quantum fields from the ledger for a single APP player.
- A persist-only domain can use `transactions { default at resource records; }`. See [query and persist](app-query-and-persist.md).

### Spring MyBatis

An explicit `persist entry insert keys (no) number(entry.no, "EV") createEntry;` assigns missing numbers before key validation. A played integral quantum balance can use a composite player key. Map each key column. See [Spring generation](design/emit-spring-mybatis.md).

### TypeScript Nest

| Construct | LOCAL target support |
|---|---|
| Explicit collection writes | `persist rows upsert`, `insertIfAbsent` and `delete` use each row's full primary key in one transaction. No `compareVersion` is required. |
| Quantum endpoint keys | Scalar and composite keys support boolean parts. A cross-domain APP `play` in one application maps every key part of the stored player. |
| APP insert numbering | `number(row.code, "RC")` on an explicit `persist ... insert` fills a missing or blank direct business String field before validating keys. |
| MyBatis mapped queries | Static `<select>` with bound `#{...}` parameters. Express `<if>` as a SQL predicate and inline `<include>` fragments. |

### Optimistic retries

Native, Spring MyBatis and TypeScript Nest replay an eligible serial step after its transaction rolls back with `PERSISTENCE_VERSION_CONFLICT`. Each attempt rereads the rows, recomputes the plan and runs the transaction again. An insert rejection (`PERSISTENCE_ALREADY_EXISTS`) ends the step without replaying its reads or hooks. A step that ends at a quantum transfer is also replayed after that transfer's own `QUANTUM_BOUND_REJECTED` (an amount computed before `transaction { }` from a stale read is recomputed); a `require`/check naming that code is not replayed, and exhaustion returns the last rejection. APP `@optimisticRetry(retries="3") { }` sets the retry budget after the initial attempt (three by default, zero disables replay). Map the technical error on exhaustion with `@rejectionStatus(PERSISTENCE_VERSION_CONFLICT="409") { }`. See [query and persist](app-query-and-persist.md#optimistic-conflicts-in-serial-steps-a-556) for transaction scope and versioned writes.

### Named test replies (native)

In a functional `.spptest`, write `request { ... } as opened;` and use `reply opened.order.id` in a later request or comparison. Each name denotes a snapshot local to one test. Duplicate and forward references are compile errors. Plain `reply.order.id` still uses the latest response. Spring and Nest test generation currently reject named replies.
