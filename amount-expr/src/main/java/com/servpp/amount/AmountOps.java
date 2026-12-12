package com.servpp.amount;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * The operations of an amount expression, one method per operator and built-in. The evaluator
 * ({@link AmountExpr#evaluate}) and the Java the compiler generates from an expression
 * ({@link AmountExpr#toJava}) both call these, so a generated prefab function and the evaluated text
 * give the same value, scale and rejection.
 */
public final class AmountOps {
    private AmountOps() { }

    public static BigDecimal add(BigDecimal x, BigDecimal y) { return bounded(x.add(y)); }

    public static BigDecimal subtract(BigDecimal x, BigDecimal y) { return bounded(x.subtract(y)); }

    public static BigDecimal multiply(BigDecimal x, BigDecimal y) { return bounded(x.multiply(y)); }

    public static BigDecimal divide(BigDecimal x, BigDecimal y) { return bounded(quotient(x, y)); }

    public static BigDecimal remainder(BigDecimal x, BigDecimal y) { return bounded(guard(() -> x.remainder(y))); }

    public static BigDecimal power(BigDecimal x, BigDecimal y) {
        return bounded(guard(() -> DecimalMath.pow(x, y, AmountExpr.MAX_PRECISION)));
    }

    /** {@code math_<name>(args)}: the shared decimal math functions. */
    public static BigDecimal math(String name, BigDecimal... args) {
        return bounded(guard(() -> DecimalMath.apply(AmountExpr.MAX_PRECISION, "." + name, args)));
    }

    /** {@code roundX(value, places)}. */
    public static BigDecimal round(String function, BigDecimal value, BigDecimal places) {
        int digits = places(places);
        return bounded(guard(() -> value.setScale(digits, mode(function))));
    }

    /** {@code roundX(a / b, places)}: divided straight to the places, the quotient is never formed. */
    public static BigDecimal roundQuotient(String function, BigDecimal a, BigDecimal b, BigDecimal places) {
        int digits = places(places);
        if (b.signum() == 0) throw new AmountException(AmountException.ARITHMETIC, "division by zero");
        return bounded(guard(() -> a.divide(b, digits, mode(function))));
    }

    public static BigDecimal abs(BigDecimal x) { return x.abs(); }

    public static BigDecimal min(BigDecimal x, BigDecimal y) { return x.min(y); }

    public static BigDecimal max(BigDecimal x, BigDecimal y) { return x.max(y); }

    public static BigDecimal floor(BigDecimal x) { return x.setScale(0, RoundingMode.FLOOR); }

    public static BigDecimal ceil(BigDecimal x) { return x.setScale(0, RoundingMode.CEILING); }

    /** A {@code @name} decimal: rejected when the caller supplied none. */
    public static BigDecimal param(BigDecimal value, String name) {
        if (value == null) throw new AmountException(AmountException.OPERAND_MISSING, "@" + name);
        return value;
    }

    /** A {@code $name} balance outside a store evaluation: there is none. */
    public static BigDecimal missingOperand(String name) {
        throw new AmountException(AmountException.OPERAND_MISSING, "$" + name);
    }

    /** A {@code name#hash(...)} call no registry can resolve. */
    public static BigDecimal unknownFunction(String reference) {
        throw new AmountException(AmountException.FUNCTION_UNKNOWN, reference);
    }

    /** The value a prefab call hands back to its caller. */
    public static BigDecimal result(BigDecimal value) { return bounded(value); }

    /** Terminating quotients stay exact; a repeating one is taken at decimal128 precision. */
    static BigDecimal quotient(BigDecimal x, BigDecimal y) {
        if (y.signum() == 0) throw new AmountException(AmountException.ARITHMETIC, "division by zero");
        try {
            return x.divide(y);
        } catch (ArithmeticException nonTerminating) {
            return x.divide(y, MathContext.DECIMAL128);
        }
    }

    static BigDecimal guard(java.util.function.Supplier<BigDecimal> operation) {
        try {
            return operation.get();
        } catch (ArithmeticException failure) {
            throw new AmountException(AmountException.ARITHMETIC, failure.getMessage());
        }
    }

    static BigDecimal bounded(BigDecimal value) {
        if (value.precision() > AmountExpr.MAX_PRECISION || Math.abs((long) value.scale()) > AmountExpr.MAX_PRECISION)
            throw new AmountException(AmountException.ARITHMETIC, "intermediate result exceeds " + AmountExpr.MAX_PRECISION + " digits", true);
        return value;
    }

    static int places(BigDecimal value) {
        try {
            int places = value.intValueExact();
            if (places < 0 || places > AmountExpr.MAX_PRECISION) throw new ArithmeticException("places " + places);
            return places;
        } catch (ArithmeticException bad) {
            throw new AmountException(AmountException.ARITHMETIC, "rounding places must be an integer from 0 to "
                    + AmountExpr.MAX_PRECISION);
        }
    }

    static RoundingMode mode(String name) {
        return switch (name) {
            case "roundHalfUp" -> RoundingMode.HALF_UP;
            case "roundHalfEven" -> RoundingMode.HALF_EVEN;
            case "roundDown" -> RoundingMode.DOWN;
            case "roundUp" -> RoundingMode.UP;
            default -> throw AmountExpr.invalid("unknown function " + name);
        };
    }
}
