# S++ 语法速查表 (authoritative syntax cheat sheet)

The 26.12 changes for A-464 cover nullable numeric fields and explicit enum fallbacks.
Date literals, enums with values, `s.isBlank`, set literals, `.empty`, filter `.length` and `.sum` are available.
Earlier examples were checked on 2026-12-13 on `ngr/main` at `392a7070` with `fix/decimal-unset-reads-zero`
(inside a minimal domain; `Account` etc. stand for your own types). **Anything not on this sheet is unverified: do not guess; grep `docs/`
or ask.** If a construct here stops compiling, fix this file (`docs/spp-cheatsheet.md`).
Check: `java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar check --source <dir>` (add `--environment <env>` for multi-domain
sources); `spp-basic explain <CODE>` explains a diagnostic.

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
| Keyed read | `findAccount by Req;` `findX by A, B.field = CONST;` `findAccount by Account.code = "X";` `unique findAccount by Req else Rej.BAD;` |

Parameters are **types only**: `f(Account, Req)`; the body uses the short name (default lowerCamel type name; arrays add `s`).
`f(Account a)`, `key Account a` and `f(Account, Account)` are compile errors: model the second participant as a Role (`take Account as Dest;`).
A scenario that updates needs a `Contract` participant. A scenario cannot loop. Service and type names that differ only in the case of the
first letter clash (`view` vs `View`).

**A complete minimal domain (all three files compile together):**

