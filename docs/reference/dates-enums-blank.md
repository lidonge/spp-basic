# Dates, enum values, blank text (syntax consolidation, part 4a)

## Date literal

```spp
const Date Cutoff = Date("2026-12-31");
atomic calculate open(Clock) {
    clock.day = Date("2026-12-10");
    clock.end = Date(2026, 12, 31);
    clock.valid = isDate(clock.y, clock.m, clock.d);
}
```

`Date("yyyy-mm-dd")` and `Date(y, m, d)` build a `Date`. A constant argument that is not a calendar day is a compile
error; a computed one rejects with `SPP_DATE_INVALID`. `isDate(y, m, d)` tests parts without rejecting. Java and Spring
emit `java.time.LocalDate` (`SppDates`), TypeScript emits ISO strings.

Dates are never 8-digit integers any more. `isGregorianDate`, `dateYear`, `dateMonth`, `dateDay`, `dateEpochDay` and
`addUtcMonths` are `SPP_LEGACY_SYNTAX`: keep the field a `Date` and use `d.year`, `d.month`, `d.day`, `d + n months`.
spp-migrate reports these date calls because the field type has to change.

The function calls `isAsciiDigits(s)` and `parseUnsignedInteger(s)` are also retired.
Use the property `s.isAsciiDigits` to guard `#s` for unsigned integers. Use `s.isDigital` for signed decimals.

## DateTime: an instant

```spp
const DateTime Launch = DateTime("2026-12-10T10:00:00Z");
atomic calculate plan(Slot) {
    slot.ends = slot.starts + 90 minutes;
    slot.minutes = (slot.ends - slot.starts) / 1 minute;
    slot.open = slot.now in [slot.starts, slot.ends] && slot.starts >= Launch;
    slot.day = slot.starts.date;
    slot.midnight = DateTime(slot.day);
}
```

A `DateTime` is a point in time in UTC with millisecond precision, from `0001-01-01T00:00:00.000Z` to
`9999-12-31T23:59:59.999Z`. Its only text is `YYYY-MM-DDTHH:MM:SSZ` with an optional fraction of one to three digits
before the upper-case `Z`; offsets, lower-case letters, a space for `T`, missing seconds and leap seconds are refused.
A constant text that is not such an instant is a compile error; a request field or `DateTime(text)` at run time rejects
with `SPP_DATETIME_INVALID` (a JSON number is refused too), and a year before 1 with `SPP_DATE_RANGE`. Replies carry the
canonical text with three fraction digits.

It moves by fixed units only: `days`, `hours`, `minutes`, `seconds`, by a whole number (`SPP_DATE_AMOUNT` otherwise).
`(b - a) / n unit` is a whole count rounded toward negative infinity: `(a - b) / 1 minute` of a 30-second difference
is `-1`. This differs from `Date`, whose `(b - a) / 1 day` truncates toward zero. Leaving the range rejects with
`SPP_DATE_RANGE`. `t.date` is the UTC calendar day; calendar parts are read from it (`t.date.year`). Date and DateTime
never mix implicitly: write `t.date` or `DateTime(d)` (midnight UTC). A `const Date` cannot be built with
`DateTime(...)`, nor a `const DateTime` with `Date(...)`.

Java and Spring emit `java.time.Instant` (`SppDateTimes`), TypeScript a millisecond number (`datetimes.ts`); none of
them depends on the JVM, Node or database session zone. The column is `timestamp(3) with time zone` and has no APP
override. A DateTime cannot be a primary key, a unique index, a business number or an ordering key. The key restriction
also applies to DateTime fields reached through a participant path, and an index (unique or not) over a path through a
collection (`Stamp.many.at`) is refused as a collection path, whatever the type. DateTime operators are refused in quantum services
and push groups. A push group also rejects a member whose request, reply or reachable participants carry a DateTime
field, because a DateTime has no push wire form yet.

A DateTime inside an array element or a nested participant (`Leg[] legs` with `DateTime dep`, `Leg lead`, a
`DateTime[]` field) is stored in the participant's JSON facts as the same canonical text on every target, so a value
read back equals the value written. The same holds for an inline performer column (`performers inline`) and for the
stored result an idempotent request replays.
Inside a filter a path must end on the compared field itself: `legs[dep >= cutoff]`
works, `legs[dep.date == d]` is refused (a property such as `.date` at the end of a filter path). Compute it in a loop
(`for (Leg l : roster.legs) { if (l.dep.date == d) ... }`) or compare an instant range
(`legs[dep >= DateTime(d) && dep < DateTime(d) + 1 days]`).

A DateTime column can be a repository query condition (`repository rows where (starts >= window.low) first 10 fromLow;`,
with an APP index on the column); every target compares it as an instant, never through a session or JVM time zone.

