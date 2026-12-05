package com.servpp.calc;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** Exact decimal operations and storage checks for a checked pushdown invocation. */
public final class CalcNumbers {
    public static final int LIMIT = 100;
    public static final String OVERFLOW = "OVERFLOW";
    public static final String AMOUNT_SCALE = "QUANTUM_AMOUNT_SCALE";

    private static final long[] COMPACT_LIMITS = {
            1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L, 10_000_000L,
            100_000_000L, 1_000_000_000L, 10_000_000_000L, 100_000_000_000L,
            1_000_000_000_000L, 10_000_000_000_000L, 100_000_000_000_000L,
            1_000_000_000_000_000L, 10_000_000_000_000_000L, 100_000_000_000_000_000L,
            1_000_000_000_000_000_000L
    };

    private CalcNumbers() { }

    /** Returns scaled units if the value fits the declared precision, or the compact sentinel. */
    private static long compactUnits(BigDecimal value, int precision) {
        var unscaled = value.unscaledValue();
        if (unscaled.bitLength() > 60 || precision < 1) return Long.MIN_VALUE;
        long units = unscaled.longValue();
        long limit = COMPACT_LIMITS[precision];
        return units > -limit && units < limit ? units : Long.MIN_VALUE;
    }

    public static BigDecimal bounded(BigDecimal value) {
        if (value != null && (value.precision() > LIMIT || Math.abs((long) value.scale()) > LIMIT))
            throw new ArithmeticException(OVERFLOW);
        return value;
    }

    public static BigDecimal literal(String text) {
        BigDecimal value = new BigDecimal(text);
        if (Math.abs((long) value.scale()) > LIMIT || value.precision() > LIMIT * 2)
            throw new ArithmeticException(OVERFLOW);
        return bounded(value.stripTrailingZeros());
    }

    public static long longExact(BigDecimal value) {
        try {
            return bounded(value).longValueExact();
        } catch (ArithmeticException inexact) {
            throw new ArithmeticException(OVERFLOW);
        }
    }

    public static BigDecimal binary(String operator, BigDecimal left, BigDecimal right) {
        bounded(left);
        bounded(right);
        return bounded(switch (operator) {
            case "+" -> left.add(right);
            case "-" -> left.subtract(right);
            case "*" -> left.multiply(right);
            case "/" -> divide(left, right);
            case "%" -> left.remainder(right);
            default -> throw new IllegalArgumentException("Unknown decimal operator " + operator);
        });
    }

    private static BigDecimal divide(BigDecimal left, BigDecimal right) {
        try {
            return left.divide(right);
        } catch (ArithmeticException inexact) {
            return left.divide(right, MathContext.DECIMAL128);
        }
    }

    public static BigDecimal round(BigDecimal value, BigDecimal places, RoundingMode mode) {
        return bounded(bounded(value).setScale(places(places), mode));
    }

    public static BigDecimal divideRounded(BigDecimal left, BigDecimal right, BigDecimal places, RoundingMode mode) {
        return bounded(bounded(left).divide(bounded(right), places(places), mode));
    }

    private static int places(BigDecimal value) {
        long places = longExact(value);
        if (places < 0 || places > LIMIT) throw new ArithmeticException(OVERFLOW);
        return Math.toIntExact(places);
    }

    public static BigDecimal storage(BigDecimal value, int precision, int scale, boolean amount) {
        if (value == null) return null;
        if (scale == value.scale()) {
            boolean fits = precision <= 18 ? compactUnits(value, precision) != Long.MIN_VALUE
                    : value.precision() <= Math.min(precision, LIMIT);
            if (!fits || Math.abs((long) scale) > LIMIT) throw new ArithmeticException(OVERFLOW);
            return value;
        }
        bounded(value);
        BigDecimal stored;
        try {
            stored = value.setScale(scale, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException inexact) {
            throw new ArithmeticException(amount ? AMOUNT_SCALE : OVERFLOW);
        }
        if (precision <= 18) {
            if (compactUnits(stored, precision) == Long.MIN_VALUE || Math.abs((long) scale) > LIMIT)
                throw new ArithmeticException(OVERFLOW);
            return stored;
        }
        if (stored.precision() > precision) throw new ArithmeticException(OVERFLOW);
        return bounded(stored);
    }

    public static RoundingMode rounding(String name) {
        return switch (name) {
            case "roundDown" -> RoundingMode.DOWN;
            case "roundUp" -> RoundingMode.UP;
            case "roundHalfUp" -> RoundingMode.HALF_UP;
            case "roundHalfEven" -> RoundingMode.HALF_EVEN;
            case "floor" -> RoundingMode.FLOOR;
            case "ceil" -> RoundingMode.CEILING;
            default -> throw new IllegalArgumentException("Unknown rounding function " + name);
        };
    }
}
