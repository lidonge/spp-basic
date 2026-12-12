import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

/**
 * Standalone single-thread floor for the string-key ring and result log.
 * The hosted modes use the same keys and batch size as the hosted runtime benchmark.
 */
public final class IdemClaimFloor {
    private static final int WORDS = 8, RING_SLOTS = 32768, SEGMENT = 4096, BATCH = 64;
    private static final long GOLDEN = 0x9E3779B97F4A7C15L, MIX = 0xC2B2AE3D27D4EB4FL;
    private static final long FNV = 0x100000001B3L, U32 = 0xFFFFFFFFL;
    private static final long STATE = 0x3F, CLAIMING = 10, PENDING = 7, DONE = 9, LOGGED = 0x40;
    private static final long HANDLE_MASK = (1L << 44) - 1;
    private static final int ASK_LOG = -1, HIT = -2;
    private static final String NAMESPACE = "\u0000push:OPEX";
    private static final String HOSTED_NAMESPACE = "\u0000push:opexv11";
    private static final VarHandle LONGS = MethodHandles.arrayElementVarHandle(long[].class);
    private static final VarHandle COUNT;
    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static volatile long sink;

    static {
        try {
            COUNT = MethodHandles.lookup().findVarHandle(Segment.class, "count", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final class Fingerprint {
        private long nsA = 0xCBF29CE484222325L, nsB = 0x2545F4914F6CDD1DL;
        long a, b;

        Fingerprint(String namespace) {
            for (int i = 0; i < namespace.length(); i++) {
                nsA = (nsA ^ namespace.charAt(i)) * FNV;
                nsB = (nsB + namespace.charAt(i)) * GOLDEN;
                nsB ^= nsB >>> 29;
            }
        }

        void compute(String key) {
            long ha = nsA, hb = nsB;
            int i = 0;
            for (; i + 3 < key.length(); i += 4) {
                long word = key.charAt(i) | (long) key.charAt(i + 1) << 16
                        | (long) key.charAt(i + 2) << 32 | (long) key.charAt(i + 3) << 48;
                ha = (ha ^ word) * FNV;
                hb = (hb + word) * GOLDEN;
                hb ^= hb >>> 29;
            }
            long tail = key.length();
            for (; i < key.length(); i++) {
                tail = (tail << 16) | key.charAt(i);
            }
            ha = (ha ^ tail) * FNV;
            hb = (hb + tail) * MIX;
            a = ha ^ (ha >>> 32);
            b = hb ^ (hb >>> 31);
        }
    }

    private record Anchor(long micros, long nanos) { }

    private static volatile Anchor anchor;

    private static Anchor newAnchor() {
        var wall = java.time.Instant.now();
        return new Anchor(wall.getEpochSecond() * 1_000_000L + wall.getNano() / 1000, System.nanoTime());
    }

    private static long nowMicros() {
        Anchor start = anchor;
        long elapsed = System.nanoTime() - start.nanos();
        if (elapsed >= 1_000_000_000L || elapsed < 0) {
            anchor = start = newAnchor();
            elapsed = 0;
        }
        return start.micros() + elapsed / 1000;
    }

    /** One generation, with no waiters, side entries, retained logs, or competing writers. */
    private static final class Ring {
        final long[] words = new long[RING_SLOTS * WORDS];
        final Object[] attachments = new Object[RING_SLOTS];
        long checkedEviction;

        int home(long a) {
            return ((int) ((a * GOLDEN) >>> 38) & (RING_SLOTS - 1)) * WORDS;
        }

        boolean needsDrain(long a) {
            long state = (long) LONGS.getAcquire(words, home(a) + 2);
            return state != 0 && (state & LOGGED) == 0;
        }

        int claim(long a, long b, long time, boolean checked) {
            int slot = home(a);
            long old = (long) LONGS.getAcquire(words, slot + 2);
            long bk = b & ~0xFFL;
            if ((old & STATE) != 0 && (old & ~0xFFL) == bk && words[slot + 1] == a) {
                return HIT;
            }
            long prior = words[slot];
            long evicted = prior & U32;
            if ((time == 0 || (evicted != 0 && (int) (time - evicted) <= 0))
                    && (!checked || checkedEviction != evicted)) {
                checkedEviction = evicted;
                return ASK_LOG;
            }
            require(old == 0 || (old & LOGGED) != 0, "overwriting an unlogged claim");
            require(LONGS.compareAndSet(words, slot + 2, old, bk | CLAIMING), "single-thread CAS");
            if (old != 0) {
                long occupant = prior >>> 32;
                evicted = evicted == 0 || (int) (occupant - evicted) > 0 ? occupant : (evicted + 1) & U32;
            }
            words[slot + 1] = a;
            words[slot] = ((time == 0 ? (nowMicros() & U32) | 1 : time) << 32) | evicted;
            if (attachments[slot / WORDS] != null) {
                attachments[slot / WORDS] = null;
            }
            LONGS.setRelease(words, slot + 2, bk | PENDING);
            return slot;
        }

        void markLogged(int slot, long b) {
            LONGS.setRelease(words, slot + 2, (b & ~0xFFL) | DONE | LOGGED);
        }
    }

    private static final class Segment {
        final long[] words = new long[SEGMENT * WORDS];
        Object[] results;
        int count;
        long millis;
    }

    private static final class Log {
        final ArrayList<Segment> segments = new ArrayList<>();
        final long[] index;
        Segment tail;
        int count, indexed;

        Log(int history) {
            index = new long[history * 4];
        }

        Log(Log history) {
            segments.addAll(history.segments);
            index = history.index.clone();
            indexed = history.indexed;
        }

        private synchronized void rotate() {
            long now = System.currentTimeMillis();
            if (tail != null) {
                tail.millis = now;
            }
            tail = new Segment();
            tail.millis = now;
            segments.add(tail);
            count = 0;
        }

        void appendInline(long[] rows, int source) {
            if (tail == null || count == SEGMENT) {
                rotate();
            }
            long[] w = tail.words;
            int at = count * WORDS;
            w[at + 1] = rows[source + 1];
            w[at + 2] = rows[source + 2];
            w[at + 3] = rows[source + 3];
            w[at + 4] = rows[source + 4];
            w[at + 5] = rows[source + 5];
            w[at + 6] = rows[source + 6];
            w[at + 7] = rows[source + 7];
            COUNT.setRelease(tail, ++count);
        }

        synchronized void appendPush(long[] rows, Object[] results, int start, long millis) {
            // Aligned batches of 64 always fit in a 4096-record segment.
            if (tail == null || count == SEGMENT) {
                rotate();
                tail.results = new Object[SEGMENT];
            }
            System.arraycopy(rows, start * WORDS, tail.words, count * WORDS, BATCH * WORDS);
            for (int i = 0; i < BATCH; i++) {
                Object result = results[start + i];
                if (result != null) {
                    tail.results[count + i] = result;
                }
            }
            count += BATCH;
            tail.count = count;
            tail.millis = millis;
        }

        synchronized void appendPush(long[] rows, Object[] results, int start, int length, long millis) {
            int copied = 0;
            while (copied < length) {
                if (tail == null || count == SEGMENT) {
                    rotate();
                    tail.results = new Object[SEGMENT];
                }
                int amount = Math.min(length - copied, SEGMENT - count);
                System.arraycopy(rows, (start + copied) * WORDS, tail.words, count * WORDS, amount * WORDS);
                System.arraycopy(results, start + copied, tail.results, count, amount);
                count += amount;
                copied += amount;
                tail.count = count;
                tail.millis = millis;
            }
        }

        synchronized long lookup(long a, long b) {
            extend();
            long bk = b >>> 8, hash = hash(a, bk), tag = hash >>> 44;
            int mask = index.length - 1;
            long best = -1;
            long receipt = -1;
            for (int p = (int) hash & mask; index[p] != 0; p = (p + 1) & mask) {
                long entry = index[p];
                if (entry >>> 44 != tag) {
                    continue;
                }
                long handle = (entry & HANDLE_MASK) - 1;
                if (handle > best) {
                    long[] w = segments.get((int) (handle >>> 12) - 1).words;
                    int at = ((int) handle & (SEGMENT - 1)) * WORDS;
                    if (w[at + 1] == a && w[at + 2] >>> 8 == bk) {
                        best = handle;
                        receipt = w[at + 3];
                    }
                }
            }
            return receipt;
        }

        private void extend() {
            int mask = index.length - 1;
            for (int s = indexed / SEGMENT; s < segments.size(); s++) {
                Segment seg = segments.get(s);
                int limit = (int) COUNT.getAcquire(seg);
                int base = s * SEGMENT;
                for (int r = indexed - base; r < limit; r++) {
                    int at = r * WORDS;
                    long hash = hash(seg.words[at + 1], seg.words[at + 2] >>> 8);
                    long handle = ((long) (s + 1) << 12) | r;
                    int p = (int) hash & mask;
                    while (index[p] != 0) {
                        p = (p + 1) & mask;
                    }
                    index[p] = (hash & ~HANDLE_MASK) | (handle + 1);
                    indexed++;
                }
            }
        }

        private static long hash(long a, long bk) {
            long h = (a ^ (bk * MIX)) * GOLDEN;
            return h ^ (h >>> 32);
        }

        void verifyTail(int expected, long[] rows) {
            require((int) COUNT.getAcquire(tail) == SEGMENT, "last segment publication");
            int end = rows.length;
            for (int j = 1; j < WORDS; j++) {
                require(tail.words[tail.words.length - WORDS + j] == rows[end - WORDS + j], "last record");
            }
            require(segments.size() == expected, "segment count");
        }
    }

    private enum Mode {
        HASH, CLOCK, RING_DATED, PROBE, CLAIM_UNDATED, APPEND_INLINE, APPEND_PUSH,
        CLAIM_APPEND_READY, CLAIM_APPEND_CATCH_UP, HOSTED_UNDATED, HOSTED_DATED
    }

    private static void require(boolean condition, String reason) {
        if (!condition) {
            throw new AssertionError(reason);
        }
    }

    private static void fill(Fingerprint fp, String key, long[] rows, int i, long receipt) {
        fp.compute(key);
        int at = i * WORDS;
        rows[at + 1] = fp.a;
        rows[at + 2] = (fp.b & ~0xFFL) | DONE;
        rows[at + 3] = receipt;
        rows[at + 4] = fp.a ^ receipt;
        rows[at + 5] = 3 * receipt;
        rows[at + 6] = -2 * receipt;
        rows[at + 7] = receipt >>> 1;
    }

    private record Timing(long wall, long cpu) { }

    private static Timing run(Mode mode, String[] keys, long[] rows, Object[] results, Log history, boolean measured) {
        boolean catchUp = mode == Mode.CLAIM_APPEND_CATCH_UP;
        boolean hosted = mode == Mode.HOSTED_UNDATED || mode == Mode.HOSTED_DATED;
        Fingerprint fp = new Fingerprint(hosted ? HOSTED_NAMESPACE : NAMESPACE);
        boolean appendDuringClaim = hosted || catchUp || mode == Mode.CLAIM_APPEND_READY;
        boolean claims = appendDuringClaim || mode == Mode.RING_DATED || mode == Mode.CLAIM_UNDATED;
        boolean append = appendDuringClaim || mode == Mode.APPEND_INLINE || mode == Mode.APPEND_PUSH;
        Ring ring = claims ? new Ring() : null;
        Log log = appendDuringClaim ? new Log(history) : append ? new Log(1) : null;
        int[] slots = hosted ? new int[BATCH] : null;
        long sum = 0;
        PerfWindow.toggle(measured, true);
        long cpuStart = THREADS.getCurrentThreadCpuTime();
        long start = System.nanoTime();
        switch (mode) {
            case HASH -> {
                for (String key : keys) {
                    fp.compute(key);
                    sum += fp.a ^ fp.b;
                }
            }
            case CLOCK -> {
                for (int i = 0; i < keys.length; i++) {
                    sum += nowMicros();
                }
            }
            case RING_DATED -> {
                for (int i = 0; i < keys.length; i++) {
                    int at = i * WORDS;
                    long b = rows[at + 2];
                    int slot = ring.claim(rows[at + 1], b, i + 1L, false);
                    ring.markLogged(slot, b);
                    sum += slot;
                }
            }
            case PROBE -> {
                for (int at = 0; at < rows.length; at += WORDS) {
                    sum += history.lookup(rows[at + 1], rows[at + 2]);
                }
            }
            case CLAIM_UNDATED, CLAIM_APPEND_READY, CLAIM_APPEND_CATCH_UP -> {
                Log lookup = catchUp ? log : history;
                for (int i = 0; i < keys.length; i++) {
                    fp.compute(keys[i]);
                    long a = fp.a, b = fp.b;
                    require(ring.claim(a, b, 0, false) == ASK_LOG, "undated key must ask log");
                    require(lookup.lookup(a, b) == -1, "fresh key found in history");
                    int slot = ring.claim(a, b, 0, true);
                    if (appendDuringClaim) {
                        log.appendInline(rows, i * WORDS);
                    }
                    ring.markLogged(slot, b);
                    sum += slot;
                }
            }
            case HOSTED_UNDATED, HOSTED_DATED ->
                    sum = runHosted(mode == Mode.HOSTED_DATED, keys, rows, results, fp, ring, log, slots);
            case APPEND_INLINE -> {
                for (int at = 0; at < rows.length; at += WORDS) {
                    log.appendInline(rows, at);
                }
            }
            case APPEND_PUSH -> {
                for (int i = 0; i < keys.length; i += BATCH) {
                    log.appendPush(rows, results, i, System.currentTimeMillis());
                }
            }
        }
        long elapsed = System.nanoTime() - start;
        long cpu = THREADS.getCurrentThreadCpuTime() - cpuStart;
        PerfWindow.toggle(measured, false);
        int newSegments = keys.length / SEGMENT;
        if (append) {
            log.verifyTail(newSegments + (appendDuringClaim ? history.segments.size() : 0), rows);
            if (mode == Mode.APPEND_PUSH) {
                require(log.tail.results[SEGMENT - 1] == results[keys.length - 1], "result reference");
            }
        }
        if (mode == Mode.PROBE) {
            require(sum == -keys.length, "all probe keys must miss");
        }
        if (claims) {
            int at = rows.length - WORDS;
            require(ring.claim(rows[at + 1], rows[at + 2], 0, false) == HIT, "last ring key must hit");
            if (catchUp || hosted) {
                require(log.lookup(rows[at + 1], rows[at + 2]) == rows[at + 3], "last log key must hit");
            }
        }
        sink = sum;
        return new Timing(elapsed, cpu);
    }

    private static long runHosted(boolean dated, String[] keys, long[] rows, Object[] results,
                                  Fingerprint fp, Ring ring, Log log, int[] slots) {
        long sum = 0;
        int pending = 0;
        for (int i = 0; i < keys.length; i++) {
            fp.compute(keys[i]);
            long a = fp.a, b = fp.b;
            if (ring.needsDrain(a)) {
                finishBatch(ring, log, slots, rows, results, i - pending, pending);
                pending = 0;
            }
            long stamp = dated ? BenchKeys.stamp(i) : 0;
            int slot = ring.claim(a, b, stamp, false);
            if (slot == ASK_LOG) {
                require(log.lookup(a, b) == -1, "fresh key found in history");
                slot = ring.claim(a, b, stamp, true);
            }
            slots[pending++] = slot;
            sum += slot;
            if (pending == BATCH || i == keys.length - 1) {
                finishBatch(ring, log, slots, rows, results, i + 1 - pending, pending);
                pending = 0;
            }
        }
        return sum;
    }

    private static void finishBatch(Ring ring, Log log, int[] slots, long[] rows, Object[] results,
                                    int start, int length) {
        log.appendPush(rows, results, start, length, System.currentTimeMillis());
        for (int i = 0; i < length; i++) {
            ring.markLogged(slots[i], rows[(start + i) * WORDS + 2]);
        }
    }

    public static void main(String[] args) {
        PerfWindow.initialize();
        int historyCount = args.length > 0 ? Integer.parseInt(args[0]) : 262144;
        int orders = args.length > 1 ? Integer.parseInt(args[1]) : 65536;
        int warmups = args.length > 2 ? Integer.parseInt(args[2]) : 6;
        int passes = args.length > 3 ? Integer.parseInt(args[3]) : 5;
        if (historyCount < SEGMENT || historyCount > (1 << 22) || Integer.bitCount(historyCount) != 1
                || orders <= 0 || orders > historyCount || orders % SEGMENT != 0 || warmups < 0 || passes < 1) {
            throw new IllegalArgumentException("history must be a power of two in [4096, 4194304]; "
                    + "orders must be a positive multiple of 4096 at most history; warmups >= 0; passes >= 1");
        }
        require(THREADS.isCurrentThreadCpuTimeSupported(), "VM lacks current-thread CPU timing");
        if (!THREADS.isThreadCpuTimeEnabled()) {
            THREADS.setThreadCpuTimeEnabled(true);
        }
        Mode selected = args.length > 4 ? Mode.valueOf(args[4]) : null;
        anchor = newAnchor();
        boolean paired = selected == Mode.HOSTED_UNDATED || selected == Mode.HOSTED_DATED;
        var fp = new Fingerprint(paired ? HOSTED_NAMESPACE : NAMESPACE);
        var history = new Log(historyCount);
        var record = new long[WORDS];
        for (int i = 0; i < historyCount; i++) {
            fill(fp, (paired ? "x" : "y") + i, record, 0, i + 1L);
            history.appendInline(record, 0);
        }
        require(history.lookup(fp.a, fp.b) == historyCount, "history hit");
        require(history.lookup(fp.a, fp.b ^ 0x100L) == -1, "both fingerprint words must match");

        var keys = new String[orders];
        var rows = new long[orders * WORDS];
        var results = new Object[orders];
        for (int i = 0; i < orders; i++) {
            keys[i] = paired ? BenchKeys.key(i) : "y" + (historyCount + i);
            fill(fp, keys[i], rows, i, historyCount + i + 1L);
            results[i] = new Object();
        }
        System.out.printf("history=%d orders=%d indexSlots=%d warmups=%d passes=%d%n",
                historyCount, orders, history.index.length, warmups, passes);
        Mode[] modes = selected == null
                ? Arrays.copyOf(Mode.values(), Mode.HOSTED_UNDATED.ordinal()) : new Mode[]{selected};
        double[][] wall = new double[modes.length][passes];
        double[][] cpu = new double[modes.length][passes];
        // Rotate order so a single noisy interval cannot bias every sample of one mode.
        for (int pass = 0; pass < warmups + passes; pass++) {
            for (int i = 0; i < modes.length; i++) {
                int m = (i + pass) % modes.length;
                int sample = pass - warmups;
                Timing t = run(modes[m], keys, rows, results, history, sample >= 0);
                if (sample < 0) {
                    continue;
                }
                wall[m][sample] = t.wall() / (double) orders;
                cpu[m][sample] = t.cpu() / (double) orders;
                if (sample == 0) {
                    System.out.printf(Locale.ROOT, "%s first wall=%.1f cpu=%.1f ns/order%n",
                            modes[m], wall[m][0], cpu[m][0]);
                }
            }
        }
        for (int m = 0; m < modes.length; m++) {
            double[] w = wall[m], c = cpu[m];
            Arrays.sort(w);
            Arrays.sort(c);
            System.out.printf(Locale.ROOT,
                    "%s wall=%.1f (%.1f..%.1f) cpu=%.1f (%.1f..%.1f) ns/order%n",
                    modes[m], w[passes / 2], w[0], w[passes - 1], c[passes / 2], c[0], c[passes - 1]);
        }
    }

    static final class BenchKeys {
        private static final long START_MILLIS = Long.parseLong(System.getenv()
                .getOrDefault("IDEM_EPOCH_MILLIS", Long.toString(System.currentTimeMillis() - 100_000)));

        static String key(int index) {
            return new UUID(((START_MILLIS + index) << 16) | 0x7000, Long.MIN_VALUE | index).toString();
        }

        static long stamp(int index) {
            return ((START_MILLIS + index) * 1000 & 0xFFFFFFFFL) | 1;
        }
    }

    /** Measures only the Java benchmark thread between these markers. */
    static final class PerfWindow {
        private static final PerfWindow WINDOW = open();
        private final OutputStream control;
        private final BufferedReader ack;

        private PerfWindow(Path dir) throws IOException {
            String tid = Files.readSymbolicLink(Path.of("/proc/thread-self")).getFileName().toString();
            Files.writeString(dir.resolve("tid"), tid);
            control = Files.newOutputStream(dir.resolve("control"), java.nio.file.StandardOpenOption.WRITE);
            ack = Files.newBufferedReader(dir.resolve("ack"));
        }

        private static PerfWindow open() {
            String dir = System.getenv("IDEM_PERF_DIR");
            try {
                return dir == null ? null : new PerfWindow(Path.of(dir));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        static void initialize() { }

        static void toggle(boolean enabled, boolean start) {
            if (WINDOW == null || !enabled) return;
            try {
                WINDOW.control.write((start ? "enable\n" : "disable\n").getBytes(StandardCharsets.US_ASCII));
                WINDOW.control.flush();
                String reply = WINDOW.ack.readLine();
                if (reply == null || !"ack".equals(reply.replace("\0", ""))) {
                    throw new IOException("invalid perf acknowledgement: " + reply);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
