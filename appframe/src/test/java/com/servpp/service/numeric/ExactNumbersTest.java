package com.servpp.service.numeric;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import org.junit.Test;
import static org.junit.Assert.*;

public class ExactNumbersTest {
    @Test
    public void divisionKeepsExactQuotientsAndDefersRoundingToAssignment() {
        BigDecimal numerator = new BigDecimal("0.29");
        BigDecimal denominator = new BigDecimal("0.03");
        BigDecimal quotient = ExactNumbers.divide(numerator, denominator);
        assertEquals(numerator.divide(denominator, MathContext.DECIMAL128), quotient);
        assertEquals(new BigDecimal("9"), ExactNumbers.specification(quotient, 15, 0, RoundingMode.DOWN));
        assertEquals(quotient, new DecimalNumericAdapter().divideIntermediate(numerator, denominator));
        BigDecimal exact = new BigDecimal("123456789012345678901234567890123456789.00");
        assertEquals(exact, ExactNumbers.divide(exact, BigDecimal.ONE));
        assertArithmeticRejection(() -> ExactNumbers.divide(numerator, BigDecimal.ZERO));
    }

    /** A zero divisor is the caller's QUANTUM_AMOUNT_ARITHMETIC on every division and remainder path. */
    @Test
    public void aZeroDivisorIsTheArithmeticRejection() {
        var adapter = new DecimalNumericAdapter();
        assertArithmeticRejection(() -> ExactNumbers.divideRounded(BigDecimal.ONE, BigDecimal.ZERO, 2, RoundingMode.DOWN));
        assertArithmeticRejection(() -> ExactNumbers.remainder(BigDecimal.ONE, new BigDecimal("0.00")));
        assertArithmeticRejection(() -> adapter.divideIntermediate(BigDecimal.ONE, BigDecimal.ZERO));
        assertArithmeticRejection(() -> adapter.divideRounded(BigDecimal.ONE, BigDecimal.ZERO, 2, RoundingMode.DOWN));
        assertArithmeticRejection(() -> adapter.remainder(BigDecimal.ONE, BigDecimal.ZERO));
        assertEquals(new BigDecimal("1"), ExactNumbers.remainder(new BigDecimal("7"), new BigDecimal("3")));
        // A physical representation failure is no caller rejection.
        assertFalse(catchFailure(() -> ExactNumbers.doubleExact(new BigDecimal("0.1234567890123456789")))
                instanceof com.servpp.amount.AmountException);
    }

    /** A physical numeric specification the value does not fit, in integer or fractional digits, is the caller's rejection. */
    @Test
    public void aValueBeyondAPhysicalSpecificationIsTheArithmeticRejection() {
        assertEquals(new BigDecimal("123.45"), ExactNumbers.specification(new BigDecimal("123.45"), 5, 2));
        assertArithmeticRejection(() -> ExactNumbers.specification(new BigDecimal("1234.56"), 5, 2));
        assertArithmeticRejection(() -> ExactNumbers.specification(new BigDecimal("1.234"), 5, 2));
        assertArithmeticRejection(() -> ExactNumbers.specification(new BigDecimal("1.234"), 5, 2, RoundingMode.UNNECESSARY));
        assertEquals(new BigDecimal("1.23"), ExactNumbers.specification(new BigDecimal("1.234"), 5, 2, RoundingMode.DOWN));
    }

    private static void assertArithmeticRejection(Runnable division) {
        var failure = catchFailure(division);
        assertTrue(String.valueOf(failure), failure instanceof com.servpp.amount.AmountException);
        assertEquals(com.servpp.amount.AmountException.ARITHMETIC, ((com.servpp.amount.AmountException) failure).code());
    }

    private static RuntimeException catchFailure(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            return failure;
        }
        throw new AssertionError("no failure");
    }

    @Test
    public void wideQuotientIsRoundedOnceAtTheTargetScale() {
        BigDecimal dividend = new BigDecimal("1" + "0".repeat(59));
        BigDecimal divisor = new BigDecimal("3");
        // 10^59 / 3 rounded DOWN at scale 0 is 59 threes, not a decimal128 round trip.
        assertEquals(new BigDecimal("3".repeat(59)), ExactNumbers.divideRounded(dividend, divisor, 0, RoundingMode.DOWN));
        // 0.99...9 (40 nines) rounded DOWN at scale 0 is 0; an intermediate HALF_EVEN round would give 1.
        BigDecimal nines = new BigDecimal("0." + "9".repeat(40));
        assertEquals(BigDecimal.ZERO, ExactNumbers.divideRounded(nines, BigDecimal.ONE, 0, RoundingMode.DOWN));
        assertEquals(new BigDecimal("3".repeat(59)), ExactNumbers.divide(dividend, divisor).setScale(0, RoundingMode.DOWN));
    }

    @Test
    public void physicalFloatingRepresentationRoundTripsItsCanonicalDecimalValue() {
        assertEquals(new BigDecimal("0.1"), ExactNumbers.decimal(0.1d));
        assertEquals(new BigDecimal("0.1"), ExactNumbers.decimal(0.1f));
        assertEquals(0.1d, ExactNumbers.doubleExact(new BigDecimal("0.1")), 0);
        assertEquals(0.1f, ExactNumbers.floatExact(new BigDecimal("0.1")), 0);
        assertEquals(new BigDecimal("9223372036854775807"), ExactNumbers.decimal(Long.MAX_VALUE));
        assertEquals(new BigDecimal("123456789012345678901234567890"),
                ExactNumbers.decimal(new BigInteger("123456789012345678901234567890")));
    }

    @Test
    public void physicalCapacityFailuresNeverSilentlyRoundOrOverflow() {
        assertThrows(ArithmeticException.class, () -> ExactNumbers.doubleExact(new BigDecimal("0.1234567890123456789")));
        assertThrows(ArithmeticException.class, () -> ExactNumbers.doubleExact(new BigDecimal("1e1000")));
        assertThrows(ArithmeticException.class, () -> ExactNumbers.doubleExact(new BigDecimal("1e-1000")));
        assertThrows(ArithmeticException.class, () -> ExactNumbers.floatExact(new BigDecimal("0.123456789")));
        assertThrows(ArithmeticException.class, () -> ExactNumbers.decimal(Double.NaN));
        assertThrows(ArithmeticException.class, () -> ExactNumbers.decimal(Float.POSITIVE_INFINITY));
    }
}
