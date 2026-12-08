package com.servpp.amount;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;

import static java.math.BigDecimal.ONE;
import static java.math.BigDecimal.TEN;
import static java.math.BigDecimal.TWO;
import static java.math.BigDecimal.ZERO;

/** Decimal math shared by generated Java, checked calculations and transfer amounts. */
public final class DecimalMath {
    private static final MathContext RESULT = MathContext.DECIMAL128;
    // Guard digits cover argument reduction (including the scale of a BigDecimal) and the series and Newton steps.
    private static final MathContext WORK = new MathContext(64, RoundingMode.HALF_EVEN);
    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final BigDecimal LN_TWO = logSeries(TWO);
    private static final BigDecimal LN_TEN = logSeries(new BigDecimal("1.25")).add(LN_TWO.multiply(BigDecimal.valueOf(3), WORK), WORK);
    public static final BigDecimal E = exp(ONE).round(RESULT);

    private DecimalMath() { }

    /** Internal operation names used by the compiler and the portable calculate representation. */
    public static int arity(String name) {
        return switch (name) {
            case ".e" -> 0;
            case ".abs", ".sign", ".ln" -> 1;
            case ".root", ".round" -> 2;
            case ".clamp" -> 3;
            default -> -1;
        };
    }

    public static BigDecimal apply(int limit, String name, BigDecimal... args) {
        return switch (name) {
            case ".e" -> E;
            case ".abs" -> args[0].abs();
            case ".sign" -> sign(args[0]);
            case ".ln" -> ln(args[0]);
            case ".root" -> root(args[0], args[1]);
            case ".round" -> round(args[0], args[1], limit);
            case ".clamp" -> clamp(args[0], args[1], args[2]);
            default -> throw new IllegalArgumentException("Unknown decimal operation " + name);
        };
    }

    private static BigDecimal round(BigDecimal value, BigDecimal scale, int limit) {
        int places;
        try {
            places = scale.intValueExact();
        } catch (ArithmeticException invalid) {
            throw domain(".round scale must be an integer in the decimal scale range.");
        }
        if (limit > 0 && Math.abs((long) places) > limit)
            throw new AmountException(AmountException.ARITHMETIC, "rounding scale exceeds the numeric budget", true);
        return value.setScale(places, RoundingMode.HALF_EVEN);
    }

    public static BigDecimal pow(BigDecimal base, BigDecimal exponent) {
        return pow(base, exponent, 0);
    }

    /** A positive limit enables the digit/scale budget of the amount and checked evaluators. */
    public static BigDecimal pow(BigDecimal base, BigDecimal exponent, int limit) {
        BigDecimal normalized = exponent.stripTrailingZeros();
        if (normalized.signum() == 0) return ONE;
        if (base.signum() == 0) {
            if (exponent.signum() < 0) throw domain("Zero cannot be raised to a negative power.");
            return ZERO;
        }
        if (normalized.scale() <= 0) {
            if (base.abs().compareTo(ONE) == 0)
                return base.signum() < 0 && normalized.scale() == 0 && normalized.unscaledValue().testBit(0)
                        ? ONE.negate() : ONE;
            BigInteger integer = normalized.toBigIntegerExact();
            BigDecimal exactBase = base.stripTrailingZeros();
            if (integer.signum() < 0) return reciprocalPower(exactBase, integer.negate());
            return integerPower(exactBase, integer, MathContext.UNLIMITED, limit);
        }
        positiveBase(base);
        if (exponent.compareTo(HALF) == 0) return root(base, TWO);
        BigDecimal estimate = exp(log(base).multiply(exponent, WORK));
        BigDecimal midpoint = nearbyMidpoint(estimate);
        if (midpoint != null && normalized.scale() < 10) {
            BigInteger numerator = normalized.unscaledValue();
            BigInteger denominator = BigInteger.TEN.pow(normalized.scale());
            BigInteger divisor = numerator.gcd(denominator);
            numerator = numerator.divide(divisor);
            denominator = denominator.divide(divisor);
            if (numerator.abs().bitLength() <= 10 && denominator.bitLength() <= 10)
                return roundAtMidpoint(base, estimate, midpoint, numerator, denominator);
        }
        return estimate.round(RESULT);
    }

    public static BigDecimal root(BigDecimal base, BigDecimal degree) {
        BigInteger n = degree.toBigIntegerExact();
        if (n.signum() <= 0) throw domain("A root degree must be positive.");
        if (n.equals(BigInteger.ONE)) return base;
        if (base.signum() == 0) return ZERO;
        if (base.compareTo(ONE) == 0) return ONE;
        positiveBase(base);
        BigDecimal guess = exp(log(base).divide(degree, WORK));
        // For larger degrees the series seed is already accurate, and x^(n-1) amplifies its working error.
        if (n.bitLength() <= 60) {
            BigInteger prior = n.subtract(BigInteger.ONE);
            BigDecimal factor = new BigDecimal(prior);
            BigDecimal quotient = base.divide(integerPower(guess, prior, WORK, 0), WORK);
            guess = guess.multiply(factor, WORK).add(quotient, WORK).divide(degree, WORK);
        }
        BigDecimal midpoint = nearbyMidpoint(guess);
        if (midpoint != null && n.bitLength() <= 10)
            return roundAtMidpoint(base, guess, midpoint, BigInteger.ONE, n);
        return guess.round(RESULT).stripTrailingZeros();
    }

