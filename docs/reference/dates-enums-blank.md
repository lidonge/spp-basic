# Dates, enum values, blank text (A-369 part 4a)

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
`isAsciiDigits` and `parseUnsignedInteger` are retired the same way: use `s.isDigital` and `#s`.
spp-migrate reports these calls; they cannot be rewritten mechanically because the field type has to change.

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
override. A DateTime cannot be a primary key, a unique index, a business number or an ordering key, and is refused in
quantum services and push groups.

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