```spp
domain ledger;
Entity Account { String code; String owner; quantum long cash; quantum long hold; }
Role Origin short origin;   Role Dest short dest;
take Account as Origin;     take Account as Dest;
Contract Transfer short transfer { long amount; }
quantum update move(Origin, Dest, Transfer) {
    origin.cash -> dest.cash : transfer.amount;
    dest.hold -> origin.hold : transfer.amount;      // one debit, many credits = several transfers
}
Scenario transferCash(Origin, Dest, Transfer) {
    transaction { move bounds { origin.cash: [0, null]; dest.hold: [0, null]; }; }
}
```
```app
domain ledger;
application basicLedger { environment develop { deploy ledger; transactions { mode: LOCAL; resource: ledgerResource; } } }
tables entities { table ACCOUNT(Account) { primarykey(Account.code); index byOwner(Account.owner); } }
// Indexes are exactly the declared ones (no per-column index is derived from a composite one); declare what a query needs.
// Table keys also: concurrency: snapshot;  readCache: invocation|caffeine|valkey;  storage: fillfactor=70, autovacuum_vacuum_threshold=200;  (storage = PostgreSQL table parameters, whitelisted; PHY quantumStore: config valueTableStorage/journalTableStorage = "name=value,...")
transactions { default at resource ledgerResource; }
scope { local { repository account where (code == account.code) using records findAccount; } }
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
**Performer and reference keys (A-552).** Use `repository member where (email == search.email) byEmail;` for a current performer fact and `repository ticket where (owner.email == search.email) byOwner;` for an association. Declare `index byAssignee(Ticket.owner)` beside the foreign key and index `Person.email` on its owner. A leading primary key also suffices. Joined keys accept `==` and `in`. Native and Spring MyBatis return ordinary rows with their read revisions. Nest emits local paths as correlated `EXISTS`. See [path rules and target limits](app-query-and-persist.md#query-a-performer-fact-or-a-reference-path-a-552).

A collection read keyed by its own elements: `optional repository rows where (key == rows.key) using store for update lockRows;` (`atomic query lockRows(Row[]);`; every primary-key column; each element read in place, ascending key order for the locks, missing keys stay unidentified; native + Spring, TS refuses), see `docs/app-query-and-persist.md`.
A `bind` to a check, calculate or query (also of another domain of the application) may be called inside `transaction { }`, also in a checked block, also a `for update` query: it runs on the block's connection, sees its writes and holds its locks to the block's end.
A repository where-term may compare a column with a named `const` of the same type instead of a parameter field: `repository rows where (groupCode == HOME and sequence >= FIRST) homeFrom;` with `const String HOME = "H"; const int FIRST = 2;` (String, number or boolean constants; not with `in`; there is no inline literal, declare a `const`).
Aggregate / history / summary = an S++ `query` service + SQL in APP (MyBatis), never a calculate over found rows:
`scope { local { query tots using mybatis "mappers/x.xml#totals" totalsFor; } }` (service `atomic query totalsFor(Account, Totals[]);`, `Role Totals short tot, tots {..}`). For the Spring target the mapper XML must live under the `--source` directory (e.g. `<source>/mappers/x.xml`); elsewhere the build fails with "unreadable APP MyBatis query mapper".

### Technical services (native Java)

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
| `int long boolean` (numbers: `decimal`) | ints `12`, `1_000`; decimals `0.5`, `3.0` (digits.digits); sign only on a const: `const int N = -1;`. Removed (`SPP_LEGACY_SYNTAX`): `short float double char BigInteger DateTime`, hex/octal/binary/`L`/`1e3`/`.5`/`'a'`, bit operators, `++ --` (write `x += 1`) |
| `String`, `String(10)`, `"x"` | `BLANK` is the abstract empty text (`x == BLANK`, `x = BLANK`, or `x.isBlank`, which is `x == BLANK`); APP decides padding |
| `decimal(15,2)`, `decimal(15,0,DOWN)`, `decimal(18,3)` (`BigDecimal` is `SPP_LEGACY_SYNTAX`) | declare scale and rounding on the field/local; plain `a / b` rounds once on assignment (default DOWN, with a warning) |
| `Date` (no zone), `DateTime` | dates use operators (section 3). Literal `Date("2026-12-10")` or `Date(2026, 12, 10)` (an invalid day is a compile error when constant, `SPP_DATE_INVALID` rejection at run time); `const Date Cutoff = Date("2026-12-31");`; `isDate(y, m, d)` tests parts. Keep a date in a `Date` field: the 8-digit-int helpers `isGregorianDate dateYear dateMonth dateDay dateEpochDay addUtcMonths` are `SPP_LEGACY_SYNTAX` (use `d.year`, `d.month`, `d.day`, `d + n months`) |
| `quantum long x` / `quantum decimal(16,0) x` | changed only by `->` |
| Optional numeric fields | `int? count;` `long? quota;` `decimal(15,2)? amount;` preserve null in requests, stored rows and `xs += {...}`. A supplied zero is present. APP can declare `nullable Rate.amount, Rate.quota;` for an unchanged model. |
| `T[]` | arrays of participants, numbers, Strings, enums |
| Enum member / convert | `Rej.BAD` and `Rej(text)`. Without a fallback, an unknown code is invalid and a missing input field stays null. |
| Enum with values | `Enum Period(int months, int days) { MONTHLY(1, 0), WEEKLY(0, 7) }`; `p.months` is that member's value (compile-time table, literals only; every member gives every value) |

## 3. Operators (there is no function library: text, dates and math are operators)

| Group | Forms |
|---|---|
| Arithmetic | `+ - * / %` `x ^ 2` (power, right assoc: `2 ^ 3 ^ 2` = 512; `x ^ 0.5` root) `x.ln` `x.abs` `(a - b).abs` `x.sign` `x.floor` `x.ceil` `x.roundDown(n)` `x.roundUp(n)` `x.roundHalfUp(n)` `x.roundHalfEven(n)` `x.clamp(lo, hi)` `e` `min(a, b)` `max(a, b)` `+= -= *= /=`. One receiver = member form; `abs(x)`, `floor(x)`, `roundDown(x, n)`, `x.round(n)`, `\|x\|` are `SPP_LEGACY_SYNTAX` |
| Compare / logic | `== != < <= > >=` `&& \|\| !` `c ? a : b` `a ~= b` (String, ASCII case ignored) |
| Membership | `x in arr` (numbers, Strings, enums) `s in t` (substring) `d in [d1, d2]` (**Date only**, inclusive; numbers: `n >= 1 && n <= 5`) |
| Constant set | `x in {A, B, C}` and `x not in {A, B, C}`: elements are enum values (`Phase.SAVED`), literals or named constants of x's type; mixed types or non-constants are compile errors; emits an equality chain |
| Array filter | `lines[status == Status.OPEN]`: inside `[]` a bare name is an element field, `==` is the only equality (`=` is an error), the condition must be boolean; a local with the same name as an element field is a compile error |
| Filter terminals | `.first` `.last` (null when nothing matches) `.exists` `.empty` `.length`; `lines[cond].first.code` is the field of the first match or no value |
| Projection, aggregates | `lines.amount` (array of the field), `lines[cond].amount.sum` (exact decimal, 0 when empty), `.min` `.max` (no value when empty: guard with `.exists`); array members win over an element field of the same name; every chain is one loop, no intermediate array |
| String | `s<i>` one char `s<i:j>` i inclusive to j exclusive `s<:j>` `s<i:>` `s.length` `a + b` `s.isDigital` `#s` (text as number) `s.isBlank` `s.lower` `s.upper` (ASCII A-Z/a-z only, like `~=`; other characters unchanged; unset text is ""); `isAsciiDigits(s)` and `parseUnsignedInteger(s)` are `SPP_LEGACY_SYNTAX` (use `s.isDigital`, `#s`) |
| Date | `d + 5 days` `d - 2 months` `d + 1 year` `(b - a) / 1 day` (or `month`, `year`) `d.monthEnd` `d.monthStart` `d.yearEnd` `d.daysInMonth` `d.year` `d.month` `d.day` `d.dayOfWeek` `d.isLeapYear` `"on " + d` |
| Array | `xs.length` `xs += {amount: 5, code: "FEE"}` (new element, other fields default, quantum 0) `xs += x` `xs -= x` `x.copy` (snapshot; `copy(x)` and `append(xs, x)` are `SPP_LEGACY_SYNTAX`) `for (Line l : xs) { }` |
| Flow in a calculate | `long n = 0;` `Line l = new Line();` `if else while for switch break continue` |

