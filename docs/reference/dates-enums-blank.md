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
The call form `isAsciiDigits(s)` and `parseUnsignedInteger` are retired the same way: use `s.isAsciiDigits` (digits only, no sign or point), `s.isDigital` and `#s`.
spp-migrate reports these calls; they cannot be rewritten mechanically because the field type has to change.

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