A Date in a request (body, path, query; in an array element or a nested participant too) is the text `YYYY-MM-DD` of a
real calendar day, a four-digit year (native, Spring and TypeScript read it the same way). Anything else (a number, an
array, a text with a time or an offset, `""`, `2026-2-3`, `2026-02-30`, a signed year) is refused before the scenario
runs with `SPP_DATE_INVALID`, status 400 on every target and route unless the APP maps that code to another status (the envelope
answers `{"error": "SPP_DATE_INVALID"}`);
`null` and an absent Date stay empty. Only the request is strict: facts already stored, and every reply, are read and
written as before. A computed Date beyond year 9999 prints with a sign (`+10000-01-01`), which a request cannot send
back (known limitation).

A request whose DateTime text is not a UTC instant, in the body, the path or the query, is refused before the scenario
runs, in the shape the route gives any body it cannot read: the `/api` envelope answers 400
`{"error": "SPP_DATETIME_INVALID"}` (native adds a `"detail"`); a REST route answers problem+json with the code and the
status declared for that code in the APP. If the code has no entry, the route uses the declared `fallback`, or 400
when there is none. Spring derived routes and Nest use only 4xx entries and fallbacks, as described under
[`@rejectionStatus`](../app-interface-adapters.md). Every reply writes a DateTime as `YYYY-MM-DDTHH:MM:SS.SSSZ`.

An array of participants such as `Leg[]` requires an object at each position. A request containing
`{"legs":[{},null]}` fails before the scenario runs. Native, Spring and TypeScript answer HTTP 400 with
`MALFORMED_REQUEST` in the envelope's `error` or the REST problem's `code`.

A scalar array (`String`, `long`, `int`, decimal, `boolean`, `Date`, `DateTime` or enum) on the TypeScript target keeps
`null` elements at their position in a request, in storage and in a fact read from a domain that plays a role, as the
native and Spring targets do. OpenAPI marks the items of these arrays as nullable. Reading the middle position
of `[1, null, 3]` in a numeric calculation gives zero. The array still contains `null`, and an out-of-range
position still rejects with `SPP_ARRAY_RANGE`. A `Date[]` reply writes each date as `YYYY-MM-DD`.

A technical service sees a DateTime fact as canonical
text (`YYYY-MM-DDTHH:MM:SS.SSSZ`), the same form as in requests, replies and storage. A dotted path to a DateTime
(`Stamp.holder.at`) cannot be a primary key or a unique index, and the diagnostic names the full path. Over a
single-valued (participant) path, a non-unique index, or a unique index on a String the path reaches, is allowed. An
index, unique or not, over a path through a collection (`index k(Stamp.many.code)`, or on the collection itself) is
rejected at compile time; declare it on the table of the element type if that has one.

## Enum with values

```spp
Enum Period(int months, int days) { MONTHLY(1, 0), WEEKLY(0, 7) }
Role Plan { Period period; int months; }
atomic calculate c(Plan) { plan.months = plan.period.months; }
```

Value fields are declared once on the enum and every member gives every value, as a literal (a sign is allowed). The
read `plan.period.months` compiles to a table lookup (a conditional chain), with no runtime object.

## Blank text

`s.isBlank` is `s == BLANK`. What BLANK matches (empty, spaces, NUL) is decided by the APP read settings, as before.

## APP forms

`argument(i, ...)`, `platform(i, ...)`, `singleton(i, ...)` and `persist(operation, target)` no longer parse; see
`docs/app-query-and-persist.md`. `spp-migrate` also converts old APP forms (`migrate-app-syntax` is folded into it).

## Upgrade note: TypeScript scalar arrays keep their null elements

- A null element of a scalar array used to be dropped when the TypeScript target read a request or a stored row, so the
  array became shorter. It now stays at its position, as on the native and Spring targets: `[1, null, 3]` is read back
  as three elements.
- The generated `model.ts` types a scalar array as `(T | null)[]` instead of `T[]`. TypeScript written by hand against
  the generated model (technical services, your own tests) may need to handle a `null` element under `strict`.
- A rule that reads a `null` element sees an unassigned value, as on native: a number counts as 0 and a loop runs over
  the element.

## Upgrade note for Spring collections

Spring now writes `[]` for an unassigned collection on a new model or a collection omitted from a request.
This applies to nested fields in REST requests and envelopes. A supplied `null` stays null, an empty array stays
empty, and a scalar array keeps its null elements. A null participant element still fails with HTTP 400
`MALFORMED_REQUEST`. Reading a stored SQL NULL still returns null. Clients that tested for null to detect
an unassigned collection should also accept an empty array.
