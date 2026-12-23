import java.io.IOException;
import java.math.BigDecimal;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.regex.Pattern;

/**
 * DateTime: an instant in UTC with millisecond precision, 0001-01-01T00:00:00.000Z to 9999-12-31T23:59:59.999Z. It
 * moves by fixed units (days, hours, minutes, seconds); (b - a) / n unit is the floor of the millisecond distance
 * divided by n units. Text is exactly YYYY-MM-DDTHH:MM:SS(.S{1,3})?Z in and YYYY-MM-DDTHH:MM:SS.SSSZ out. Storage is
 * TIMESTAMP(3) WITH TIME ZONE bound at offset zero, never through java.sql.Timestamp or the JVM time zone.
 */
public final class SppDateTimes {
    private SppDateTimes() { }

    static final long MIN_MILLIS = -62135596800000L;
    static final long MAX_MILLIS = 253402300799999L;
    public static final long DAYS = 86_400_000L, HOURS = 3_600_000L, MINUTES = 60_000L, SECONDS = 1_000L;
    private static final Pattern FORM = Pattern.compile(
            "([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\\.([0-9]{1,3}))?Z");

    public static Instant required(Instant value) {
        if (value == null) throw new BusinessException("SPP_DATE_NULL");
        return value;
    }

    static Instant checked(long millis) {
        if (millis < MIN_MILLIS || millis > MAX_MILLIS) throw new BusinessException("SPP_DATE_RANGE");
        return Instant.ofEpochMilli(millis);
    }

    /** A literal checked by the compiler. */
    public static Instant ofEpochMilli(long millis) { return checked(millis); }

    private static long whole(BigDecimal count) {
        if (count == null) throw new BusinessException("SPP_DATE_NULL");
        try {
            return count.longValueExact();
        } catch (ArithmeticException fraction) {
            throw new BusinessException("SPP_DATE_AMOUNT");
        }
    }

    /** t + n unit (sign 1) or t - n unit (sign -1). */
    public static Instant shift(Instant value, BigDecimal count, long unit, int sign) {
        long amount = whole(count);
        required(value);
        try {
            return checked(Math.addExact(value.toEpochMilli(), Math.multiplyExact(Math.multiplyExact(amount, unit), (long) sign)));
        } catch (ArithmeticException outside) {
            throw new BusinessException("SPP_DATE_RANGE");
        }
    }

    /** (later - earlier) / n unit: floor of the millisecond distance divided by n units (toward negative infinity). */
    public static BigDecimal divide(Instant later, Instant earlier, BigDecimal count, long unit) {
        required(later);
        required(earlier);
        long amount = whole(count);
        if (amount <= 0) throw new BusinessException("SPP_DATE_AMOUNT");
        long divisor;
        try {
            divisor = Math.multiplyExact(amount, unit);
        } catch (ArithmeticException overflow) {
            throw new BusinessException("SPP_DATE_AMOUNT");
        }
        return BigDecimal.valueOf(Math.floorDiv(later.toEpochMilli() - earlier.toEpochMilli(), divisor));
    }

    public static int compare(Instant a, Instant b) { return required(a).compareTo(required(b)); }

    /** t in [a, b]: inclusive; an empty range (a after b) holds no instant. */
    public static boolean between(Instant value, Instant first, Instant last) {
        return required(value).compareTo(required(first)) >= 0 && value.compareTo(required(last)) <= 0;
    }

    /** t.date: the UTC calendar day. */
    public static LocalDate date(Instant value) { return LocalDate.ofInstant(required(value), ZoneOffset.UTC); }

    /** DateTime(d): midnight UTC of the day. */
    public static Instant of(LocalDate date) {
        if (date == null) throw new BusinessException("SPP_DATE_NULL");
        return checked(Math.multiplyExact(date.toEpochDay(), DAYS));
    }

