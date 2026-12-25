public final class NumberService {
    private NumberService() { }

    private static final Uuid7 ISSUER = new Uuid7(System::currentTimeMillis, new java.security.SecureRandom()::nextLong);

    // uuid7:begin (the same text in every target; Uuid7IssuersTest pins it)
    /** RFC 9562 UUIDv7 text: 48-bit milliseconds, version 7, a 12-bit counter, variant 10, 62 random bits. */
    static final class Uuid7 {
        private final java.util.concurrent.atomic.AtomicLong last = new java.util.concurrent.atomic.AtomicLong();
        private final java.util.function.LongSupplier clock;
        private final java.util.function.LongSupplier random;

        Uuid7(java.util.function.LongSupplier clock, java.util.function.LongSupplier random) {
            this.clock = clock;
            this.random = random;
        }

        /** Strictly increasing inside this process: a burst past 4096 in a millisecond carries into the time, a clock that steps back keeps counting. */
        String next() {
            long now = clock.getAsLong() << 12;
            long stamp = last.updateAndGet(previous -> Math.max(now, previous + 1));
            return format(stamp, random.getAsLong());
        }

        static String format(long stamp, long random) {
            long high = ((stamp >>> 12) << 16) | 0x7000L | (stamp & 0xFFFL);
            long low = (random & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
            return new java.util.UUID(high, low).toString();
        }
    }
    // uuid7:end

    public static String assign(String current, String prefix) {
        if (current != null && !current.isBlank()) return current;
        return prefix + "-" + ISSUER.next();
    }
}