`s<i>` and `s<i:j>` are **String substring operators** (zero-based code points; out of range rejects `SPP_TEXT_RANGE`; strings are not arrays and arrays have
no slice). Write a space in `s<i> == t`. `#s` rejects `SPP_TEXT_NOT_NUMBER` unless guarded by `s.isDigital`. `d + 5` (no unit), `5 days + d`,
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
- **A quantum update holds only transfers, the control flow that selects them (for-each, if, switch, break, continue, picks), block-local variables and `new` rows that are transfer endpoints** (A-534). Writing a request/report/entity fact, appending a line, a `new` row no transfer reaches or a call there is `QUANTUM_UPDATE_STATEMENT`: compute those facts in a calculate before the transaction or after the update. (A migration warning until the corpus is migrated, with legacy running reads for such a body; `-Dspp.rule.QUANTUM_UPDATE_STATEMENT=error` makes it an error.)
- **Compute the amount before the transaction (A-536).** An amount that reads a position the same update transfers (`a.hold -> a.cash : a.hold`) is compile error `QUANTUM_AMOUNT_READS_POSITION` (A-546; follows block-local variables and if/loop conditions too; no push-group exception; migration flag `-Dspp.rule.QUANTUM_AMOUNT_READS_POSITION=warning`): compute it from facts or in a calculate before `transaction { }`. Why: `a->b : a/2; a->c : a/2;` is ambiguous (snapshot gives c half of the original, sequential gives a quarter), so S++ rejects it; compute `toB`/`toC` before `transaction {`. Rule of thumb: inside a quantum update, amounts are parameters or precomputed results only. In an APP push group the calculate is a group member scheduled before the update (`schedule matchBooks(..) after recordBuy; schedule settleBooks(..) after matchBooks;`), so it computes inside QService.
- **One update is one command; every read sees the positions as they were when it started.** This holds for conditions and block-local initialisers too; only block-local variables read their running value. A quantum amount that reads a quantum field (`dest.cash -> origin.hold : dest.cash`) reads the value the position held when the update began, whatever the statement order: an earlier transfer of the same update does not change what a later one reads (by design, so the whole update nets as one atomic group and bounds are checked once on the net result; the store evaluates it in its locked step). To act on the result of a transfer, read it after the update, in the scenario or a later update. A `check(expr)` constraint in a quantum update reads the value after its transfers (running), like block-local variables.
- Every debited position needs a call-site bound: `bounds { origin.cash: [0, null]; }` (`[null, null]` = unlimited), else `SPP_QUANTUM_BOUND_REQUIRED`. This also covers a source reached through a pick (`Slot s = slots[code == k].one; s.pieces -> ...`, bound `slots.pieces`) or a longer graph path (`desk.slot.pieces`, `asks.receive.balance`): the bound names that path, is enforced on the position it reaches (overdraft = `QUANTUM_BOUND_REJECTED`, nothing moves). A read-compute-transfer step is replayed after that rejection within the `@optimisticRetry` budget (section on optimistic writes).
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
- **OpenAPI tags (APP)** group operations by domain. Use `@parameter(tag="Payments") { payInvoice; }` to override the group in Spring, Nest and native OpenAPI. The optional `tag` key can accompany `method` and `path`.
- **Spring (`spring-mybatis`) and TypeScript (`ts-nest`) targets** lower only `->`, `if`, `each`, `pick`, blocks and top-level `check(...)` inside a quantum update, with the same A-534 reads as the native target: every amount and condition reads the balance held when the update started (the rows are locked and hydrated once, transfers only stage), each update of a transaction is its own command (own snapshot, own bounds on its own net result), and `check` reads the balances after the update's transfers (`QUANTUM_CONSTRAINT_REJECTED`) before the bounds are checked. An amount that reads a balance inside a collection loop is a build error on Spring (TypeScript lowers it). Assigning facts, creating participants or appending to collections there (exchange-core style matcher) is a build error naming the statement; use the native target. Composite foreign keys, composite-key transfer legs and several repositories on one datasource work (`docs/design/emit-typescript-nest.md`).

