package spp.perf;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/**
 * Isolated single-thread floor bench of a price-time book, matcher alone, no framework. One variant per JVM so each call
 * site is monomorphic. Variants (same workload, same checksum required):
 *   slot    hand-written slot-word layout: per-tick long[] rings of 8-word slots + live bitmap (the hardcoded design)
 *   record  library-style: generic long-key ladder of generic fixed-width long-record FIFOs, through small interfaces
 *   object  library-style: generic long-key ladder of generic FIFO rings of plain element objects
 *   default plain defaults: sorted ArrayList of levels (linear search) holding ArrayDeque of element objects
 * No domain words in the generic classes. Usage: BookFloorBench variant [ops] [warmupOps]
 */
public final class BookFloorBench {
    static final int TICKS = 4096, LEVELS = 256, W = 8;

    /** The book contract the workload drives. Keys are tick indexes; quantities are scaled longs. */
    interface Book {
        void add(int tick, long qty, long acceptNo);
        /** Fill up to qty from the lowest levels with tick <= limit; returns the checksum of fills (price*qty) and the unfilled via filled[0]. */
        long match(int limitTick, long qty, long[] filled);
        int best();
    }

    // ---------------------------------------------------------------- slot: the hardcoded layout
    static final class SlotBook implements Book {
        final long[][] rings = new long[TICKS][];
        final int[] head = new int[TICKS], tail = new int[TICKS];
        final long[] live = new long[TICKS / 64];
        @Override public void add(int tick, long qty, long acceptNo) {
            long[] ring = rings[tick];
            if (ring == null) ring = rings[tick] = new long[64 * W];
            int count = tail[tick] - head[tick];
            if (count == ring.length / W) {
                int cap = ring.length / W * 2;
                long[] bigger = new long[cap * W];
                for (int i = 0; i < count; i++) System.arraycopy(ring, ((head[tick] + i) & (ring.length / W - 1)) * W, bigger, i * W, W);
                rings[tick] = ring = bigger;
                head[tick] = 0;
                tail[tick] = count;
            }
            int base = (tail[tick]++ & (ring.length / W - 1)) * W;
            ring[base] = qty;
            ring[base + 1] = acceptNo;
            live[tick >> 6] |= 1L << tick;
        }
        @Override public int best() {
            for (int w = 0; w < live.length; w++) if (live[w] != 0) return (w << 6) + Long.numberOfTrailingZeros(live[w]);
            return -1;
        }
        @Override public long match(int limit, long qty, long[] filled) {
            long sum = 0, left = qty;
            for (int t = best(); t >= 0 && t <= limit && left > 0; ) {
                long[] ring = rings[t];
                int mask = ring.length / W - 1;
                int h = head[t], n = tail[t];
                while (h < n && left > 0) {
                    int base = (h & mask) * W;
                    long take = Math.min(left, ring[base]);
                    ring[base] -= take;
                    left -= take;
                    sum += take * (t + 1) + ring[base + 1];
                    if (ring[base] == 0) h++;
                }
                head[t] = h;
                if (h == n) live[t >> 6] &= ~(1L << t);
                if (left == 0) break;
                int next = -1;
                for (int w = (t + 1) >> 6; w < live.length; w++) {
                    long bits = live[w] & (w == ((t + 1) >> 6) ? -1L << (t + 1) : -1L);
                    if (bits != 0) { next = (w << 6) + Long.numberOfTrailingZeros(bits); break; }
                }
                t = next;
            }
            filled[0] = qty - left;
            return sum;
        }
    }

    // ---------------------------------------------------------------- generic library-style classes
    /** Ordered map from a long key to an element, direct addressing over [low, low + slots), bitmap for order. */
    static final class LongLadder<E> {
        final Object[] direct;
        final long[] live;
        LongLadder(int slots) { direct = new Object[slots]; live = new long[(slots + 63) / 64]; }
        @SuppressWarnings("unchecked") E get(int key) { return (E) direct[key]; }
        void put(int key, E e) { direct[key] = e; live[key >> 6] |= 1L << key; }
        void mark(int key) { live[key >> 6] |= 1L << key; }
        void unmark(int key) { live[key >> 6] &= ~(1L << key); }
        int first() {
            for (int w = 0; w < live.length; w++) if (live[w] != 0) return (w << 6) + Long.numberOfTrailingZeros(live[w]);
            return -1;
        }
        int next(int key) {
            int from = key + 1;
            for (int w = from >> 6; w < live.length; w++) {
                long bits = live[w] & (w == (from >> 6) ? -1L << from : -1L);
                if (bits != 0) return (w << 6) + Long.numberOfTrailingZeros(bits);
            }
            return -1;
        }
    }

