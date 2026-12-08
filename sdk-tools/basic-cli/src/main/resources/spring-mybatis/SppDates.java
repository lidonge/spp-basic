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
}
