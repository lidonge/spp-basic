# S++ tutorial

This tutorial takes you from a business scenario to generated, executable Java,
then introduces persistence and custom technical services. It uses the **open
basic SDK**: no account, paid module, scenario quota or deployment-topology
license restriction is required. Instructions match the `1.0-SNAPSHOT` source
layout; use matching compiler and runtime artifacts throughout.

Public S++ documentation, examples and release notes use English as their
primary language. This tutorial has one English source of truth.

## 1. Understand the three layers

| Layer | Question it answers | Typical content |
| --- | --- | --- |
| SPP | What does the business do? | Participants, calculations, checks, scenarios and business transaction boundaries |
| APP | How is this business realized as an application? | Table identities, query bindings, service exposure, deployment and technical policies |
| PHY | Which concrete facilities execute it? | JDBC repositories, resource adapters, endpoints and technical service classes |

For example, SPP says “revise the entry and save it.” APP selects the entry key
and transaction resource. PHY supplies the database and repository adapter.
Changing databases or a request-handling policy should not require rewriting the
business scenario.

An `Entity` represents an independently identified business object. A `Role`
expresses the facts and responsibilities of a participant in a business context;
it can be mapped to an entity or another role. A `Contract` expresses a business
agreement and its terms. These are business concepts, not names for controller,
database-table or generic JSON DTO classes.

## 2. Prepare the basic SDK

Install JDK 25 and Maven 3.9+. The following commands use a POSIX shell and run
from the SDK source root. Windows users can use WSL, or adapt paths and classpath
separators to their shell.

```sh
java -version
mvn -version
mvn -Pbasic -pl :spp-basic-cli -am install -DskipTests
java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar --version
```

`install` makes the matching runtime available to the generated application's
separate Maven build. `-DskipTests` shortens this setup command; it does not mean
tests have passed. Maven needs access to its dependency repositories on the first
build. The compiler itself works offline once its dependencies are available.
The template engine is included under `vendor/antlrmustache`; no sibling checkout
or manual template-engine installation is needed.