    /** FIFO ring of fixed-width long records addressed by slot number. */
    static final class RecordFifo {
        long[] words;
        final int width;
        int head, tail;
        RecordFifo(int width, int capacity) { this.width = width; words = new long[width * capacity]; }
        int size() { return tail - head; }
        int append() {
            int cap = words.length / width;
            if (tail - head == cap) {
                long[] bigger = new long[words.length * 2];
                for (int i = 0; i < cap; i++) System.arraycopy(words, ((head + i) & (cap - 1)) * width, bigger, i * width, width);
                words = bigger;
                tail = cap;
                head = 0;
            }
            return (tail++ & (words.length / width - 1)) * width;
        }
    }

    static final class RecordBook implements Book {
        final LongLadder<RecordFifo> ladder = new LongLadder<>(TICKS);
        @Override public void add(int tick, long qty, long acceptNo) {
            RecordFifo level = ladder.get(tick);
            if (level == null) { level = new RecordFifo(W, 64); ladder.put(tick, level); } else ladder.mark(tick);
            int base = level.append();
            level.words[base] = qty;
            level.words[base + 1] = acceptNo;
        }
        @Override public int best() { return ladder.first(); }
        @Override public long match(int limit, long qty, long[] filled) {
            long sum = 0, left = qty;
            for (int t = ladder.first(); t >= 0 && t <= limit && left > 0; ) {
                RecordFifo level = ladder.get(t);
                long[] words = level.words;
                int mask = words.length / level.width - 1;
                int h = level.head, n = level.tail;
                while (h < n && left > 0) {
                    int base = (h & mask) * level.width;
                    long take = Math.min(left, words[base]);
                    words[base] -= take;
                    left -= take;
                    sum += take * (t + 1) + words[base + 1];
                    if (words[base] == 0) h++;
                }
                level.head = h;
                if (h == n) ladder.unmark(t);
                if (left == 0) break;
                t = ladder.next(t);
            }
            filled[0] = qty - left;
            return sum;
        }
    }

    /** Plain element object: what a generated participant class holds. */
    static final class Element {
        long qty, acceptNo, a2, a3, a4, a5, a6, a7;
    }

    /** FIFO ring of element objects, retire from the head. */
    static final class ObjectFifo {
        Element[] slots = new Element[64];
        int head, tail;
        void append(Element e) {
            if (tail - head == slots.length) {
                int cap = slots.length;
                Element[] bigger = new Element[cap * 2];
                for (int i = 0; i < cap; i++) bigger[i] = slots[(head + i) & (cap - 1)];
                slots = bigger;
                head = 0;
                tail = cap;
            }
            slots[tail++ & (slots.length - 1)] = e;
        }
    }

    static final class ObjectBook implements Book {
        final LongLadder<ObjectFifo> ladder = new LongLadder<>(TICKS);
        @Override public void add(int tick, long qty, long acceptNo) {
            ObjectFifo level = ladder.get(tick);
            if (level == null) { level = new ObjectFifo(); ladder.put(tick, level); } else ladder.mark(tick);
            var e = new Element();
            e.qty = qty;
            e.acceptNo = acceptNo;
            level.append(e);
        }
        @Override public int best() { return ladder.first(); }
        @Override public long match(int limit, long qty, long[] filled) {
            long sum = 0, left = qty;
            for (int t = ladder.first(); t >= 0 && t <= limit && left > 0; ) {
                ObjectFifo level = ladder.get(t);
                int mask = level.slots.length - 1;
                int h = level.head, n = level.tail;
                while (h < n && left > 0) {
                    Element e = level.slots[h & mask];
                    long take = Math.min(left, e.qty);
                    e.qty -= take;
                    left -= take;
                    sum += take * (t + 1) + e.acceptNo;
                    if (e.qty == 0) { level.slots[h & mask] = null; h++; }
                }
                level.head = h;
                if (h == n) ladder.unmark(t);
                if (left == 0) break;
                t = ladder.next(t);
            }
            filled[0] = qty - left;
            return sum;
        }
    }

    static final class DefaultBook implements Book {
        static final class Level { final int tick; final ArrayDeque<Element> items = new ArrayDeque<>(); Level(int tick) { this.tick = tick; } }
        final List<Level> levels = new ArrayList<>();
        @Override public void add(int tick, long qty, long acceptNo) {
            int index = 0;
            while (index < levels.size() && levels.get(index).tick < tick) index++;
            Level level;
            if (index < levels.size() && levels.get(index).tick == tick) level = levels.get(index);
            else levels.add(index, level = new Level(tick));
            var e = new Element();
            e.qty = qty;
            e.acceptNo = acceptNo;
            level.items.addLast(e);
        }
        @Override public int best() { return levels.isEmpty() ? -1 : levels.get(0).tick; }
        @Override public long match(int limit, long qty, long[] filled) {
            long sum = 0, left = qty;
            while (!levels.isEmpty() && left > 0 && levels.get(0).tick <= limit) {
                Level level = levels.get(0);
                while (!level.items.isEmpty() && left > 0) {
                    Element e = level.items.peekFirst();
                    long take = Math.min(left, e.qty);
                    e.qty -= take;
                    left -= take;
                    sum += take * (level.tick + 1) + e.acceptNo;
                    if (e.qty == 0) level.items.pollFirst();
                }
                if (level.items.isEmpty()) levels.remove(0);
            }
            filled[0] = qty - left;
            return sum;
        }
    }