    private static BigDecimal nearbyMidpoint(BigDecimal estimate) {
        BigDecimal lower = estimate.round(new MathContext(RESULT.getPrecision(), RoundingMode.DOWN));
        BigDecimal midpoint = lower.add(lower.ulp().multiply(HALF));
        return estimate.subtract(midpoint).abs().compareTo(lower.ulp().scaleByPowerOfTen(-17)) <= 0 ? midpoint : null;
    }

    private static BigDecimal roundAtMidpoint(BigDecimal base, BigDecimal estimate, BigDecimal midpoint,
                                              BigInteger numerator, BigInteger denominator) {
        // A finite decimal power is rational in the exponent. Compare powers exactly near a halfway point.
        BigDecimal basePower = integerPower(base, numerator.abs(), MathContext.UNLIMITED, 0);
        BigDecimal midpointPower = integerPower(midpoint, denominator, MathContext.UNLIMITED, 0);
        int side = numerator.signum() > 0 ? basePower.compareTo(midpointPower)
                : ONE.compareTo(basePower.multiply(midpointPower));
        if (side == 0) return midpoint.round(RESULT);
        BigDecimal lower = estimate.round(new MathContext(RESULT.getPrecision(), RoundingMode.DOWN));
        return side < 0 ? lower : lower.add(lower.ulp()).round(RESULT);
    }

    public static BigDecimal ln(BigDecimal value) {
        if (value.signum() <= 0) throw domain(".ln requires a positive number.");
        return log(value).round(RESULT);
    }

    public static BigDecimal sign(BigDecimal value) {
        return BigDecimal.valueOf(value.signum());
    }

    public static BigDecimal clamp(BigDecimal value, BigDecimal lo, BigDecimal hi) {
        if (lo.compareTo(hi) > 0) throw domain(".clamp requires lo <= hi.");
        return value.max(lo).min(hi);
    }

    private static BigDecimal reciprocalPower(BigDecimal base, BigInteger exponent) {
        BigDecimal magnitude = base.abs();
        BigDecimal rounded;
        if (exponent.multiply(BigInteger.valueOf(magnitude.precision())).compareTo(BigInteger.valueOf(2048)) <= 0) {
            rounded = ONE.divide(integerPower(magnitude, exponent, MathContext.UNLIMITED, 0), RESULT);
        } else {
            // Bound the positive denominator from each side and round the reciprocal only after the bounds agree.
            for (int digits = WORK.getPrecision(); ; digits = Math.multiplyExact(digits, 2)) {
                MathContext down = new MathContext(digits, RoundingMode.DOWN);
                MathContext up = new MathContext(digits, RoundingMode.UP);
                BigDecimal lower = ONE.divide(integerPower(magnitude, exponent, up, 0), RESULT);
                BigDecimal upper = ONE.divide(integerPower(magnitude, exponent, down, 0), RESULT);
                if (lower.compareTo(upper) == 0) {
                    rounded = lower;
                    break;
                }
            }
        }
        return base.signum() < 0 && exponent.testBit(0) ? rounded.negate() : rounded;
    }

    private static BigDecimal integerPower(BigDecimal base, BigInteger exponent, MathContext context, int limit) {
        BigDecimal result = ONE;
        while (exponent.signum() != 0) {
            if (exponent.testBit(0)) result = multiply(result, base, context, limit);
            exponent = exponent.shiftRight(1);
            if (exponent.signum() != 0) base = multiply(base, base, context, limit);
        }
        return result;
    }

    private static BigDecimal multiply(BigDecimal a, BigDecimal b, MathContext context, int limit) {
        BigDecimal value = a.multiply(b, context);
        if (limit > 0 && (value.precision() > limit || Math.abs((long) value.scale()) > limit))
            throw new AmountException(AmountException.ARITHMETIC, "power exceeds the numeric budget", true);
        return value;
    }

    private static BigDecimal log(BigDecimal x) {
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

    private static BigDecimal exp(BigDecimal x) {
        // exp(x) = 10^shift * exp(remainder), with |remainder| <= ln(10)/2.
        BigDecimal shift = x.divide(LN_TEN, 0, RoundingMode.HALF_EVEN);
        int scale;
        try {
            scale = shift.intValueExact();
        } catch (ArithmeticException overflow) {
            throw domain("Power is outside the decimal scale range.");
        }
        BigDecimal remainder = x.subtract(LN_TEN.multiply(shift, WORK), WORK);
        BigDecimal sum = ONE;
        BigDecimal term = ONE;
        for (int k = 1; ; k++) {
            term = term.multiply(remainder, WORK).divide(BigDecimal.valueOf(k), WORK);
            BigDecimal next = sum.add(term, WORK);
            if (next.compareTo(sum) == 0) return next.scaleByPowerOfTen(scale);
            sum = next;
        }
    }

    private static void positiveBase(BigDecimal base) {
        if (base.signum() < 0) throw domain("A non-integer exponent requires a non-negative base.");
    }

    private static AmountException domain(String message) {
        return new AmountException(AmountException.ARITHMETIC, message);
    }
}
