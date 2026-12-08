package com.servpp.calc;

import com.servpp.amount.AmountException;
import com.servpp.amount.DecimalMath;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** Exact decimal operations and storage checks for a checked pushdown invocation. */
public final class CalcNumbers {
    public static final int LIMIT = 100;
    public static final String OVERFLOW = "OVERFLOW";
    public static final String AMOUNT_SCALE = "QUANTUM_AMOUNT_SCALE";

    private CalcNumbers() { }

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
            case "^" -> mathematical(() -> DecimalMath.pow(left, right, LIMIT));
            default -> throw new IllegalArgumentException("Unknown decimal operator " + operator);
        });
    }

    public static BigDecimal math(String name, BigDecimal... args) {
        for (BigDecimal arg : args) bounded(arg);
        return mathematical(() -> DecimalMath.apply(LIMIT, name, args));
    }

    private static BigDecimal mathematical(java.util.function.Supplier<BigDecimal> action) {
        try {
            return bounded(action.get());
        } catch (AmountException failure) {
            if (failure.numericBudget()) throw new ArithmeticException(OVERFLOW);
            throw new CalcRejection(failure.code());
        }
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

    /** Checks a declared field without padding the operand used in subsequent arithmetic. */
    public static BigDecimal checkedStorage(BigDecimal value, int precision, int scale) {
        scaledStorage(value, precision, scale, false);
        return value;
    }

    public static BigDecimal storage(BigDecimal value, int precision, int scale, boolean amount) {
        return bounded(scaledStorage(value, precision, scale, amount));
    }

    private static BigDecimal scaledStorage(BigDecimal value, int precision, int scale, boolean amount) {
        if (value == null) return null;
        bounded(value);
        BigDecimal stored;
        try {
            stored = value.setScale(scale, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException inexact) {
            throw new ArithmeticException(amount ? AMOUNT_SCALE : OVERFLOW);
        }
        if (stored.precision() > precision) throw new ArithmeticException(OVERFLOW);
        return stored;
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