    /**
     * Generic ordered map from a long key to a FIFO of fixed-width long records. Records are addressed by word index in the
     * key's ring; the primitive accessors let a generated loop keep ring, head and tail in locals. Width is 1 << shift words.
     */
    static final class RecordLadder {
        final long[][] rings;
        final int[] head, tail;
        final long[] live;
        final int shift;
        RecordLadder(int slots, int shift) {
            rings = new long[slots][];
            head = new int[slots];
            tail = new int[slots];
            live = new long[(slots + 63) / 64];
            this.shift = shift;
        }
        /** Reserve a record at the tail of the key's FIFO; returns its first word index in {@link #words}. */
        int append(int key) {
            long[] ring = rings[key];
            if (ring == null) ring = rings[key] = new long[64 << shift];
            int capacity = ring.length >> shift;
            int count = tail[key] - head[key];
            if (count == capacity) {
                long[] bigger = new long[ring.length * 2];
                for (int i = 0; i < count; i++) System.arraycopy(ring, ((head[key] + i) & (capacity - 1)) << shift, bigger, i << shift, 1 << shift);
                rings[key] = ring = bigger;
                head[key] = 0;
                tail[key] = count;
                capacity *= 2;
            }
            live[key >> 6] |= 1L << key;
            return (tail[key]++ & (capacity - 1)) << shift;
        }
        long[] words(int key) { return rings[key]; }
        int head(int key) { return head[key]; }
        int tail(int key) { return tail[key]; }
        /** Store the new head; an empty FIFO leaves the ordered key set. */
        void head(int key, int h) {
            head[key] = h;
            if (h == tail[key]) live[key >> 6] &= ~(1L << key);
        }
        int first() {
            for (int w = 0; w < live.length; w++) if (live[w] != 0) return (w << 6) + Long.numberOfTrailingZeros(live[w]);
            return -1;
        }
        int next(int key) {
            int from = key + 1;
            for (int w = from >> 6; w < live.length; w++) {
                long bits = live[w] & (w == (from >> 6) ? -1L << from : -1L);
                if (bits != 0) return (w << 6) + Long.numberOfTrailingZeros(bits);
            }
            return -1;
        }
    }

    static final class RecordBook2 implements Book {
        final RecordLadder ladder = new RecordLadder(TICKS, 3);
        @Override public void add(int tick, long qty, long acceptNo) {
            int base = ladder.append(tick);
            long[] ring = ladder.words(tick);
            ring[base] = qty;
            ring[base + 1] = acceptNo;
        }
        @Override public int best() { return ladder.first(); }
        @Override public long match(int limit, long qty, long[] filled) {
            long sum = 0, left = qty;
            RecordLadder ladder = this.ladder;
            int shift = ladder.shift;
            for (int t = ladder.first(); t >= 0 && t <= limit && left > 0; ) {
                long[] ring = ladder.words(t);
                int mask = (ring.length >> shift) - 1;
                int h = ladder.head(t), n = ladder.tail(t);
                while (h < n && left > 0) {
                    int base = (h & mask) << shift;
                    long take = Math.min(left, ring[base]);
                    ring[base] -= take;
                    left -= take;
                    sum += take * (t + 1) + ring[base + 1];
                    if (ring[base] == 0) h++;
                }
                ladder.head(t, h);
                if (left == 0) break;
                t = ladder.next(t);
            }
            filled[0] = qty - left;
            return sum;
        }
    }

    /** Width-specialised RecordLadder: records are 8 words (SHIFT = 3), a compile-time constant. Arrays are exposed for the loops. */
    static final class RecordLadder8 {
        static final int SHIFT = 3;
        final long[][] rings;
        final int[] head, tail;
        final long[] live;
        RecordLadder8(int slots) {
            rings = new long[slots][];
            head = new int[slots];
            tail = new int[slots];
            live = new long[(slots + 63) / 64];
        }
        int append(int key) {
            long[] ring = rings[key];
            if (ring == null) ring = rings[key] = new long[64 << SHIFT];
            int capacity = ring.length >> SHIFT;
            int count = tail[key] - head[key];
            if (count == capacity) {
                long[] bigger = new long[ring.length * 2];
                for (int i = 0; i < count; i++) System.arraycopy(ring, ((head[key] + i) & (capacity - 1)) << SHIFT, bigger, i << SHIFT, 1 << SHIFT);
                rings[key] = ring = bigger;
                head[key] = 0;
                tail[key] = count;
                capacity *= 2;
            }
            live[key >> 6] |= 1L << key;
            return (tail[key]++ & (capacity - 1)) << SHIFT;
        }
        int first() {
            for (int w = 0; w < live.length; w++) if (live[w] != 0) return (w << 6) + Long.numberOfTrailingZeros(live[w]);
            return -1;
        }
    }

