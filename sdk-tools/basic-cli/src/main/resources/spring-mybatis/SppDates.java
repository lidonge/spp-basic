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

    public static BigDecimal divide(LocalDate later, LocalDate earlier, BigDecimal count, java.time.temporal.ChronoUnit unit) {
        required(later);
        required(earlier);
        if (count == null) throw new BusinessException("SPP_DATE_NULL");
        try {
            long divisor = count.longValueExact();
            return BigDecimal.valueOf(unit.between(earlier, later) / divisor);
        } catch (ArithmeticException invalid) {
            throw new BusinessException("SPP_DATE_AMOUNT");
        }
    }

    /** Date(text): an ISO date yyyy-MM-dd that exists. */
    public static LocalDate parse(String text) {
        if (text == null) throw new BusinessException("SPP_DATE_NULL");
        if (text.length() != 10) throw new BusinessException("SPP_DATE_INVALID");
        try {
            return LocalDate.parse(text);
        } catch (DateTimeException invalid) {
            throw new BusinessException("SPP_DATE_INVALID");
        }
    }

    /** Date(y, m, d): rejects a day that does not exist. */
    public static LocalDate of(BigDecimal year, BigDecimal month, BigDecimal day) {
        if (year == null || month == null || day == null) throw new BusinessException("SPP_DATE_NULL");
        try {
            return LocalDate.of(year.intValueExact(), month.intValueExact(), day.intValueExact());
        } catch (DateTimeException | ArithmeticException invalid) {
            throw new BusinessException("SPP_DATE_INVALID");
        }
    }

    /** isDate(y, m, d): true when y-m-d is a real calendar day. */
    public static boolean isDate(BigDecimal year, BigDecimal month, BigDecimal day) {
        if (year == null || month == null || day == null) return false;
        try {
            LocalDate.of(year.intValueExact(), month.intValueExact(), day.intValueExact());
            return true;
        } catch (DateTimeException | ArithmeticException invalid) {
            return false;
        }
    }
}
