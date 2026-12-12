package com.servpp.service.runtime;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * Runtime of the SPP date operators. A date is a calendar day without a time zone (java.time.LocalDate, database
 * DATE). Month and year arithmetic clamps to the end of the target month (Jan 31 + 1 month is Feb 28 or 29). A null
 * date operand of an operator other than == and != rejects with SPP_DATE_NULL. Nothing depends on the default
 * Locale or time zone.
 */
public final class SppDates {
    private SppDates() { }

    public enum Unit { DAYS, MONTHS, YEARS }

    /** {@code n unit}: a whole number of calendar units. */
    public record Quantity(long amount, Unit unit) { }

    /** {@code later - earlier}: the calendar distance, measured in whole units by {@link #div}. */
    public record Span(LocalDate from, LocalDate to) { }

    private static LocalDate nonNull(LocalDate value) {
        if (value == null) throw new DateRejection(DateRejection.NULL, "A date operand is null");
        return value;
    }

    /** {@code n day(s)}, {@code n month(s)}, {@code n year(s)}. */
    public static Quantity quantity(BigDecimal count, Unit unit) {
        if (count == null) throw new DateRejection(DateRejection.NULL, "A date quantity is null");
        try { return new Quantity(count.longValueExact(), unit); }
        catch (ArithmeticException fraction) {
            throw new DateRejection(DateRejection.AMOUNT, "A date quantity is a whole number of " + unit.name().toLowerCase() + ": " + count);
        }
    }

    /** {@code Date(text)}: an ISO date yyyy-MM-dd that exists; anything else rejects with SPP_DATE_INVALID. */
    public static LocalDate parse(String text) {
        if (text == null) throw new DateRejection(DateRejection.NULL, "A date text is null");
        if (text.length() != 10) throw new DateRejection(DateRejection.INVALID, "Not an ISO date yyyy-MM-dd: " + text);
        try { return LocalDate.parse(text); }
        catch (DateTimeException invalid) { throw new DateRejection(DateRejection.INVALID, "Not an ISO date yyyy-MM-dd: " + text); }
    }

    /** {@code Date(y, m, d)}: rejects a day that does not exist (SPP_DATE_INVALID); {@link #isDate} tests without rejecting. */
    public static LocalDate of(BigDecimal year, BigDecimal month, BigDecimal day) {
        if (year == null || month == null || day == null) throw new DateRejection(DateRejection.NULL, "A date part is null");
        try { return LocalDate.of(year.intValueExact(), month.intValueExact(), day.intValueExact()); }
        catch (DateTimeException | ArithmeticException invalid) {
            throw new DateRejection(DateRejection.INVALID, "Not a calendar day: " + year + "-" + month + "-" + day);
        }
    }

    /** {@code isDate(y, m, d)}: true when y-m-d is a real calendar day (a null part is not). */
    public static boolean isDate(BigDecimal year, BigDecimal month, BigDecimal day) {
        if (year == null || month == null || day == null) return false;
        try { LocalDate.of(year.intValueExact(), month.intValueExact(), day.intValueExact()); return true; }
        catch (DateTimeException | ArithmeticException invalid) { return false; }
    }

    public static LocalDate plus(LocalDate date, Quantity quantity) { return shift(nonNull(date), quantity, 1); }

    public static LocalDate minus(LocalDate date, Quantity quantity) { return shift(nonNull(date), quantity, -1); }

    private static LocalDate shift(LocalDate date, Quantity quantity, int sign) {
        try {
            long amount = Math.multiplyExact(quantity.amount(), (long) sign);
            return switch (quantity.unit()) {
                case DAYS -> date.plusDays(amount);
                case MONTHS -> date.plusMonths(amount);
                case YEARS -> date.plusYears(amount);
            };
        } catch (DateTimeException | ArithmeticException outside) {
            throw new DateRejection(DateRejection.RANGE, "Date outside the supported calendar range: " + date + " " + (sign < 0 ? "-" : "+") + " " + quantity);
        }
    }

    /** {@code later - earlier}. */
    public static Span difference(LocalDate later, LocalDate earlier) { return new Span(nonNull(earlier), nonNull(later)); }

    /** {@code (later - earlier) / n unit}: the number of whole units between the dates, divided by n, truncated toward zero. */
    public static long div(Span span, Quantity quantity) {
        if (quantity.amount() == 0) throw new DateRejection(DateRejection.AMOUNT, "Division by a zero date quantity");
        long units = switch (quantity.unit()) {
            case DAYS -> ChronoUnit.DAYS.between(span.from(), span.to());
            case MONTHS -> ChronoUnit.MONTHS.between(span.from(), span.to());
            case YEARS -> ChronoUnit.YEARS.between(span.from(), span.to());
        };
        return units / quantity.amount();
    }

    public static boolean same(LocalDate a, LocalDate b) { return Objects.equals(a, b); }

    public static int compare(LocalDate a, LocalDate b) { return nonNull(a).compareTo(nonNull(b)); }

    /** {@code d in [a, b]}: inclusive; an empty range (a after b) holds no date. */
    public static boolean between(LocalDate date, LocalDate first, LocalDate last) {
        return nonNull(date).compareTo(nonNull(first)) >= 0 && date.compareTo(nonNull(last)) <= 0;
    }

    public static int year(LocalDate date) { return nonNull(date).getYear(); }
    public static int month(LocalDate date) { return nonNull(date).getMonthValue(); }
    public static int day(LocalDate date) { return nonNull(date).getDayOfMonth(); }
    /** ISO day of week: Monday 1 to Sunday 7. */
    public static int dayOfWeek(LocalDate date) { return nonNull(date).getDayOfWeek().getValue(); }
    public static int dayOfYear(LocalDate date) { return nonNull(date).getDayOfYear(); }
    public static boolean isLeapYear(LocalDate date) { return nonNull(date).isLeapYear(); }
    public static int daysInMonth(LocalDate date) { return nonNull(date).lengthOfMonth(); }
    public static LocalDate monthStart(LocalDate date) { return nonNull(date).withDayOfMonth(1); }
    public static LocalDate monthEnd(LocalDate date) { return nonNull(date).withDayOfMonth(date.lengthOfMonth()); }
    public static LocalDate yearStart(LocalDate date) { return nonNull(date).withDayOfYear(1); }
    public static LocalDate yearEnd(LocalDate date) { return nonNull(date).withDayOfYear(date.lengthOfYear()); }
}