    static final class RecordBook3 implements Book {
        final RecordLadder8 ladder = new RecordLadder8(TICKS);
        @Override public void add(int tick, long qty, long acceptNo) {
            int base = ladder.append(tick);
            long[] ring = ladder.rings[tick];
            ring[base] = qty;
            ring[base + 1] = acceptNo;
        }
        @Override public int best() { return ladder.first(); }
        @Override public long match(int limit, long qty, long[] filled) {
            long sum = 0, left = qty;
            final long[][] rings = ladder.rings;
            final int[] heads = ladder.head, tails = ladder.tail;
            final long[] live = ladder.live;
            final int shift = RecordLadder8.SHIFT;
            for (int t = ladder.first(); t >= 0 && t <= limit && left > 0; ) {
                long[] ring = rings[t];
                int mask = (ring.length >> shift) - 1;
                int h = heads[t], n = tails[t];
                while (h < n && left > 0) {
                    int base = (h & mask) << shift;
                    long take = Math.min(left, ring[base]);
                    ring[base] -= take;
                    left -= take;
                    sum += take * (t + 1) + ring[base + 1];
                    if (ring[base] == 0) h++;
                }
                heads[t] = h;
                if (h == n) live[t >> 6] &= ~(1L << t);
                if (left == 0) break;
                int next = -1;
                for (int w = (t + 1) >> 6; w < live.length; w++) {
                    long bits = live[w] & (w == ((t + 1) >> 6) ? -1L << (t + 1) : -1L);
                    if (bits != 0) { next = (w << 6) + Long.numberOfTrailingZeros(bits); break; }
                }
                t = next;
            }
            filled[0] = qty - left;
            return sum;
        }
    }

    static Book create(String variant) {
        return switch (variant) {
            case "slot" -> new SlotBook();
            case "record" -> new RecordBook();
            case "record2" -> new RecordBook2();
            case "record3" -> new RecordBook3();
            case "object" -> new ObjectBook();
            case "default" -> new DefaultBook();
            default -> throw new IllegalArgumentException(variant);
        };
    }

    /** One op: two resting adds, one crossing incoming order. Deterministic xorshift. */
    static long run(Book book, long ops, long[] state) {
        long x = state[0], seq = state[1], sum = 0, resting = state[2];
        long[] filled = new long[1];
        for (long i = 0; i < ops; i++) {
            for (int k = 0; k < 2; k++) {
                x ^= x << 13; x ^= x >>> 7; x ^= x << 17;
                long qty = 1 + (x >>> 40) % 10;
                book.add((int) ((x >>> 8) % LEVELS), qty, seq++);
                resting += qty;
            }
            x ^= x << 13; x ^= x >>> 7; x ^= x << 17;
            int best = book.best();
            if (best < 0) continue;
            // keep the resting depth near 20000 units so the book is stationary: when deep, sweep all levels
            boolean deep = resting > 20000;
            long want = deep ? 1 + (x >>> 40) % 60 : 1 + (x >>> 40) % 12;
            int limit = deep ? LEVELS - 1 : best + (int) ((x >>> 8) % 4);
            sum += book.match(limit, want, filled) + filled[0];
            resting -= filled[0];
        }
        state[0] = x;
        state[1] = seq;
        state[2] = resting;
        return sum;
    }

    public static void main(String[] args) {
        String variant = args[0];
        long ops = args.length > 1 ? Long.parseLong(args[1]) : 20_000_000L;
        long warm = args.length > 2 ? Long.parseLong(args[2]) : 20_000_000L;
        Book book = create(variant);
        long[] state = {88172645463325252L, 0, 0};
        long checksum = run(book, warm, state);
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long allocBefore = threads.getCurrentThreadAllocatedBytes();
        long start = System.nanoTime();
        checksum += run(book, ops, state);
        long nanos = System.nanoTime() - start;
        long alloc = threads.getCurrentThreadAllocatedBytes() - allocBefore;
        System.out.printf("%s ns/op=%.2f ops/s=%.0f alloc/op=%.1fB checksum=%d%n", variant, nanos / (double) ops, ops * 1e9 / nanos, alloc / (double) ops, checksum);
    }
}