## 5b. Native tests (`.spptest`)

- Repeating `given Entity key { ... }` in one native test replaces the earlier quantum value for that key, including an explicit zero.

- `domain d; application app;` then `test "name" scenario s { request { x = { f = 1 } } expect accepted; }`. A plain domain test requests scenarios of its own domain only.
- **Journey across domains**: when the application deploys several domains, one test may `request other.scenario { .. }` for any domain of that deployment; cross-domain
  calls then run for real (a `fake other.query returns { .. }` still wins for the call it names), and `expect Entity "key".field == v` reads entities of any domain.
  A domain not deployed in the test's application is refused (`is outside the test domain`).
- A played role (`play R by Entity { .. }`) takes codes only for the enum fields it maps; unmapped uncoded enums of the player stay with the player.
- A same-domain played role may use the built-in `update<Role>` (insert and delete stay refused): the mapped facts are written back to the player's own row in the same transaction, other player facts are kept. Errors: the play must map the player's primary key; a scenario may not also update or delete that player (two writes to one row). Mapped enums need codes. Spring and TypeScript support APP role plays within a local application.

## 6. Service call rules (compiler-enforced)

- Only the front end calls scenarios; a scenario never calls a scenario (`Scenario b cannot call Scenario a`); no helper scenarios.
- A scenario calls atomic services. Atomic services never call each other **except calculate calls calculate** (a check calling a calculate is `[service-call]`).
- No query inside a loop (`[data-access]`) and no loop in a scenario: read the set with an array query, loop in a calculate.
- No bare DB operation, in-domain or cross-domain: all reads/writes go through the owning domain's atomic service or implicit CRUD.
- `require` belongs in `atomic check`; a calculate may not `require`. A quantum update takes only `check(expr)` on a quantum attribute (`check(origin.cash >= 0);`), not `require`.
- Aggregates are queries (section 1). Serial numbers, packed-code slicing and display text belong to APP/PHY, not SPP.

