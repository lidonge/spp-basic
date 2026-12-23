package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.numeric.NumericDefaults;
import com.servpp.service.runtime.WireMappedEnum;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Per-request value handling of the generated APP tables: the conversions between JDBC values and the typed
 * properties of the generated models. Pure data functions; they look at the value and the requested type only,
 * never at a model.
 */
public final class RowValues {
    private static final ObjectMapper ENUM_MAPPER = new ObjectMapper();
    private RowValues() { }

    /** A JDBC value as the property type asks for it; a missing numeric fact is zero. */
    @SuppressWarnings("unchecked")
    public static <T> T of(Object value, Class<T> type) {
        Object converted = convert(value, type);
        if (converted == null) converted = NumericDefaults.zero(type);
        return (T) converted;
    }

    public static Object convert(Object value, Class<?> targetType) {
        if (value == null || targetType.isInstance(value)) return value;
        if (targetType == LocalDate.class && value instanceof java.sql.Date date) return date.toLocalDate();
        if (targetType == Instant.class && value instanceof Timestamp time) return time.toInstant();
        if (targetType == Instant.class && value instanceof java.time.OffsetDateTime time) return time.toInstant();
        if (targetType == java.time.LocalDateTime.class && value instanceof Timestamp time) return time.toLocalDateTime();
        if (targetType == String.class) return value.toString();
        if (targetType == BigDecimal.class && (value instanceof Number || value instanceof String)) return new BigDecimal(value.toString());
        if (targetType == java.math.BigInteger.class && (value instanceof Number || value instanceof String))
            return new BigDecimal(value.toString()).toBigIntegerExact();
        if (targetType == Integer.class && value instanceof Number number) return number.intValue();
        if (targetType == Long.class && value instanceof Number number) return number.longValue();
        if (targetType == Short.class && value instanceof Number number) return number.shortValue();
        if (targetType == Double.class && value instanceof Number number) return number.doubleValue();
        if (targetType == Float.class && value instanceof Number number) return number.floatValue();
        if (value instanceof String name && WireMappedEnum.class.isAssignableFrom(targetType)) return ENUM_MAPPER.convertValue(name, targetType);
        if (targetType.isEnum() && value instanceof String name) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object converted = Enum.valueOf((Class<? extends Enum>) targetType, name);
            return converted;
        }
        return value;
    }

    /** A property value as JDBC takes it. */
    public static Object jdbc(Object value) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof java.sql.Date || value instanceof Timestamp) return value;
        if (value instanceof WireMappedEnum mapped) return mapped.getValue();
        if (value instanceof Enum<?> item) return item.name();
        if (value instanceof LocalDate date) return java.sql.Date.valueOf(date);
        // A DateTime column is TIMESTAMP WITH TIME ZONE: bind the instant at offset zero, never through the JVM time zone.
        if (value instanceof Instant instant) return java.time.OffsetDateTime.ofInstant(instant, java.time.ZoneOffset.UTC);
        return value.toString();
    }

    /** A query value: enums by their stored spelling, everything else as given. */
    public static Object query(Object value) {
        if (value instanceof WireMappedEnum mapped) return mapped.getValue();
        if (value instanceof Enum<?> item) return item.name();
        return value;
    }

    public static void bind(PreparedStatement statement, List<?> values, int offset) throws SQLException {
        for (int i = 0; i < values.size(); i++) statement.setObject(i + offset, values.get(i));
    }

    public static String objectId(List<Object> keys) {
        return keys.size() == 1 ? String.valueOf(keys.get(0)) : CompositeObjectId.encode(keys);
    }

    /** A stored instant (TIMESTAMP WITH TIME ZONE read back, or the image's text), compared as an instant. */
    public static Instant storedInstant(Object value) {
        if (value instanceof Instant instant) return instant;
        if (value instanceof java.time.OffsetDateTime time) return time.toInstant();
        if (value instanceof Timestamp time) return time.toInstant();
        if (value instanceof String text) {
            try { return com.servpp.service.runtime.SppDateTimes.parse(text); } catch (RuntimeException invalid) { return null; }
        }
        return null;
    }

    /** A stored image may hold a Date as ISO text or as Jackson's [year, month, day] array; compare it as a date. */
    public static LocalDate storedDate(Object value) {
        if (value instanceof LocalDate date) return date;
        if (value instanceof java.sql.Date date) return date.toLocalDate();
        if (value instanceof List<?> parts && parts.size() == 3 && parts.stream().allMatch(Number.class::isInstance))
            return LocalDate.of(((Number) parts.get(0)).intValue(), ((Number) parts.get(1)).intValue(), ((Number) parts.get(2)).intValue());
        if (value instanceof String text) {
            try { return LocalDate.parse(text); } catch (java.time.format.DateTimeParseException invalid) { return null; }
        }
        return null;
    }
}
