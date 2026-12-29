import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;

import static java.math.BigDecimal.ONE;
import static java.math.BigDecimal.TWO;
import static java.math.BigDecimal.ZERO;

public final class SppMath {
    private static final MathContext WORK = new MathContext(64, RoundingMode.HALF_EVEN);
    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final BigDecimal LN_TWO = logSeries(TWO);
    private static final BigDecimal LN_TEN = logSeries(new BigDecimal("1.25"))
            .add(LN_TWO.multiply(BigDecimal.valueOf(3), WORK), WORK);

    private SppMath() { }

    /**
     * A business value outside an operator's domain (a zero divisor, a nonpositive logarithm, lo above hi) is the
     * caller's rejection QUANTUM_AMOUNT_ARITHMETIC, as on native and TypeScript, in every service that evaluates it.
     * Other ArithmeticExceptions here (representation, missing generated arguments) stay internal failures.
     */
    static BusinessException arithmetic(String detail) {
        var rejection = new BusinessException("QUANTUM_AMOUNT_ARITHMETIC");
        rejection.initCause(new ArithmeticException(detail));
        return rejection;
    }

    public static BigDecimal clamp(BigDecimal value, BigDecimal low, BigDecimal high) {
        if (low.compareTo(high) > 0) throw arithmetic(".clamp requires lo <= hi.");
        return value.max(low).min(high);
    }

    public static BigDecimal capacity(BigDecimal value, int precision) {
        // A result beyond its declared precision is the caller's amount rejection, as on native and TypeScript.
        if (value.precision() > precision) throw arithmetic("precision " + precision + " exceeded");
        return value;
    }

    public static short shortExact(BigDecimal value) {
        try {
            return value.shortValueExact();
        } catch (ArithmeticException outOfRange) {
            throw arithmetic("short range exceeded");
        }
    }

    public static int intExact(BigDecimal value) {
        try {
            return value.intValueExact();
        } catch (ArithmeticException outOfRange) {
            throw arithmetic("int range exceeded");
        }
    }

    public static long longExact(BigDecimal value) {
        try {
            return value.longValueExact();
        } catch (ArithmeticException outOfRange) {
            throw arithmetic("long range exceeded");
        }
    }

    public static BigDecimal specification(BigDecimal value, int precision, int scale) {
        return specification(value, precision, scale, RoundingMode.UNNECESSARY);
    }

    public static BigDecimal specification(BigDecimal value, int precision, int scale, RoundingMode mode) {
        if (value == null) return null;
        try {
            return capacity(value.setScale(scale, mode), precision);
        } catch (ArithmeticException fractionalExcess) {
            // Fractional digits beyond the scale are the caller's amount rejection too, as on native and TypeScript.
            throw arithmetic("scale " + scale + " exceeded");
        }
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

    public static BigDecimal prefabArgument(BigDecimal value) {
        if (value == null) throw new ArithmeticException("Missing prefab argument");
        return value;
    }

    public static BigDecimal prefabIntermediate(BigDecimal value) {
        if (value.precision() > 100 || Math.abs((long) value.scale()) > 100)
            throw arithmetic("Prefab intermediate exceeds 100 digits");
        return value;
    }

    public static int prefabPlaces(BigDecimal value) {
        if (value.signum() < 0 || value.compareTo(BigDecimal.valueOf(100)) > 0 || value.stripTrailingZeros().scale() > 0)
            throw arithmetic("Prefab rounding places must be an integer in 0..100");
        return value.intValueExact();
    }

    public static BigDecimal divide(BigDecimal dividend, BigDecimal divisor) {
        if (divisor.signum() == 0) throw arithmetic("division by zero");
        try {
            return dividend.divide(divisor);
        } catch (ArithmeticException nonTerminating) {
            int integerDigits = Math.max(1, (dividend.precision() - dividend.scale()) - (divisor.precision() - divisor.scale()) + 1);
            return dividend.divide(divisor, new MathContext(Math.max(34, integerDigits + 19), RoundingMode.HALF_EVEN));
        }
    }

    public static BigDecimal divideRounded(BigDecimal dividend, BigDecimal divisor, int places, RoundingMode mode) {
        if (divisor.signum() == 0) throw arithmetic("division by zero");
        return dividend.divide(divisor, places, mode);
    }

    public static BigDecimal remainder(BigDecimal dividend, BigDecimal divisor) {
        if (divisor.signum() == 0) throw arithmetic("division by zero");
        return dividend.remainder(divisor);
    }

    public static BigDecimal power(BigDecimal base, BigDecimal exponent) {
        if (base.signum() == 0 && exponent.signum() < 0) throw arithmetic("zero cannot be raised to a negative power");
        try {
            int n = exponent.intValueExact();
            if (n == 0) return ONE;
            if (base.signum() == 0) return ZERO;
            BigDecimal normalized = base.stripTrailingZeros();
            if (n > 0) return normalized.pow(n);
            return ONE.divide(normalized.pow(Math.negateExact(n)), MathContext.DECIMAL128);
        } catch (ArithmeticException outOfRange) {
            // An exponent beyond int or a power beyond the decimal range: the operands are outside the domain.
            throw arithmetic(outOfRange.getMessage());
        }
    }

    public static BigDecimal log(BigDecimal value) {
        if (value.signum() <= 0) throw arithmetic("A logarithm requires a positive value");
        return logarithm(value).round(MathContext.DECIMAL128);
    }

    // Argument reduction and series from the S++ DecimalMath implementation.
    private static BigDecimal logarithm(BigDecimal x) {
        if (x.compareTo(ONE) == 0) return ZERO;
        // Keep x close to one on either side, so subtraction preserves small logarithms.
        if (x.compareTo(HALF) >= 0 && x.compareTo(TWO) <= 0) return logSeries(x);
        long shift = (long) x.precision() - x.scale() - 1;
        BigDecimal mantissa = new BigDecimal(x.unscaledValue(), x.precision() - 1).round(WORK);
        int twos = 0;
        while (mantissa.compareTo(TWO) > 0) {
            mantissa = mantissa.divide(TWO, WORK);
            twos++;
        }
        return logSeries(mantissa).add(LN_TWO.multiply(BigDecimal.valueOf(twos), WORK), WORK)
                .add(LN_TEN.multiply(BigDecimal.valueOf(shift), WORK), WORK);
    }

    // ln(x) = 2(z + z^3/3 + z^5/5 + ...), z = (x-1)/(x+1).
    private static BigDecimal logSeries(BigDecimal x) {
        BigDecimal z = x.subtract(ONE).divide(x.add(ONE, WORK), WORK);
        BigDecimal square = z.multiply(z, WORK);
        BigDecimal sum = z;
        BigDecimal term = z;
        for (int k = 3; ; k += 2) {
            term = term.multiply(square, WORK);
            BigDecimal next = sum.add(term.divide(BigDecimal.valueOf(k), WORK), WORK);
            if (next.compareTo(sum) == 0) return next.multiply(TWO, WORK);
            sum = next;
        }
    }

}