    /** DateTime(text): the strict UTC form; anything else rejects with SPP_DATETIME_INVALID. */
    public static Instant parse(String text) {
        if (text == null) throw new BusinessException("SPP_DATE_NULL");
        var match = FORM.matcher(text);
        if (!match.matches()) throw new BusinessException("SPP_DATETIME_INVALID");
        int year = Integer.parseInt(match.group(1)), month = Integer.parseInt(match.group(2)), day = Integer.parseInt(match.group(3));
        int hour = Integer.parseInt(match.group(4)), minute = Integer.parseInt(match.group(5)), second = Integer.parseInt(match.group(6));
        if (month < 1 || month > 12 || day < 1 || day > java.time.YearMonth.of(Math.max(year, 1), month).lengthOfMonth()
                || hour > 23 || minute > 59 || second > 59)
            throw new BusinessException("SPP_DATETIME_INVALID");
        if (year < 1) throw new BusinessException("SPP_DATE_RANGE");
        String fraction = match.group(7) == null ? "" : match.group(7);
        int millis = fraction.isEmpty() ? 0 : Integer.parseInt((fraction + "00").substring(0, 3));
        long days = LocalDate.of(year, month, day).toEpochDay();
        return checked((days * 86_400L + hour * 3600L + minute * 60L + second) * 1000L + millis);
    }

    /** The output form, always 24 characters. */
    public static String text(Instant value) {
        if (value == null) return null;
        long millis = value.toEpochMilli();
        long seconds = Math.floorDiv(millis, 1000L);
        var day = LocalDate.ofEpochDay(Math.floorDiv(seconds, 86_400L));
        long inDay = Math.floorMod(seconds, 86_400L);
        return String.format(java.util.Locale.ROOT, "%04d-%02d-%02dT%02d:%02d:%02d.%03dZ", day.getYear(), day.getMonthValue(),
                day.getDayOfMonth(), inDay / 3600, inDay / 60 % 60, inDay % 60, Math.floorMod(millis, 1000L));
    }

    /** JSON of a DateTime field: canonical text out. */
    public static final class Writer extends com.fasterxml.jackson.databind.JsonSerializer<Instant> {
        @Override public void serialize(Instant value, com.fasterxml.jackson.core.JsonGenerator out,
                                        com.fasterxml.jackson.databind.SerializerProvider provider) throws IOException {
            out.writeString(text(value));
        }
    }

    /** JSON of a DateTime field: strict text in; anything else rejects with SPP_DATETIME_INVALID. */
    public static final class Reader extends com.fasterxml.jackson.databind.JsonDeserializer<Instant> {
        @Override public Instant deserialize(com.fasterxml.jackson.core.JsonParser in,
                                             com.fasterxml.jackson.databind.DeserializationContext context) throws IOException {
            if (in.currentToken() == com.fasterxml.jackson.core.JsonToken.VALUE_NULL) return null;
            if (in.currentToken() != com.fasterxml.jackson.core.JsonToken.VALUE_STRING) throw new BusinessException("SPP_DATETIME_INVALID");
            return parse(in.getText());
        }
    }

    /** The DateTime rejection behind a request that could not be read, or null. */
    public static String rejection(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause())
            if (cause instanceof BusinessException rejected && rejected.getMessage() != null
                    && (rejected.getMessage().equals("SPP_DATETIME_INVALID") || rejected.getMessage().startsWith("SPP_DATE_")))
                return rejected.getMessage();
        return null;
    }

    /** A scenario request whose body is unreadable only because a DateTime text is not a UTC instant: that rejection. */
    @org.springframework.web.bind.annotation.RestControllerAdvice
    @org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE)
    public static class UnreadableInstants {
        @org.springframework.web.bind.annotation.ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
        public org.springframework.http.ResponseEntity<java.util.Map<String, Object>> unreadable(
                org.springframework.http.converter.HttpMessageNotReadableException failure) {
            String code = rejection(failure);
            if (code == null) throw failure;
            return org.springframework.http.ResponseEntity.badRequest().body(java.util.Map.of("error", code));
        }
    }

    /** A TIMESTAMP WITH TIME ZONE column. */
    public static final class Column extends org.apache.ibatis.type.BaseTypeHandler<Instant> {
        @Override public void setNonNullParameter(PreparedStatement statement, int index, Instant value,
                                                  org.apache.ibatis.type.JdbcType type) throws SQLException {
            statement.setObject(index, OffsetDateTime.ofInstant(value, ZoneOffset.UTC));
        }

        @Override public Instant getNullableResult(ResultSet rows, String column) throws SQLException {
            return instant(rows.getObject(column, OffsetDateTime.class));
        }

        @Override public Instant getNullableResult(ResultSet rows, int index) throws SQLException {
            return instant(rows.getObject(index, OffsetDateTime.class));
        }

        @Override public Instant getNullableResult(CallableStatement call, int index) throws SQLException {
            return instant(call.getObject(index, OffsetDateTime.class));
        }

        private static Instant instant(OffsetDateTime value) { return value == null ? null : value.toInstant(); }
    }
}
