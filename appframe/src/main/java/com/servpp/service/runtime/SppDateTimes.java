package com.servpp.service.runtime;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Runtime of the SPP DateTime operators. A DateTime is an instant in UTC with millisecond precision
 * (java.time.Instant), from 0001-01-01T00:00:00.000Z to 9999-12-31T23:59:59.999Z. It moves by fixed units only (days,
 * hours, minutes, seconds); a duration exists only as (b - a) / n unit, the floor of the millisecond distance divided
 * by n units. Text is exactly YYYY-MM-DDTHH:MM:SS(.S{1,3})?Z on input and YYYY-MM-DDTHH:MM:SS.SSSZ on output. Nothing
 * depends on the default Locale or time zone. Rejections reuse the date codes, plus SPP_DATETIME_INVALID for text.
 */
public final class SppDateTimes {
    private SppDateTimes() { }

    public static final String INVALID = "SPP_DATETIME_INVALID";
    public static final long MIN_MILLIS = -62135596800000L;
    public static final long MAX_MILLIS = 253402300799999L;
    private static final Pattern FORM = Pattern.compile(
            "([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\\.([0-9]{1,3}))?Z");

    public enum Unit {
        DAYS(86_400_000L), HOURS(3_600_000L), MINUTES(60_000L), SECONDS(1_000L);
        final long millis;
        Unit(long millis) { this.millis = millis; }
    }

    /** {@code n unit}: a whole number of fixed units. */
    public record Quantity(long amount, Unit unit) { }

    /** {@code later - earlier}: only ever divided by a quantity. */
    public record Span(Instant from, Instant to) { }

    private static Instant nonNull(Instant value) {
        if (value == null) throw new DateRejection(DateRejection.NULL, "A DateTime operand is null");
        return value;
    }

    private static Instant checked(long millis) {
        if (millis < MIN_MILLIS || millis > MAX_MILLIS)
            throw new DateRejection(DateRejection.RANGE, "DateTime outside 0001-01-01T00:00:00.000Z..9999-12-31T23:59:59.999Z: " + millis + " ms");
        return Instant.ofEpochMilli(millis);
    }

    /** A literal checked by the compiler. */
    public static Instant ofEpochMilli(long millis) { return checked(millis); }

    public static Quantity quantity(BigDecimal count, Unit unit) {
        if (count == null) throw new DateRejection(DateRejection.NULL, "A DateTime quantity is null");
        try { return new Quantity(count.longValueExact(), unit); }
        catch (ArithmeticException fraction) {
            throw new DateRejection(DateRejection.AMOUNT, "A DateTime quantity is a whole number of " + unit.name().toLowerCase() + ": " + count);
        }
    }

    /** {@code DateTime(text)}: the strict UTC form; anything else rejects with SPP_DATETIME_INVALID. */
    public static Instant parse(String text) {
        if (text == null) throw new DateRejection(DateRejection.NULL, "A DateTime text is null");
        var match = FORM.matcher(text);
        if (!match.matches()) throw new DateRejection(INVALID, "Not a UTC instant YYYY-MM-DDTHH:MM:SS(.SSS)Z: " + text);
        int year = Integer.parseInt(match.group(1)), month = Integer.parseInt(match.group(2)), day = Integer.parseInt(match.group(3));
        int hour = Integer.parseInt(match.group(4)), minute = Integer.parseInt(match.group(5)), second = Integer.parseInt(match.group(6));
        if (month < 1 || month > 12 || day < 1 || day > java.time.YearMonth.of(Math.max(year, 1), month).lengthOfMonth()
                || hour > 23 || minute > 59 || second > 59)
            throw new DateRejection(INVALID, "Not a real UTC instant: " + text);
        if (year < 1) throw new DateRejection(DateRejection.RANGE, "DateTime before 0001-01-01T00:00:00.000Z: " + text);
        String fraction = match.group(7) == null ? "" : match.group(7);
        int millis = fraction.isEmpty() ? 0 : Integer.parseInt((fraction + "00").substring(0, 3));
        long days = LocalDate.of(year, month, day).toEpochDay();
        return checked((days * 86_400L + hour * 3600L + minute * 60L + second) * 1000L + millis);
    }

    /** The output form, always 24 characters: YYYY-MM-DDTHH:MM:SS.SSSZ. */
    public static String text(Instant value) {
        if (value == null) return null;
        long millis = value.toEpochMilli();
        long seconds = Math.floorDiv(millis, 1000L);
        var day = LocalDate.ofEpochDay(Math.floorDiv(seconds, 86_400L));
        long inDay = Math.floorMod(seconds, 86_400L);
        return String.format(java.util.Locale.ROOT, "%04d-%02d-%02dT%02d:%02d:%02d.%03dZ", day.getYear(), day.getMonthValue(),
                day.getDayOfMonth(), inDay / 3600, inDay / 60 % 60, inDay % 60, Math.floorMod(millis, 1000L));
    }

    /** {@code DateTime(d)}: midnight UTC of the day. */
    public static Instant of(LocalDate date) {
        if (date == null) throw new DateRejection(DateRejection.NULL, "A date operand is null");
        return checked(Math.multiplyExact(date.toEpochDay(), 86_400_000L));
    }

    /** {@code t.date}: the UTC calendar day. */
    public static LocalDate date(Instant value) {
        return LocalDate.ofInstant(nonNull(value), ZoneOffset.UTC);
    }

    public static Instant plus(Instant value, Quantity quantity) { return shift(nonNull(value), quantity, 1); }

    public static Instant minus(Instant value, Quantity quantity) { return shift(nonNull(value), quantity, -1); }

    private static Instant shift(Instant value, Quantity quantity, int sign) {
        try {
            return checked(Math.addExact(value.toEpochMilli(), Math.multiplyExact(Math.multiplyExact(quantity.amount(), quantity.unit().millis), (long) sign)));
        } catch (ArithmeticException outside) {
            throw new DateRejection(DateRejection.RANGE, "DateTime outside the supported range: " + text(value) + " " + (sign < 0 ? "-" : "+") + " " + quantity);
        }
    }

    public static Span difference(Instant later, Instant earlier) { return new Span(nonNull(earlier), nonNull(later)); }

    /** {@code (later - earlier) / n unit}: floor of the millisecond distance divided by n units (toward negative infinity). */
    public static long div(Span span, Quantity quantity) {
        if (quantity.amount() <= 0) throw new DateRejection(DateRejection.AMOUNT, "A DateTime duration divides by a positive quantity: " + quantity.amount());
        long unit;
        try { unit = Math.multiplyExact(quantity.amount(), quantity.unit().millis); }
        catch (ArithmeticException overflow) { throw new DateRejection(DateRejection.AMOUNT, "A DateTime duration quantity is too large: " + quantity.amount()); }
        return Math.floorDiv(span.to().toEpochMilli() - span.from().toEpochMilli(), unit);
    }

    public static boolean same(Instant a, Instant b) { return Objects.equals(a, b); }

    public static int compare(Instant a, Instant b) { return nonNull(a).compareTo(nonNull(b)); }

    /** {@code t in [a, b]}: inclusive; an empty range (a after b) holds no instant. */
    public static boolean between(Instant value, Instant first, Instant last) {
        return nonNull(value).compareTo(nonNull(first)) >= 0 && value.compareTo(nonNull(last)) <= 0;
    }
}
