package com.servpp.hosted.spi;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.ByteBuffer;

/** Exact storage and wire width of a decimal declared by a pushed service. */
public record PushDecimal(int precision, int scale) {
    public PushDecimal {
        if (precision <= 0 || scale < 0 || scale > precision)
            throw new IllegalArgumentException("Invalid push decimal declaration");
    }

    public int width() {
        if (precision <= 18) return Long.BYTES;
        if (precision <= 38) return 2 * Long.BYTES;
        // 3.322 is a strict upper bound for log2(10). Reserve a sign bit.
        return Math.toIntExact((precision * 3322L / 1000 + 8) / 8);
    }

    public BigDecimal checked(BigDecimal value) {
        // Reject impossible shifts before setScale can allocate a large power of ten.
        if (value.signum() == 0) return BigDecimal.ZERO.setScale(scale);
        if ((long) value.precision() - value.scale() + scale > precision)
            throw overflow(null);
        if ((long) value.scale() - scale >= value.precision())
            throw overflow(null);
        try {
            return value.setScale(scale, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException failure) {
            throw overflow(failure);
        }
    }

    public void write(ByteBuffer out, BigDecimal value) {
        value = checked(value);
        if (precision <= 18) {
            out.putLong(value.unscaledValue().longValueExact());
            return;
        }
        if (precision <= 38) {
            var units = Int128.of(value.unscaledValue());
            out.putLong(units.high()).putLong(units.low());
            return;
        }
        byte[] units = value.unscaledValue().toByteArray();
        int padding = width() - units.length;
        byte sign = value.signum() < 0 ? (byte) -1 : 0;
        for (int i = 0; i < padding; i++) out.put(sign);
        out.put(units);
    }

    /** Writes at an array offset; the common compact case allocates nothing. Same bytes as {@link #write(ByteBuffer, BigDecimal)}. */
    public void write(byte[] out, int offset, BigDecimal value) {
        if (precision <= 38) {
            int valueScale = value.scale();
            if (value.signum() == 0) {
                // checked() yields zero at the declared scale
                if (precision <= 18) LONG.set(out, offset, 0L);
                else { LONG.set(out, offset, 0L); LONG.set(out, offset + Long.BYTES, 0L); }
                return;
            }
            if (valueScale <= scale && valueScale >= 0) {
                if ((long) value.precision() - valueScale + scale > precision) throw overflow(null);
                var unscaled = value.unscaledValue();
                int shift = scale - valueScale;
                if (unscaled.bitLength() < 64 && shift < POW10.length) {
                    long low = unscaled.longValue();
                    long high = Math.multiplyHigh(low, POW10[shift]);
                    long product = low * POW10[shift];
                    if (high == product >> 63) {
                        if (precision <= 18) {
                            LONG.set(out, offset, product);
                        } else {
                            LONG.set(out, offset, product >> 63);
                            LONG.set(out, offset + Long.BYTES, product);
                        }
                        return;
                    }
                }
            }
        }
        write(ByteBuffer.wrap(out, offset, width()), value);
    }

    private static final long[] POW10 = {1L, 10L, 100L, 1000L, 10000L, 100000L, 1000000L, 10000000L, 100000000L,
        1000000000L, 10000000000L, 100000000000L, 1000000000000L, 10000000000000L, 100000000000000L,
        1000000000000000L, 10000000000000000L, 100000000000000000L, 1000000000000000000L};

    public BigDecimal read(ByteBuffer in) {
        if (precision <= 18) return checked(BigDecimal.valueOf(in.getLong(), scale));
        if (precision <= 38) return checked(new BigDecimal(new Int128(in.getLong(), in.getLong()).exact(), scale));
        byte[] units = new byte[width()];
        in.get(units);
        return checked(new BigDecimal(new BigInteger(units), scale));
    }

    /** Reads the fixed-width value at an array offset; avoids a ByteBuffer for the narrow case. */
    public BigDecimal read(byte[] in, int offset) {
        if (precision <= 18) return checked(BigDecimal.valueOf((long) LONG.get(in, offset), scale));
        if (precision <= 38) {
            long high = (long) LONG.get(in, offset);
            long low = (long) LONG.get(in, offset + Long.BYTES);
            // Sign-extended low word: no BigInteger needed.
            if (high == low >> 63) return checked(BigDecimal.valueOf(low, scale));
            return checked(new BigDecimal(new Int128(high, low).exact(), scale));
        }
        return read(ByteBuffer.wrap(in, offset, width()));
    }

    private static final java.lang.invoke.VarHandle LONG =
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class, java.nio.ByteOrder.BIG_ENDIAN);

    /** A signed two's-complement integer, for declarations of 19–38 digits. */
    public record Int128(long high, long low) {
        private static final BigInteger MINIMUM = BigInteger.ONE.shiftLeft(127).negate();
        private static final BigInteger MAXIMUM = MINIMUM.negate().subtract(BigInteger.ONE);

        public static Int128 of(BigInteger value) {
            if (value.compareTo(MINIMUM) < 0 || value.compareTo(MAXIMUM) > 0) throw overflow(null);
            return new Int128(value.shiftRight(Long.SIZE).longValue(), value.longValue());
        }

        public BigInteger exact() {
            if (high == (low >> 63)) return BigInteger.valueOf(low);
            byte[] bytes = ByteBuffer.allocate(2 * Long.BYTES).putLong(high).putLong(low).array();
            return new BigInteger(bytes);
        }

        public Int128 add(Int128 other) {
            long sumLow = low + other.low;
            long carry = Long.compareUnsigned(sumLow, low) < 0 ? 1 : 0;
            long sumHigh = high + other.high + carry;
            if (((high ^ sumHigh) & (other.high ^ sumHigh)) < 0) throw overflow(null);
            return new Int128(sumHigh, sumLow);
        }

        public Int128 subtract(Int128 other) {
            long differenceLow = low - other.low;
            long borrow = Long.compareUnsigned(low, other.low) < 0 ? 1 : 0;
            long differenceHigh = high - other.high - borrow;
            if (((high ^ other.high) & (high ^ differenceHigh)) < 0) throw overflow(null);
            return new Int128(differenceHigh, differenceLow);
        }

        public Int128 multiply(Int128 other) {
            return of(exact().multiply(other.exact()));
        }
    }

    private static ArithmeticException overflow(ArithmeticException cause) {
        var failure = new ArithmeticException("DECIMAL_OVERFLOW");
        if (cause != null) failure.initCause(cause);
        return failure;
    }
}