For VS Code installation, settings and navigation, see the
[SDK user guide](../../sdk-tools/docs/user-guide.md#vs-code).

## 3. Write a small business scenario

The complete input is checked in at
[`sdk-tools/samples/tutorial/src/main/spp`](../../sdk-tools/samples/tutorial/src/main/spp).
Its `ledger.spp` is:

```spp
domain ledger;

Enum RejectionCode {
    THE_AMOUNT_MUST_BE_14:"The amount must be 14"
}

Reference PreviewFacts {
    int amount;
}

Role Facts;
take PreviewFacts as Facts {
    takeall;
}

atomic calculate prepare(Facts) {
    facts.amount = 7;
}

atomic calculate twice(Facts) {
    facts.amount *= 2;
}

atomic check verifyAmount(Facts) {
    require(facts.amount == 14, RejectionCode.THE_AMOUNT_MUST_BE_14);
}

readonly Scenario preview(Facts) {
    prepare;
    twice;
    verifyAmount;
}
```

`domain` groups the model and services. `PreviewFacts` defines the `amount`
field, and `take` makes it available through the `Facts` role. A service
parameter lists only the type, and the body uses its short name `facts`. A rejection code is an `Enum` member. A `calculate` service changes its in-memory business facts; it does
not by itself save those facts to a database. A `check` service confirms a
condition with `require` and must not modify the participant. The `readonly`
scenario runs those services in order without writing to storage: initialize 7,
double it, then check 14.

The `prepare` service is an example fixture. A real application would normally
receive or query the starting facts, rather than reset every request to 7.

The accompanying `ledger.app` declares an executable example:

```app
domain ledger;

scope {
    local { preview; }
}

examples {
    run preview;
}

web {
    expose preview;
}
```

The local scope binds the example to local execution and supplies the default
for the domain’s other services. The generic example runner creates the request and its empty top-level
participants. SPP prepares the business data and checks the result. No handwritten
Java implementation of the scenario is needed. This example has no business
persistence and therefore needs no PHY file.

A service is bound by the scope that lists it. Services that no scope lists take
the default local scope. APP files of one domain may each declare their own
`local { }` scope (for example a shared file and a flow-specific file): when all
local scopes carry the same `in`/`out` headers (or none), they are interchangeable
and an unlisted service takes the first, so a flow does not have to list every
service. Local scopes with different headers make an unlisted service ambiguous,
because the choice would change its headers; list the service in the scope you
mean. The order of the staged `.spp`, `.enum` and `.app` files does not matter:
an enum literal such as `Status.DONE` resolves wherever its enum is declared.

## 4. Check and generate

From the SDK source root:

```sh
java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar check \
  --source sdk-tools/samples/tutorial/src/main/spp

java -jar sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar generate \
  --source sdk-tools/samples/tutorial/src/main/spp \
  --output target/tutorial-java \
  --package example.generated
```

The output directory must **not already exist**. To repeat generation, choose a
new directory or deliberately remove only your previous generated output. The
CLI reports one JSON result on stdout; compiler diagnostics go to stderr.

The generated directory contains `pom.xml`, Java models and services, API
handlers, runtime catalogs under `src/main/resources/META-INF/spp`, OpenAPI
inputs under `openapi`, and `spp-generation.json`. This is an integration library,
not an automatically deployed web server. Keep your `.spp`/`.app`/`.phy` inputs
as the editable source; regenerate Java instead of patching it.

## 5. Build and run the example

```sh
cd target/tutorial-java
mvn verify
mvn dependency:build-classpath -Dmdep.outputFile=target/runtime-classpath.txt
mvn dependency:copy -Dartifact=com.h2database:h2:2.2.224 \
  -DoutputDirectory=target/tutorial-lib
java -cp "target/classes:target/tutorial-lib/*:$(cat target/runtime-classpath.txt)" \
  ../../sdk-tools/samples/tutorial/VerifyTutorial.java
```

Expect `BUSINESS PASS preview`. The small
[`VerifyTutorial.java`](../../sdk-tools/samples/tutorial/VerifyTutorial.java)
acceptance adapter invokes the generic runner and checks the resulting business
status. It contains no implementation of the ledger calculation. Java 25 runs
this source file directly using the generated project's classpath.

The generic runner also prints `PASS preview`, meaning execution returned without
a technical exception. A failed `require` is a **business rejection**, so that
line alone is not proof that the business check passed. The adapter explicitly
checks `BusinessChecks.scenarioResult()` and exits with an assertion failure on
rejection. Hosts and tests must inspect business status, not just method return.

H2 supplies the runner's technical storage; this first lesson does not create a
business ledger table. The runner does not invent an outer business transaction.
For a failing exercise, change only `facts.amount == 14` to `facts.amount == 15`,
generate into a new output directory under `target/`, build it and run the same
adapter with that output's classpath: it must fail with `Business check rejected
preview`. Restore `14` afterwards. The enum message is just a business rejection
text; changing it does not change the condition.


## Sets, filters and aggregates over arrays

`x in {A, B, C}` and `x not in {A, B, C}` test a scalar against a set of
constants. The elements are enum values, literals or named constants of the
type of `x`; a mixed set (`s in {"a", 1}`) or a non-constant element is a
compile error. The compiler emits the same equality chain you would write by
hand, so there is no run-time set object:

```spp
if (order.phase in {Phase.SAVED, Phase.DELETED}) { reset; }
order.known = order.kind not in {"retail", "wholesale"};
```

`a[cond]` filters an array of participants. Inside the brackets a bare name is
a field of the element, `==` is equality, and the condition must be boolean (an
index `a[i]` is not supported). If the bare name is also a local variable of the
calculation, the compiler reports an error: rename the local. A chain of
`a[cond]` and the members below compiles to **one loop with no intermediate
array**:

| Form | Result |
| --- | --- |
| `lines[status == OPEN]` | the matching elements, in order |
| `lines[status == OPEN].first` / `.last` | one element, or no value (null) when nothing matches |
| `lines[status == OPEN].first.code` | the field of the first match, or no value |
| `lines[status == OPEN].exists` / `.empty` | boolean |
| `lines[status == OPEN].length` | number of matches |
| `lines.amount` or `lines[status == OPEN].amount` | projection: the field values as an array |
| `lines[status == OPEN].amount.sum` | exact decimal sum; 0 when nothing matches; a null field counts as 0 |
| `.min` / `.max` on a numeric projection | smallest or largest value; no value (null) when nothing matches, like `.first` |

An array member (`length`, `first`, `last`, `exists`, `empty`, `sum`, `min`,
`max`) wins over an element field of the same name. Assigning "no value" to a
number is a business rejection, so guard `.min`/`.max`/`.first.field` with
`.exists`:

```spp
if (lines[status == OPEN].exists) { order.biggest = lines[status == OPEN].amount.max; }
order.openTotal = lines[status == OPEN].amount.sum;
```

### Null tests, absent lists and two-level lists

A bare name inside a filter may be compared with `null`, so a filter can ask
which elements have no text, no date or no enum value:

```spp
domain shop;
Enum Kind { FEE, TAX }
Role Detail short detail { Kind kind; decimal(12,2) total; }
Role Item short item { String sku; String note; Date due; decimal(12,2) amount; int qty; Detail[] details; }
Role Cart short cart { String owner; decimal(12,2) fees; int unnoted; boolean hasGap; Item[] items; }

atomic calculate markGaps(Cart) {
    cart.unnoted = cart.items[note == null].length;
    cart.hasGap = cart.items[due == null].exists;
}
```

`xs[note != null]` works the same way. A numeric field is never null (an unset
number reads `0`), so `xs[amount != null]` is always true.

A list that a request leaves out is an empty list, not null, and so is a list
inside a list element. `for`, filters, `.length` and `.sum` simply see no
elements; there is nothing to guard against.

A calculate called from a loop takes the loop element as an explicit argument.
A call without an argument list binds only the caller's own parameters, by type,
and a loop variable is not a parameter:

```spp
atomic calculate priceItem(Item) { item.amount = item.qty * 2.00; }
atomic calculate priceAll(Cart) {
    for (Item i : cart.items) { priceItem(i); }
}
```

A total over two list levels is a loop over the outer list with a filter over
the inner one. A chain does not run through an array-valued field
(`cart.items.details[...]` is not supported), because a projection reads a
scalar field of a one-level array:

```spp
atomic calculate feesByLoop(Cart) {
    for (Item i : cart.items) {
        cart.fees += i.details[kind == Kind.FEE].total.sum;
    }
}
```

### A bounded loop in a scenario

A scenario orchestrates atomic calls; it does not compute. When each step of a
batch decides whether the next step happens, a scenario may repeat one step per
element with a bounded loop:

```spp
const int MAXIMUM_LINES = 20;
atomic calculate noteEnd(Line, Cursor) { if (line.account == BLANK) { cursor.ended = true; } }
readonly Scenario review(Batch, Cursor, Account) {
    for (line : batch.lines, max MAXIMUM_LINES) {
        noteEnd(line, cursor);
        if (!cursor.ended) { findAccount by line; identify(account); checkActive; tally(line, batch); }
    }
}
```

- The loop variable has no type: it is an element of `batch.lines`, and calls
  take it like any participant.
- `max` is an integer literal or a `const int`. The loop visits the elements in
  order. A batch with more elements than `max` is never cut short: the whole
  request is refused with `SCENARIO_LOOP_BOUND_EXCEEDED` before the first item. This code is reserved and cannot be a business enum member name or wire value.
- The body holds atomic calls, guarded calls and `if` only. A failing check or a
  failing call ends the whole scenario, exactly as without the loop; inside
  `transaction { }` everything rolls back, inside `serial { }` only that block
  ends. Put the transaction around the loop, never inside it.
- `noteEnd` is the "stop at the first blank" pattern: a flag written by one
  iteration is read by the next, so after the first blank line no account is read.

Each read in the loop must depend on the previous item: on a value an earlier
iteration wrote (here `cursor.ended`), or on a check of what an earlier
iteration read (a per-item read followed by a check that stops at the first
failure is enough). A loop that reads every element regardless is one read per row,
which the compiler rejects with `SPP_SCENARIO_LOOP_INDEPENDENT_READ`:

```spp
readonly Scenario survey(Batch, Account) {
    for (line : batch.lines, max 20) { findAccount by line; tally(line, batch); }
}
```

Read that set once with an array query and loop over it in a calculate. A loop
that neither reads nor checks is also an error: per-item writes are an array
update, per-item computation is a loop in a calculate. A quantum update never
runs inside a scenario loop or in a transaction around one.

In this version a scenario loop runs outside a transaction or in a LOCAL, XA or
AT transaction; SAGA, TCC and mixed-mode transactions around a loop are
rejected. A push group member is never called inside
a loop.

## 6. Add identity, queries and persistence

Continue with the complete
[custom-services example](../../sdk-tools/samples/custom-services/README.md).
From the SDK source root, run:

```sh
mvn -Pbasic,basic-example -pl :spp-custom-services-example -am test
```

Read its files in this order:

1. [`ledger.spp`](../../sdk-tools/samples/custom-services/src/main/spp/ledger.spp)
   introduces an `Entry`, a `Revision` agreement and create/read/revise scenarios.
2. [`ledger.app`](../../sdk-tools/samples/custom-services/src/main/spp/ledger.app)
   supplies the table key, query binding, LOCAL deployment and custom interceptor.
3. [`ledger.phy`](../../sdk-tools/samples/custom-services/src/main/spp/ledger.phy)
   selects JDBC, an H2 database, a transaction backend and the implementation class.
4. [`BasicPersistenceTest.java`](../../sdk-tools/samples/custom-services/src/test/java/example/technical/BasicPersistenceTest.java)
   invokes generated scenarios and checks the database results.

The revision scenario is:

```spp
Scenario reviseRecord(Entry, Revision) {
    findEntry;
    applyRevision;
    transaction { updateEntry; }
}
```

`findEntry` loads the existing participant, `applyRevision` changes its facts,
and `updateEntry` persists them inside the source transaction boundary. Standard
CRUD operations can be supplied by the compiler; an implicit `findEntry` or
`updateEntry` is not an undefined handwritten Java function.

The important query binding in this example is:

```app
scope {
    local {
        repository entry where (code == entry.code) using records findEntry;
    }
}
```

The `entry` parameter supplies the value of `entry.code`. APP compares it with
the table's `code` column and populates the same participant from `records`.
A list query names a collection result and can use a leading index prefix,
an ascending range, or scalar membership. To find a ticket by its owner's
current email, use `where (owner.email == search.email)` and declare the
[association and performer indexes](../app-query-and-persist.md#query-a-performer-fact-or-a-reference-path-a-552).

The example verifies explicit-null updates and a real version conflict. Both
requests read the same revision. The second writer rolls back, reads the new
revision, runs the calculation again and commits. The test checks that both
requests succeed and the calculation runs three times. Basic optimistic
protection works without optional tracking or partial updates. The native
[serial retry policy](../app-query-and-persist.md) returns
`PERSISTENCE_VERSION_CONFLICT` when the retry budget runs out.

The example's `jdbc:h2:mem:...;DB_CLOSE_DELAY=-1` database lasts for the JVM's
lifetime, even when connections close. A file URL persists across restarts.
Check the effective PHY URL when investigating retained data.

### Read a participant by key

When other participants supply the lookup values, declare how they play the
target role and list them on the read.

```spp
Role Book { String code; int edition; }
Role Selection { String requestedCode; }
Role Publication { int edition; }
take Selection as Book { String code = requestedCode; }
take Publication as Book { mapsame; }
const int CURRENT_EDITION = 3;

Scenario readSelectedBook(Book, Selection, Publication) {
    findBook by Selection, Publication;
}
Scenario readCurrentBook(Book, Selection) {
    findBook by Selection, Publication.edition = CURRENT_EDITION;
}
```

With APP declaring `Book.code` and `Book.edition` as the primary key, the
first read gets the code from `Selection.requestedCode` and the edition
from `Publication.edition`. The second read supplies the edition as a named
constant through its performer field. `Book.edition = 3` binds the target
field directly. Each key field needs exactly one source. The compiler
checks the take relation, field types, and declared widths. Binding works
in scenarios and is independent of APP key order. The generated scenario
sets the keys immediately before the read and keeps them on the target
afterward.

For a declared list query such as
`atomic query listCopies(key Book book, Copy[] matches);`, the values bind to
`book`'s APP primary key. The query still fills `matches`.

A repository where-term in APP may compare a column with a named `const` of
the column's type, in place of a parameter field. This fixes part of the
selection in the declaration, for example one group of a table and a range of
its sequence numbers:

```spp
const String HOME = "H";
const int FIRST = 2;
```

```app
repository rows where (groupCode == HOME and sequence >= FIRST) homeFrom;
```

The constant may be a string, a number or a boolean. It is not combined with
`in`, and there is no inline literal in a where-term: declare a `const`.

### Project facts with `take`

Use a typed local to project a source into a new participant. `mapsame`
matches compatible facts by name. A take expression assigns a declared
target fact from source facts, named constants, and pure operators.

```spp
const String DEBIT_MARK = "D";
const String POSTED = "POSTED";
Entity Entry short entry { String id; String direction; decimal amount; }
Role Line { String id; decimal debitAmount; String status; }
Contract Page short page { Line[] lines; }
take Entry as Line {
    mapsame;
    debitAmount = direction == DEBIT_MARK ? amount : 0.00;
}

atomic calculate addLine(Entry, Page) {
    Line line = entry;
    line.status = POSTED;
    page.lines += line;
}
```

The new `Line` starts with its type defaults, then receives the declared
mappings. The compiler warns with `SPP_TAKE_DEFAULT` for a local projection
whose unmapped facts lack a follow-up assignment in the same block. Take
expressions can read source facts and cannot call services or functions.
An expression mapping takes precedence over `mapsame` for the same target
fact and applies only in the declared direction.

A calculation can assign through a directional take into an existing scalar
participant. For example, declare `take Account as AccountImage { mapsame; }`
and `take AccountImage as Account { mapsame; }`, then use `image = account;`
to capture and `account = image;` to restore. Both preserve the target
instance, its unmapped facts and its repository identity and read revision.
Stamp operation-specific facts after the assignment. APP configures the
image's own key and when its row is written. A business version can be part
of that key and is mapped like any other fact.

For a subset update, declare a role with just the facts the calculation can
change. Pass the existing performer to the calculation that accepts the role.
After the call, the runtime writes the mapped role facts back to that
performer while retaining its repository baseline. When a role plays another
role, the direct take can include facts owned by the first role.

A bodyless `by` service fills a role from other participants in the calling
service. Declare a take for the performer and one for each source type. Only
the performer appears in the call. Each source type must identify exactly one
scalar participant in the caller's entrance.

```spp
Role AccountMaintenance {
    String operatorNumber;
    int businessDate;
    String channel;
}

take Account as AccountMaintenance { mapsame; }
take PostingRequest as AccountMaintenance { operatorNumber = tellerNumber; }
take BusinessCalendar as AccountMaintenance { mapsame; }

atomic calculate stampAccount(AccountMaintenance)
    by PostingRequest, BusinessCalendar, self(channel);

Scenario preparePosting(PostingRequest, BusinessCalendar, Account) {
    stampAccount(account);
}
```

Each role fact must have one source. `self(channel)` explicitly retains the
performer's channel. If both a provider and `self` supply the same fact, or if
a fact has no provider, compilation fails. A bodyless `atomic update` can use
the same syntax with an APP persistence binding. When the binding writes the
performer's row, pass the loaded performer to apply the role facts and advance
that row's repository revision. Keep adjustments that depend on the current
value, such as accumulating a charge, in a calculation.

A failing plain check or `identify` ends its enclosing bare block. Only an
explicit `serial { }`/`parallel { }` block, a `transaction { }` block or a
failure handler is a bare block; the bodies of `if`/`else` and of a guarded
check are transparent. When the enclosing bare block is the `transaction { }`
itself, the failure rolls the whole transaction back, exactly as
`,breakTransaction` does. A check inside an `if` body that sits directly in the
transaction therefore also rolls it back. To leave only part of the logic, wrap
it in an extra `serial { }`: a failing check there exits only that block and
the transaction continues and commits. Outside a transaction a failing check
only ends its block.
This holds at any depth of `if`/`else` nesting and inside the braces of a guarded
check: a failing check ends the enclosing `serial`/`parallel`/`transaction` block
(or the scenario body) and none of the statements that follow the `if` run.

Use `,breakTransaction` to roll back the whole transaction from any depth,
including from inside a nested bare block.

### One participant per role

A service signature lists types. In the body, refer to each participant by its
short name. The default is the type name in lower camel case. Declare a shared
short name on the type when it reads better in business rules.

```spp
domain sampledomain;

Entity ExternalLoss short loss, losses {
    String registrationNumber;
}

Entity Operator {
    String operatorNumber;
    String operatorName;
}

Role LossRegisteringOperator short registrar;
Role LossReleasingOperator short releaser;

Scenario readLossOperators(LossRegisteringOperator, LossReleasingOperator) {
    findLossRegisteringOperator by registrar.operatorNumber = "R1";
    findLossReleasingOperator by releaser.operatorNumber = "R2";
}
```

The optional second name in `short loss, losses` names an array parameter.
Without it, `ExternalLoss[]` adds `s` to the scalar short name. An explicit
parameter name causes `SPP_EXPLICIT_PARAMETER_NAME`. A reused short name in the
same signature causes `SPP_PARAMETER_SHORT_NAME_COLLISION`. Calculation locals
still declare their own names. A type-name reference such as
`ExternalLoss.registrationNumber` remains available when it resolves
unambiguously. Use short names in new source.

A participant type can appear once per shape in a service signature.
`(ExternalLoss, ExternalLoss[])` can express a selector and a result collection.
Two scalar records of the same entity need two roles. If the entity plays each
role, you can omit the role's fields and map its key in APP.

```app
play LossRegisteringOperator by sampledomain.Operator { operatorNumber = operatorNumber; }
play LossReleasingOperator by sampledomain.Operator { operatorNumber = operatorNumber; }
```

For an SPP `take`, use `Role PeriodEnd;` and `take Period as PeriodEnd;` to
reuse the fields of `Period`. A calculation expecting `Period` can receive
`PeriodEnd`. It can also receive another compatible role played by `Period` when
the formal parameter names `PeriodEnd`. The caller's participant receives the
changed facts. The types still identify distinct participants in a signature.

A role carries all facts of its player: the APP `play` when there is one,
otherwise the first `take` in declaration order. Further takes of the role only
map their own sources onto those facts. They add no facts, so a quantum fact of
such a source is not pulled in. `findRegionOffice by regionLink` also works when
`regionLink` is itself a role: the key is read through the player of
`regionLink` and its take mappings. A role passed where its player is expected
books the quantum position of the player, so a transfer between two roles of one
player moves one conserved attribute between two positions.

### Declare decimal rounding

Declare the precision, scale and rounding mode on the result. Use ordinary
division in the calculation.

```spp
Role AccrualBasis {
    decimal(15,2) amount;
    decimal(15,2) unit;
}
Role AccrualResult {
    decimal(15,0,DOWN) qualifiedUnits;
}
atomic calculate accrue(AccrualBasis, AccrualResult) {
    accrualResult.qualifiedUnits = accrualBasis.amount / accrualBasis.unit;
}
```

With `amount` equal to `0.29` and `unit` equal to `0.03`, the repeating
quotient is computed at high precision. Assignment rounds it toward zero,
giving `9` at scale zero. A calculation local can declare rounding the same
way, for example `decimal(18,6,HALF_UP) rate`.

If a calculation may lose fractional digits at a target with a scale and
no rounding mode, the compiler warns and uses `DOWN`. Choose the mode in
SPP so the same business rule applies across PHY representations.

### Numeric operators and properties

Use `^` for powers in SPP business expressions. It binds more tightly than
`*`, `/`, `%`, and unary minus, and associates to the right.
`2 ^ 3 ^ 2` is `512`, `-2 ^ 2` is `-4`, and `10 ^ -3` is `0.001`.
Integer powers are exact for nonnegative exponents. A negative exponent takes
the reciprocal, using the same 34-significant-digit, half-even decimal context
as non-integer powers and logarithms. Zero to a negative power and a negative
base with a non-integer exponent reject with `QUANTUM_AMOUNT_ARITHMETIC`.
The literal fraction in `x ^ (1/12)` requests a twelfth root directly.
`x ^ 0.5` requests a square root.

Use `e` for Euler's number and `x.ln` for the natural logarithm of a positive
number. A nonpositive logarithm argument uses the same rejection code.
`x.abs` returns the absolute value, `x.sign` returns `-1`, `0` or `1`,
`x.clamp(lo, hi)` bounds a value to an inclusive interval with `lo <= hi`.
These operators and properties take scalar numbers. Use them directly on
numeric literals or parenthesised expressions, as in `3.ln`, `2.5.roundHalfEven(0)`,
`(a + 5).ln` and `(1 + r).ln * n`. A dot followed by a letter starts a
member access after digits. `3.5` and `3.` are both decimal literals.

Write the absolute value of a difference as `(a - b).abs`. The token `||`
means logical OR; a single `|` is not available in business expressions.

Rounding is a member of the value: `x.roundDown(n)`, `x.roundUp(n)`,
`x.roundHalfUp(n)` and `x.roundHalfEven(n)`, with `x.floor` and `x.ceil` for whole
numbers. Use `min(a, b)` and `max(a, b)` to choose a bound, and `%` to compute a
remainder. The power
operator replaces the former XOR syntax in business expressions.

### Work with text

SPP has no string functions. Text is handled with a few operators:

```spp
Enum RejectionCode { INVALID_PERCENTAGE }
Role Pct { String text; decimal(40,0,DOWN) base; decimal(40,0,DOWN) amount; }
atomic check validPercentage(Pct) {
    require(pct.text.isDigital, RejectionCode.INVALID_PERCENTAGE);
    require(#pct.text >= 0 && #pct.text <= 100 && (#pct.text).roundDown(2) == #pct.text,
            RejectionCode.INVALID_PERCENTAGE);
}
atomic calculate applyPercentage(Pct) { pct.amount = (pct.base * #pct.text / 100).ceil; }
```

- Use `s.isAsciiDigits` when a code may contain only digits. For example,
  `s.length == 4 && s.isAsciiDigits` accepts `"0007"` and rejects `"-123"`,
  `"1.20"`, `" 123"` and `"１２３４"`. The property also rejects empty or unset text.
- `s.isDigital` is true for plain ASCII decimals such as `-12.50`. `#s` is the
  value of the text and takes part in arithmetic. Text that is not a number
  rejects the scenario with `SPP_TEXT_NOT_NUMBER`, so guard it first.
- `s.length` counts code points. `s<i>` is one character, `s<i:j>` the part
  from i to j (exclusive), `s<:j>` a prefix and `s<i:>` a suffix. An index
  outside the text rejects with `SPP_TEXT_RANGE`; test
  `s.length >= 3 && s<:3> == PREFIX` for a prefix.
- `a ~= b` compares with ASCII case ignored. `a in b` tests a part of a String
  or a member of an array. `<` and `>` order text by code point.
- `a + b` joins text; a number converts as in Java. Format amounts for people
  in APP instead.

See [string operators v1](../requirements/string-operators-v1.md) for the
exact rules.

### Work with dates, negative numbers and object literals

- `Date` fields use operators: `due = start + 30 days`, `start + 2 months`,
  `(end - start) / 1 day`, `a < b`, `d in [a, b]` (inclusive) and the read-only
  properties `d.year`, `d.dayOfWeek`, `d.monthEnd` and so on. Adding months
  clamps to the end of the month.
  `(end - start) / 1 month` counts whole calendar months like java.time
  `ChronoUnit.MONTHS.between` (31 Jan to 29 Feb is 0, not 1); if you need
  clipped, end-of-month aware counting (Joda style), compute it from
  `.year`, `.month`, `.day` and `.daysInMonth`.
- A constant may be negative (`const int NOT_FOUND = -1;`) and `-x` works
  everywhere.
- `lines += {amount: fee};` appends a new element with the listed fields set.
- On a collection, a call bound may read each member's own field:
  `bounds { accounts.balance: [accounts.floor, null]; }`.

See [dates, bounds, negatives v1](../requirements/dates-bounds-negatives-v1.md).

### Move a variable number of lines in one transaction

A slip with several lines moves each line's units between two holders. Give the
quantum update the collections of positions and loop over the lines. Each
iteration is one conserved transfer, the whole slip is all-or-none.

```spp
Entity Slot { String owner; String kind; quantum decimal(16,0) pieces; }
Role Giving short giving, givings;
Role Receiving short receiving, receivings;
take Slot as Giving;
take Slot as Receiving;
quantum update moveSlip(Slip, Giving[], Receiving[]) {
    for (SlipLine line : slip.lines) {
        for (Giving source : givings) {
            for (Receiving target : receivings) {
                if (source.kind == line.kind && target.kind == line.kind) {
                    source.pieces -> target.pieces : line.units;
                }
            }
        }
    }
}
```

The scenario reads each owner's positions into a collection and calls
`moveSlip(slip, givings, receivings)` in a transaction. A query
`findGivings(Slot, Giving[])` can use
`repository givings where (owner == slot.owner) using records findGivings;`.
APP compares the stored player field `Slot.owner` and projects the rows into
the `Giving` role. The two collections may be roles of one player, or one
collection of the player
(`for (Slot source : slots) { for (Slot target : slots) { ... } }`). Both are
resolved as positions of the player's conserved attribute, so the transfers move
one attribute between distinct positions. APP declares the attribute once,
`quantum resource(movement, Slot.pieces) moveSlip;`. An existing loop from one
scalar source to a collection of members is unchanged.

#### Pick the positions by key

The nested loops above only select two positions. `.one` states the selection
directly and checks that it found exactly one element:

```spp
quantum update moveSlip(Slip, Giving[], Receiving[]) {
    for (SlipLine line : slip.lines) {
        Giving source = givings[owner == slip.giver && kind == line.kind].one;
        Receiving target = receivings[owner == slip.taker && kind == line.kind].one;
        source.pieces -> target.pieces : line.units;
    }
}
```

`<collection parameter>[field == expression && field == expression ...].one`
yields the element whose fields equal the expressions. The local is the element
itself, and it can be a transfer endpoint. A line with no matching position is
`QUANTUM_MATCH_MISSING` and a key that matches two is `QUANTUM_MATCH_AMBIGUOUS`;
both roll back the slip, where the nested loops would silently do nothing or
transfer twice. The key must cover the whole position identity here (owner and
kind), otherwise the compiler reports `PICK_KEY_INCOMPLETE`. A field that the query hydrating the collection already fixes (for example `owner`, when the scenario finds the giver's positions by a scalar key participant) may be left out of the key: `givings[kind == line.kind].one`. Everything else in
this section is unchanged: the whole collection is locked in key order, elements
no line picks included, and bounds are checked once on the net result.

The same expression reads one element in a calculate or check, replacing a loop
that searches a collection:

```spp
atomic calculate tally(Slip, Slot[]) {
    for (SlipLine line : slip.lines) {
        Slot held = slots[owner == slip.giver && kind == line.kind].one;
        slip.total += held.rank * line.units;
    }
}
```

There the codes are `PICK_MATCH_MISSING` and `PICK_MATCH_AMBIGUOUS`. When the
original logic takes one of several matches, say so with `.first` or
`.last`; in a calculate or check a `.first`/`.last` that finds nothing
leaves the local null. Run `spp-basic explain PICK_KEY` (or any code named
here) for the rule and an example.

The finds that load the positions take no row locks. After the finds the
transaction locks every position of both collections in the order of attribute
then position key, so two slips moving between the same positions in opposite
directions never wait on each other, however they find the two collections. A
non-quantum fact changed by another transaction since the find is rejected at the
write with `PERSISTENCE_VERSION_CONFLICT`. Native and Spring MyBatis can retry
an eligible serial step after rollback. A position is
one object: key it once in its collection however many lines move it, and the
legs that touch it accumulate on it. A key that occurs twice in a collection, or
once in each of two collections, is rejected with
`QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED`.

Every position the call can debit needs an explicit bound at the call site, named
by the scenario argument; write `[null, null]` when the debit has no limit. A
missing entry is the compile error `SPP_QUANTUM_BOUND_REQUIRED`, and a credit-only
position needs none. The limit belongs to the transaction, not the account, so the
scenario reads it from the customer contract.

Bounds on the call, `bounds { givings.pieces: [0, null]; }`, are checked once per
command, on the net resulting value of each position (together with the
attribute's own bounds), in every mode. Legs apply as deltas, so a later leg
can repay a position an earlier leg took below its minimum; only a final value
outside its interval fails, as `QUANTUM_BOUND_REJECTED` naming the quantum
(`LOWER_BOUND`/`UPPER_BOUND` from QService), and then every leg of the slip is
rolled back. When the scenario read the positions and computed the amount before
`transaction { }`, the native and Spring targets replay that read, calculation
and transfer after the rejection, up to the APP `@optimisticRetry` budget (three
by default): another request may have moved the position after the read. A
rejection that persists is returned; a `require` that names the same code is
not replayed. An endpoint must be a participant
parameter or an element of a loop over a participant collection parameter. A
local copy, an element of a local collection or of a collection that is a fact
of another participant is refused with `SPP_QUANTUM_LOOP_ENDPOINT`. Run
`spp-basic explain` with that code, or with
`QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED` or `QUANTUM_BOUND_REJECTED`,
to read the rule and an example. An empty slip completes without moving funds or
creating a transfer journal entry. A boolean fact that nothing set is `false` in a generated model.

#### Compute a transfer plan before the transaction

Read the destination balance and calculate the sweep amount before opening the
transaction. The update takes the amount from the plan.

```spp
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

If the plan reads 30 and the request adds 10, the second leg moves the planned
30. Both legs net as one command, and bounds apply to that net result. An
amount or guard that reads a position the same update transfers triggers
`QUANTUM_AMOUNT_READS_POSITION`, including reads through block-local
variables. To use the settled balance, read it after the update. For the
surrounding model and bindings, see the [complete ledger example](../spp-cheatsheet.md#1-files-and-sections).

### Bind a quantum role across domains

Declare the role and the transfer in the consumer SPP. The provider SPP defines
its own position independently. In the consumer APP, select the provider and
map the role fields to its position fields.

```app
play ProviderPlayedRole by positions.Position {
    accountCode = account;
    currency = currency;
    claim = outstanding;
}
```

Here `account` and `currency` are the provider's primary key. The transfer
into `played.claim` books `Position.outstanding` for that key. Deploy both
domains in a LOCAL environment with one JDBC quantum store. To try a second
provider, see the `reserves.Reserve` binding in the
[generated H2 sample](../../sdk-tools/samples/custom-services/README.md).
Each lookup checks both alternatives. One matching position supplies the
balance. A missing position reads as zero and rejects transfers. An overlapping
key is an error for both reads and transfers.

## 7. Add a custom technical service

The same example binds `callCounter` using APP:

```app
technical services { callCounter; }
intercept services {
    before: callCounter;
    after: callCounter;
    failure: callCounter;
}
```

PHY selects its implementation:

```phy
phy {
    technical service callCounter {
        implementation: "example.technical.CallCounter";
    }
}
```

[`CallCounter.java`](../../sdk-tools/samples/custom-services/src/main/java/example/technical/CallCounter.java)
implements the public `TechnicalService` interface. It observes service phases;
it does not implement request replay or transaction coordination. Custom
implementations are available in the open basic SDK. The SDK does not silently
install this counter for other projects.

`after` means the method has returned. An inner service may still be inside its
caller's transaction, and a business check may have rejected the operation.
Do not treat every `after` callback as a database commit notification.

The native Java generator emits direct hook calls in APP order. A global `intercept services` also matches quantum updates and their local delegates. Compilation rejects these matches by default. Narrow the targets or opt in with `--allow-quantum-intercept` or `-Dspp.allowQuantumIntercept=true`. Each matched quantum hook must declare `QUANTUM_OBSERVER` and be noncritical. It may observe the boundary only. Completion, field selection and routing are forbidden. Observing an outer scenario grants no access to its quantum updates.

The ledger example opts in through the generator's `allowQuantumIntercept` Maven parameter. Its counter declares the observer capability. The query selectors below share the same APP and PHY sections as that counter.

### Choose a read source for one query

Suppose a fee lookup can use a slightly older amount. A ledger lookup after a posting must see the new entry. Keep both queries in SPP and bind their existing names in APP. An implicit `find` is already a query service.

```app
technical services {
    entryPrimary;
    feeReplicas;
}
intercept findEntry {
    before: entryPrimary;
}
intercept findFee {
    before: feeReplicas;
}
```

Bind the classes in PHY.

```phy
phy {
    technical service entryPrimary {
        implementation: "com.servpp.service.technical.PrimaryRead";
    }
    technical service feeReplicas {
        implementation: "com.servpp.service.technical.postgres.ReplicaRead";
    }
}
```

Regenerate the native Java services after changing either file. Each selector applies to all calls of its named query. Use `PrimaryRead` for lock reads, write decisions and any service with mixed consistency requirements. It retains the original repository and reuses its transaction connection, so an uncommitted posting is visible. Writes keep their original resource.

`ReplicaRead` uses the primary in a transaction. Outside one it borrows from a read-only HikariCP pool. Put pgJDBC on the application classpath and provide the component's native `pgreplica.properties` on the classpath or set `-Dpgreplica.hikariConfig=/path/to/pool.properties`. Supply credentials through deployment configuration. An example pool file contains

```properties
jdbcUrl=jdbc:postgresql://replica1:5432,replica2:5432/ledger?targetServerType=secondary&loadBalanceHosts=true
maximumPoolSize=12
connectionTimeout=1000
```

pgJDBC balances physical connections. Pooled requests can reuse the same standby. An absent pool file or a failed borrow sends the read to the primary before SQL runs. SQL errors propagate without a retry. Both repository hydration and MyBatis bindings keep the original parameters and result mapping. Routed reads bypass the invocation row cache in both directions.

For tables with `readCache: caffeine` or `readCache: valkey`, a replica can use a shared primary-key hit in the current table epoch. With Caffeine and eventual consistency, that also applies to unlocked, single-table repository queries. On a miss, the replica returns its result without caching it, since it may still be behind the latest commit. `PrimaryRead` and fallback to the primary bypass both caches and reuse the open transaction connection when present.

A custom selector declares `TechnicalService.Capability.SELECT_READ_SOURCE` and calls `event.call().useReadSource(ReadSource.primary())` or supplies `ReadSource.of(dataSource)`. Only one selector may bind to a query, in `before`. It must let the query hydrate its participants. Replacing an enlisted connection fails. The implementation owns the consistency decision.

## 8. Choose additional facilities

The open basic SDK provides the language, business generator, public extension
interfaces, basic persistence and optimistic conflict protection. Official
request idempotency, scenario duplicate submission protection, change tracking,
partial-update selection, invocation logging and automatic update scheduling are
separate paid-edition implementations. The basic SDK runs an application in one
process (`LOCAL`); multi-process deployment (`domainRoute`), distributed
transaction engines (DTM), the remote QService client and QService publishing
are in the closed module spp-distributed (see the
[deployment scope](../../README.md#deployment-scope-of-open-basic)).

The [built-in technical services manual](../../sdk-tools/docs/builtin-technical-services.md)
explains their prerequisites, independent APP switches and transaction boundaries.
The [SDK user guide](../../sdk-tools/docs/user-guide.md) covers CLI automation,
editor configuration, Java integration and troubleshooting. Reading those manuals
does not require installing the paid implementations.

## 9. Localize a reply in APP

Select business identifiers and produce facts in SPP. APP turns those facts
into display text once the scenario completes. In the scenario's interface
declaration, bind each named placeholder to a participant field.

```spp
i18n {
    defaultLocale "en-US";
    supportedLocales "en-US", "zh-CN";
    presentation "zh-CN" {
        number: "0.00";
        date: "yyyyMMdd";
    }
}

template LOAN_ISSUED = "Loan {account} disbursed: {amount}";

@parameter(path="loans", method="POST")
@payload(response="text=receipt.text")
{
    issueLoan;
    format receipt.text = LOAN_ISSUED(account: receipt.accountNumber, amount: receipt.amount);
}
```

In PHY, point to the directory of UTF-8 resource files.

```spp
phy {
    i18n { resources: "i18n"; }
}
```

`zh-CN.properties` contains the non-default translations.

```properties
LOAN_ISSUED=贷款 {account} 已发放 {amount} 元
TransactionName.ADD_TERMINAL=新增终端
```

The SPP declaration `Enum TransactionName { ADD_TERMINAL: "Add terminal" }`
supplies the default label. Use `format receipt.text = receipt.transactionName;`
to render the label into a text field. APP also localizes enum fields mapped by
`@payload(response=...)` in an i18n-enabled domain. A String const can be used
as a zero-argument format, for example `format receipt.text = FORM_TITLE();`.
Its declared value supplies the default text.

Each non-default supported locale needs all of the display keys and the same
named placeholders. A default-locale entry emits a duplicate warning. Generate
missing entries with `spp-basic i18n extract --locale zh-CN --source src/main/spp`.
The command appends keys with the default text as a comment and keeps existing
translations. Fill in the generated values before building.

Without a presentation pattern, numbers keep their scale with no grouping and
dates use ISO year-month-day. Set `presentation` under APP `i18n` or under PHY's
`i18n` resource block to select patterns per locale. HTTP uses the request's
`Accept-Language` header. In a `.spptest`, use an explicit locale before the
request and assert the rendered output.

```spp
test "Loan receipt in Chinese" scenario issueLoan {
    locale "zh-CN";
    request { receipt = { accountNumber = "A-42"; amount = 1250.00 } }
    expect accepted;
    expect reply.text == "贷款 A-42 已发放 1250.00 元";
}
```

Run `spp-basic explain SPP_INLINE_STRING_LITERAL` and
`spp-basic explain SPP_DISPLAY_CONCAT` for the calculation lint rules.

### Keeping an earlier reply in a native functional test

Name the request result when a later call needs its generated identifier.
The name lasts for one test case. Each request still updates the plain
`reply` reference. Spring and TypeScript test generation reject named replies.

```spp
request openOrder { order = { qty = 2 } } as opened;
expect accepted;
request listOrders { orders = [] }
expect accepted;
request readOrder { order = { id = reply opened.order.id } }
expect reply.order.id == reply opened.order.id;
```
