import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;

public final class SppDates {
    private SppDates() { }

    @FunctionalInterface
    public interface Shift {
        LocalDate apply(LocalDate date, long count);
    }

    public static LocalDate required(LocalDate date) {
        if (date == null) throw new BusinessException("SPP_DATE_NULL");
        return date;
    }

    public static LocalDate shift(LocalDate date, BigDecimal count, Shift shift) {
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

    public static boolean isGregorianDate(BigDecimal encoded) {
        try {
            decode(encoded);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static BigDecimal dateYear(BigDecimal encoded) { return BigDecimal.valueOf(decode(encoded).getYear()); }
    public static BigDecimal dateMonth(BigDecimal encoded) { return BigDecimal.valueOf(decode(encoded).getMonthValue()); }
    public static BigDecimal dateDay(BigDecimal encoded) { return BigDecimal.valueOf(decode(encoded).getDayOfMonth()); }
    public static BigDecimal dateEpochDay(BigDecimal encoded) { return BigDecimal.valueOf(decode(encoded).toEpochDay()); }
}
