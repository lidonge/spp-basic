package com.servpp.lang.general.expr;

import java.util.regex.Pattern;

/**
 * The one text form of a DateTime: {@code YYYY-MM-DDTHH:MM:SS(.S{1,3})?Z}, upper-case T and Z, UTC only, from
 * 0001-01-01T00:00:00.000Z to 9999-12-31T23:59:59.999Z. The compiler checks constant literals with it; the runtimes of
 * the three targets implement the same rule (SppDateTimes on native and Spring, datetimes.ts on TypeScript).
 * The format and the calendar are checked first (SPP_DATETIME_INVALID), the range after (SPP_DATE_RANGE).
 */
public final class InstantText {
    private InstantText() { }

    public static final Pattern FORM = Pattern.compile("([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\\.([0-9]{1,3}))?Z");

    /** Null when the text is a DateTime in range; otherwise why it is not. */
    public static String problem(String text) {
        var match = FORM.matcher(text);
        if (!match.matches())
            return "\"" + text + "\" is not a DateTime: write YYYY-MM-DDTHH:MM:SSZ (optionally .S to .SSS before Z), in UTC with an upper-case T and Z.";
        int year = Integer.parseInt(match.group(1)), month = Integer.parseInt(match.group(2)), day = Integer.parseInt(match.group(3));
        int hour = Integer.parseInt(match.group(4)), minute = Integer.parseInt(match.group(5)), second = Integer.parseInt(match.group(6));
        if (month < 1 || month > 12 || day < 1 || day > java.time.YearMonth.of(Math.max(year, 1), month).lengthOfMonth()
                || hour > 23 || minute > 59 || second > 59)
            return "\"" + text + "\" is not a real UTC instant.";
        if (year < 1) return "SPP_DATE_RANGE: \"" + text + "\" is before 0001-01-01T00:00:00.000Z.";
        return null;
    }

    /** Milliseconds since 1970-01-01T00:00:00Z of a text that {@link #problem} accepts. */
    public static long epochMillis(String text) {
        var match = FORM.matcher(text);
        if (!match.matches()) throw new IllegalArgumentException(text);
        String fraction = match.group(7) == null ? "" : match.group(7);
        int millis = fraction.isEmpty() ? 0 : Integer.parseInt((fraction + "00").substring(0, 3));
        long day = java.time.LocalDate.of(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3))).toEpochDay();
        long seconds = Integer.parseInt(match.group(4)) * 3600L + Integer.parseInt(match.group(5)) * 60L + Integer.parseInt(match.group(6));
        return (day * 86_400L + seconds) * 1000L + millis;
    }
}