## 7. Reserved words and rejected names

Keywords are contextual: every keyword (`domain const Enum Entity Reference Role Contract from business String short take as takeall mapsame Scenario serial parallel atomic quantum query check calculate update insert delete require if else while for switch case default break continue new transaction REQUIRED REQUIRES_NEW NESTED identify bounds other boolean char DateTime int long float double decimal BigDecimal BigInteger`) is a legal field, local, member (`x.update`), enum value and argument name. A keyword still starts a declaration or statement, and keeps its meaning in a type position (`int x;`), so a type or service cannot be named after one.
Still reserved: `null true false` (literals), and a field named `class`/`Class` (its Java accessor `getClass()` would override `Object.getClass()`). Also contextual: `in by first last pick unique fail self readonly ordered retire prefab when and play day days month months year years Date length abs ln sign key`.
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
| `account.cash += 5;` / `= 5;` | `a.cash -> b.cash : 5;` |
| scenario calls scenario; check/update calls a service | one scenario composes atomics; only calculate calls calculate |
| query in a loop; loop or `while` in a scenario | array query in the scenario, loop in a calculate |
| `f(Account a)`, `f(Account, Account)` | `f(Account)`; second one = second Role |
| `require(c, "text")` | `require(c, Rej.CODE)` |
| `pick xs by k = v`, `pick first/last ..` | `xs[k == v].one` `.first` `.last` |
| `TypeName.field` (`Account.balance`) for a participant | the short name: `account.balance` (`SPP_LEGACY_SYNTAX`) |
| `n in [1, 5]` for numbers | `n >= 1 && n <= 5` |
| `String transactionId;`, `int version;` (warning) | `business("..") String transactionId;` or move to APP/PHY |
| scenario `view` next to `Role View` | names differing only in first-letter case clash: rename |
| service `priceBand` next to `enum PriceBand` | a service and a type whose names differ only in the case of the first letter clash: choose distinct names |
| `whole = total / n * n;` to round down to a multiple of `n` | a division yields a decimal, so the product does not truncate; assign the quotient to a `decimal(p,0,DOWN)` local first, then multiply |
| aggregate as calculate over found rows | `atomic query` + APP `query .. using mybatis` |

### Native played queries

- A local repository returning a role array uses its mapped player's indexed table. A declared `take` can supply a cross-domain query Reference.
- For MyBatis, select every directly mapped player key. The generated query fills mapped quantum fields from the ledger for a single APP player.
- A persist-only domain can use `transactions { default at resource records; }`. See [query and persist](app-query-and-persist.md).

### Spring MyBatis

An explicit `persist entry insert keys (no) number(entry.no, "EV") createEntry;` assigns missing numbers before key validation. A played integral quantum balance can use a composite player key. Map each key column. See [Spring generation](design/emit-spring-mybatis.md).

### Native optimistic writes

APP `@optimisticRetry(retries="3") { }` sets the retries after a rolled-back serial read/compute/write step (three by default, zero disables replay). A step is replayed after `PERSISTENCE_VERSION_CONFLICT` and, when it ends at a quantum transfer, after that transfer's own `QUANTUM_BOUND_REJECTED` (A-563: an amount computed before `transaction { }` from a stale read is recomputed). A `require`/check naming that code is not replayed. Exhaustion returns the last rejection. Map it with `@rejectionStatus(PERSISTENCE_VERSION_CONFLICT="409") { }`. Native and Spring replay; TS Nest refuses a positive budget. See [query and persist](app-query-and-persist.md) for scope and target support.

### Named test replies (native)

In a functional `.spptest`, write `request { ... } as opened;` and use `reply opened.order.id` in a later request or comparison. Each name denotes a snapshot local to one test. Duplicate and forward references are compile errors. Plain `reply.order.id` still uses the latest response. Spring and Nest test generation currently reject named replies.
