package com.servpp.service.numeric;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;

/** Physical conversions either preserve the exact value or fail. */
public final class ExactNumbers {
    private ExactNumbers() { }

    public static BigDecimal specification(BigDecimal value, int precision, int scale) {
        return specification(value, precision, scale, RoundingMode.UNNECESSARY);
    }

    public static BigDecimal specification(BigDecimal value, int precision, int scale, RoundingMode rounding) {
        if (value == null) return null;
        BigDecimal represented;
        try {
            represented = value.setScale(scale, rounding);
        } catch (ArithmeticException fractionalExcess) {
            // Fractional digits beyond the scale are the caller's amount rejection too (TypeScript assignDecimal mode 7).
            throw new com.servpp.amount.AmountException(com.servpp.amount.AmountException.ARITHMETIC, "scale " + scale + " exceeded");
        }
        // A result beyond its declared precision is the caller's amount rejection, as on Spring and TypeScript.
        if (represented.precision() > precision)
            throw new com.servpp.amount.AmountException(com.servpp.amount.AmountException.ARITHMETIC, "precision " + precision + " exceeded");
        return represented;
    }

    /** A business number assigned to an int, long or short: outside that range it is the caller's amount rejection. */
    public static long integral(BigDecimal value, String type) {
        try {
            return switch (type) {
                case "short" -> value.shortValueExact();
                case "int" -> value.intValueExact();
                default -> value.longValueExact();
            };
        } catch (ArithmeticException outOfRange) {
            throw new com.servpp.amount.AmountException(com.servpp.amount.AmountException.ARITHMETIC, type + " range exceeded");
        }
    }

    /**
     * A zero divisor is the caller's arithmetic rejection (QUANTUM_AMOUNT_ARITHMETIC), as on Spring and TypeScript.
     * Other ArithmeticExceptions (physical representation) stay internal failures.
     */
    static com.servpp.amount.AmountException divisionByZero() {
        return new com.servpp.amount.AmountException(com.servpp.amount.AmountException.ARITHMETIC, "division by zero");
    }

    /** Keeps terminating quotients exact and evaluates repeating quotients at decimal128 precision. */
    public static BigDecimal divide(BigDecimal dividend, BigDecimal divisor) {
        if (divisor.signum() == 0) throw divisionByZero();
        try {
            return dividend.divide(divisor);
        } catch (ArithmeticException nonExact) {
            // decimal128 for ordinary operands; wide quotients keep at least 19 fractional digits.
            int integerDigits = Math.max(1, (dividend.precision() - dividend.scale()) - (divisor.precision() - divisor.scale()) + 1);
            return dividend.divide(divisor, new MathContext(Math.max(34, integerDigits + 19), RoundingMode.HALF_EVEN));
        }
    }

    /** One rounding: the quotient is computed directly at the target scale. */
    public static BigDecimal divideRounded(BigDecimal dividend, BigDecimal divisor, int places, RoundingMode mode) {
        if (divisor.signum() == 0) throw divisionByZero();
        return dividend.divide(divisor, places, mode);
    }

    public static BigDecimal remainder(BigDecimal dividend, BigDecimal divisor) {
        if (divisor.signum() == 0) throw divisionByZero();
        return dividend.remainder(divisor);
    }

    /** A numeric with no value (an unset field) is zero, as a null field counts as 0 in a sum. */
    public static BigDecimal decimal(Number value) {
        if (value == null) { return BigDecimal.ZERO; }
        if (value instanceof BigDecimal decimal) { return decimal; }
        if (value instanceof BigInteger integer) { return new BigDecimal(integer); }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return BigDecimal.valueOf(value.longValue());
        }
        if (value instanceof Float || value instanceof Double) {
            double floating = value.doubleValue();
            if (!Double.isFinite(floating)) { throw new ArithmeticException("Non-finite physical numeric value"); }
            return value instanceof Float ? new BigDecimal(Float.toString(value.floatValue())) : BigDecimal.valueOf(floating);
        }
        throw new IllegalArgumentException("Unsupported physical numeric value " + value);
    }

    public static double doubleExact(BigDecimal value) {
        double result = value.doubleValue();
        if (!Double.isFinite(result) || BigDecimal.valueOf(result).compareTo(value) != 0) {
            throw new ArithmeticException("Physical double cannot exactly represent " + value);
        }
        return result;
    }

    public static float floatExact(BigDecimal value) {
        float result = value.floatValue();
        if (!Float.isFinite(result) || new BigDecimal(Float.toString(result)).compareTo(value) != 0) {
            throw new ArithmeticException("Physical float cannot exactly represent " + value);
        }
        return result;
    }
}
