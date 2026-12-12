# Dates, per-member bounds, negative numbers, object-literal append, version 1

Maintainer decisions dated 2026-12-07 (A-261, A-262, A-263). Applies CORE-1 in revision 1 of the public
extension requirements. Like [string operators](string-operators-v1.md), dates have operators and no functions.

## Dates

`Date` is a primitive type: a calendar day without a time zone. It is `java.time.LocalDate` in Java, a DATE
column in the database and `string` with format `date` in OpenAPI.

| Form | Result | Meaning |
|---|---|---|
| `d + n days`, `d - n days` | Date | Move by a whole number of days. |
| `d + n months`, `d - n months` | Date | Move by calendar months. The result clamps to the end of the target month: 31 Jan + 1 month is 28 Feb (29 in a leap year). |
| `d + n years`, `d - n years` | Date | Move by calendar years, clamping 29 Feb to 28 Feb in a common year. |
| `b - a` | duration | The distance between two dates. It has no other use than the division below. |
| `(b - a) / n unit` | int | The whole units between the dates (`day`, `month`, `year`), divided by n and truncated toward zero. `n` must not be 0. |
| `a == b`, `a != b` | boolean | Equality; the only operators that accept null (`d == null`). |
| `a < b`, `<=`, `>`, `>=` | boolean | Chronological order. |
| `d in [a, b]` | boolean | `a <= d && d <= b`. Both ends are inclusive; when `a` is after `b` no date is in the range. |
| `d.year`, `d.month`, `d.day` | int | Parts of the date; `month` is 1 to 12. |
| `d.dayOfWeek` | int | ISO: Monday is 1, Sunday is 7. |
| `d.dayOfYear` | int | 1 to 366. |
| `d.isLeapYear` | boolean | |
| `d.daysInMonth` | int | 28 to 31. |
| `d.monthStart`, `d.monthEnd`, `d.yearStart`, `d.yearEnd` | Date | First and last day of the month and the year. |

Month and year differences count whole calendar units exactly as `java.time.temporal.ChronoUnit.MONTHS.between` and
`ChronoUnit.YEARS.between` do: a unit is complete only when the later date has reached the earlier date's day of the
month (or day of the year). So `(b - a) / 1 month` for 31 Jan to 29 Feb is 0 (the 29th is before the 31st), 31 Jan to
28 Feb is 0 and 31 Jan to 31 Mar is 2. There is no end-of-month clipping in the difference, although `d + n months`
does clip. A calculation that needs clipped, end-of-month aware counting (the Joda-Time convention, where 31 Jan to
29 Feb is 1 month) computes it itself from `.year`, `.month`, `.day` and `.daysInMonth`. Counting days
(`/ 1 day`) is exact and has no such edge.

The unit words `day`, `days`, `month`, `months`, `year` and `years` are contextual: they are units only straight after
an expression (`5 days`, `n days`, `(n + 1) days`) and remain usable as names (`T.start.day`). The count must
be a number; a literal count must be a whole number. The date comes first: `5 days + d` is an error, as are `d + 5`,
`d * 2`, `-d`, `d += 5 days`, comparing a date with a number or text, and assigning to a property.
`"on " + d` concatenates the ISO form `yyyy-mm-dd`.

Rejections, raised through `com.servpp.service.runtime.DateRejection` (a rollback signal like `TextRejection`):
`SPP_DATE_NULL` (a null date in any operator but `==` and `!=`), `SPP_DATE_AMOUNT` (a count that is not a whole number
at run time, or a zero divisor), `SPP_DATE_RANGE` (a result outside the supported calendar).

Date operators belong to ordinary calculations, checks and scenario conditions. They are compile errors in quantum
transfer amounts, quantum services and APP expressions.

## Collection bounds per member

`bounds { accounts.balance: [accounts.floor, null]; }` on a call that takes a collection `accounts`: an endpoint may
read a scalar numeric field of the same collection, and each member is checked against its own value. The compiler
checks that the field exists and is numeric. One member outside its interval rejects the whole transfer, and nothing is
booked for any member. Endpoints without such a reference apply to every member as before.

## Negative numbers

`const int NOT_FOUND = -1;` takes one optional sign before a numeric literal (also in an APP `Default =`). Unary minus
already worked in expressions (`x = -amount;`, `balance > -100`); nothing about its meaning changed.

## Object-literal append

`xs += {amount: fee, code: "FEE"};` appends a new element to a collection of participants with the listed fields set.
Unlisted fields keep their defaults and quantum fields start at 0. The compiler checks that each field exists in the
element type, that none repeats, that the type of each value fits and that no quantum field is listed. It is a
statement of its own: not valid as a loop update, an expression, or for collections of numbers or text.

## Lint

`SPP_NUMERIC_UNASSIGNED` (warning): a numeric local declared without a value, or a numeric non-quantum field of a local
made with `new T()`, is read before any assignment in the text. Any earlier assignment, even in a branch, silences it.

## Parser note

Because a unit word may follow any expression, `a < b > c` (a chain of comparisons that would order a boolean) is
now a syntax error instead of a validator error. It was never valid.
