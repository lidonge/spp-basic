import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;

final class SppDates {
    private SppDates() { }

    @FunctionalInterface
    interface Shift {
        LocalDate apply(LocalDate date, long count);
    }

    static LocalDate required(LocalDate date) {
        if (date == null) throw new BusinessException("SPP_DATE_NULL");
        return date;
    }

    static LocalDate shift(LocalDate date, BigDecimal count, Shift shift) {
        if (count == null) throw new BusinessException("SPP_DATE_NULL");
        long number;
        try {
            number = count.longValueExact();
        } catch (ArithmeticException invalid) {
            throw new BusinessException("SPP_DATE_AMOUNT");
        }
        try {
            return shift.apply(required(date), number);
        } catch (DateTimeException | ArithmeticException outside) {
            throw new BusinessException("SPP_DATE_RANGE");
        }
    }

    // Encoded calendar values use the same Gregorian validation as the native runtime.
    private static LocalDate decode(BigDecimal encoded) {
        if (encoded == null) throw new IllegalArgumentException("MISSING_CALENDAR_DATE");
        try {
            int value = encoded.intValueExact();
            if (value < 10101 || value > 99991231) throw new IllegalArgumentException("INVALID_CALENDAR_DATE");
            return LocalDate.of(value / 10000, value / 100 % 100, value % 100);
        } catch (DateTimeException | ArithmeticException invalid) {
            throw new IllegalArgumentException("INVALID_CALENDAR_DATE", invalid);
        }
    }

    static boolean isGregorianDate(BigDecimal encoded) {
        try {
            decode(encoded);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static BigDecimal dateYear(BigDecimal encoded) { return BigDecimal.valueOf(decode(encoded).getYear()); }
    static BigDecimal dateMonth(BigDecimal encoded) { return BigDecimal.valueOf(decode(encoded).getMonthValue()); }
    static BigDecimal dateDay(BigDecimal encoded) { return BigDecimal.valueOf(decode(encoded).getDayOfMonth()); }
    static BigDecimal dateEpochDay(BigDecimal encoded) { return BigDecimal.valueOf(decode(encoded).toEpochDay()); }
}
