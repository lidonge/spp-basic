package spp.lib;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * An ordered directory of levels on a grid: level {@code i} holds the key {@code low + i * tick}, so a key's level is
 * found without a search (the quotient is the high word of {@code offset * ceil(2^64 / tick)}, no division on a
 * key that lies on the grid). Each level has an owner object and a {@link RecordRing} of records, both created by the
 * host; a level whose ring has no live record is skipped by every scan (a bitmap of live levels makes the best-key and
 * next-level scans word operations; the bounds of the live levels are tracked so a scan starts at the book, not at the
 * band edge). A key off the band grows the band (a key is never refused for being outside it); a key off the grid is
 * an error ({@link #offTick}). The ladder is storage: it knows nothing about what the records mean.
 *
 * @param <L> the level owner type
 * @param <R> the ring type of the levels
 */
public class RecordLadder<L, R extends RecordRing<?>> implements RecordRing.Level {
    private long low;
    private final long tick;
    /** ceil(2^64 / tick) (0: tick 1). */
    private final long tickMagic;
    private Object[] levels;
    private Object[] rings;
    private long[] liveBits;
    private int liveLevels;
    private int minLive = Integer.MAX_VALUE, maxLive = -1;

    public RecordLadder(long low, long tick, int count) {
        if (tick < 1 || count < 1) throw new IllegalArgumentException("tick and count must be positive");
        this.low = low;
        this.tick = tick;
        this.tickMagic = tick > 1 ? Long.divideUnsigned(-1L, tick) + 1 : 0;
        levels = new Object[count];
        rings = new Object[count];
        liveBits = new long[(count + 63) >>> 6];
    }

    /** The failure for a key that is not on the grid. */
    protected RuntimeException offTick(long key) { return new IllegalArgumentException("LADDER_OFF_TICK"); }

    public final long low() { return low; }

    public final long tick() { return tick; }

    /** Number of level slots (live or not). */
    public final int count() { return levels.length; }

    /** The level index of a key on the grid and inside the band, else -1. */
    public final int indexOf(long key) {
        long offset = key - low;
        if (offset < 0) return -1;
        if (tickMagic != 0) {
            // an exact multiple of the tick has this quotient (a 64-bit division costs about 25 ns); any other
            // offset falls through to the exact division below
            long q = Math.unsignedMultiplyHigh(offset, tickMagic);
            if (q * tick == offset) return q < levels.length ? (int) q : -1;
        }
        if (offset % tick != 0 || offset / tick >= levels.length) return -1;
        return (int) (offset / tick);
    }

    /** The level index of a key, growing the band when it lies outside it. */
    public final int indexFor(long key) {
        int at = indexOf(key);
        if (at >= 0) return at;
        if (Math.floorMod(key - low, tick) != 0) throw offTick(key);
        long newLow = Math.min(low, key);
        long high = Math.max(low + (long) levels.length * tick, key + tick);
        int count = Math.toIntExact(Math.max((high - newLow) / tick, 2L * levels.length));
        int shift = (int) ((low - newLow) / tick);
        var grownLevels = new Object[count];
        var grownRings = new Object[count];
        System.arraycopy(levels, 0, grownLevels, shift, levels.length);
        System.arraycopy(rings, 0, grownRings, shift, rings.length);
        for (int i = 0; i < count; i++) if (grownRings[i] != null) ((RecordRing<?>) grownRings[i]).index = i;
        levels = grownLevels;
        rings = grownRings;
        low = newLow;
        liveBits = new long[(count + 63) >>> 6];
        minLive = Integer.MAX_VALUE;
        maxLive = -1;
        for (int i = 0; i < count; i++) if (rings[i] != null && ((RecordRing<?>) rings[i]).live() > 0) {
            liveBits[i >>> 6] |= 1L << i;
            if (i < minLive) minLive = i;
            maxLive = i;
        }
        return indexOf(key);
    }

    @SuppressWarnings("unchecked")
    public final L level(int at) { return (L) levels[at]; }

    @SuppressWarnings("unchecked")
    public final R ring(int at) { return (R) rings[at]; }

    public final void setLevel(int at, L level) { levels[at] = level; }

    public final void setRing(int at, R ring) { rings[at] = ring; }

    @Override public final void liveChanged(int at, boolean live) {
        if (live) {
            liveBits[at >>> 6] |= 1L << at;
            liveLevels++;
            if (at < minLive) minLive = at;
            if (at > maxLive) maxLive = at;
        }
        else { liveBits[at >>> 6] &= ~(1L << at); liveLevels--; }
    }

    /** The number of levels with a live record. */
    public final int liveLevels() { return liveLevels; }

    public final boolean isEmpty() { return liveLevels == 0; }

    /** The lowest live level at or above {@code from}, or -1. */
    public final int nextLive(int from) {
        if (from > maxLive || maxLive < 0) return -1;
        boolean below = from <= minLive;
        if (below) from = minLive;
        int word = from >>> 6;
        long bits = liveBits[word] & (-1L << from);
        while (true) {
            if (bits != 0) {
                int at = (word << 6) + Long.numberOfTrailingZeros(bits);
                if (below) minLive = at;
                return at;
            }
            if (++word == liveBits.length) {
                if (below) { minLive = Integer.MAX_VALUE; maxLive = -1; }
                return -1;
            }
            bits = liveBits[word];
        }
    }

    /** The highest live level at or below {@code from}, or -1. */
    public final int previousLive(int from) {
        if (from < minLive) return -1;
        boolean above = from >= maxLive;
        if (above) from = maxLive;
        int word = from >>> 6;
        long bits = liveBits[word] & (-1L >>> (63 - (from & 63)));
        while (true) {
            if (bits != 0) {
                int at = (word << 6) + 63 - Long.numberOfLeadingZeros(bits);
                if (above) maxLive = at;
                return at;
            }
            if (--word < 0) {
                if (above) { minLive = Integer.MAX_VALUE; maxLive = -1; }
                return -1;
            }
            bits = liveBits[word];
        }
    }

    /** Returned by {@link #bounds} for a comparison with no index form. */
    public static final long NO_BOUNDS = Long.MIN_VALUE;

    /** The low bound of a packed {@link #bounds} result. */
    public static int boundLow(long bounds) { return (int) (bounds >> 32); }

    /** The high bound of a packed {@link #bounds} result. */
    public static int boundHigh(long bounds) { return (int) bounds; }

    /**
     * The level index bounds of the keys satisfying {@code comparison} ({@code >=, >, <=, <}) against {@code key} (a key
     * off the grid rounds inward), packed as {@code low << 32 | high} (read with {@link #boundLow}/{@link #boundHigh});
     * {@link #NO_BOUNDS} for any other comparison. Nothing is allocated.
     */
    public final long bounds(String comparison, long key) {
        long offset = key - low;
        int lowAt = 0, highAt = levels.length - 1;
        switch (comparison) {
            case ">=" -> lowAt = (int) Math.max(0, Math.min(levels.length, Math.ceilDiv(offset, tick)));
            case ">" -> lowAt = (int) Math.max(0, Math.min(levels.length, Math.floorDiv(offset, tick) + 1));
            case "<=" -> highAt = (int) Math.min(levels.length - 1, Math.max(-1, Math.floorDiv(offset, tick)));
            case "<" -> highAt = (int) Math.min(levels.length - 1, Math.max(-1, Math.ceilDiv(offset, tick) - 1));
            default -> { return NO_BOUNDS; }
        }
        return (long) lowAt << 32 | highAt & 0xffffffffL;
    }

    /** Live levels from {@code start} towards {@code end} (descending when {@code reverse}), inclusive. */
    public final Iterator<L> walk(int start, int end, boolean reverse) { return new Walk(start, end, reverse); }

    private final class Walk implements Iterator<L> {
        private int next;
        private final int end;
        private final boolean reverse;

        Walk(int start, int end, boolean reverse) {
            this.end = end;
            this.reverse = reverse;
            next = reverse ? previousLive(start) : nextLive(start);
            if (next >= 0 && (reverse ? next < end : next > end)) next = -1;
        }

        @Override public boolean hasNext() { return next >= 0; }

        @Override public L next() {
            if (next < 0) throw new NoSuchElementException();
            var level = level(next);
            int following = reverse ? previousLive(next - 1) : nextLive(next + 1);
            next = following >= 0 && (reverse ? following >= end : following <= end) ? following : -1;
            return level;
        }
    }

    /** The live levels in ascending key order. */
    public final List<L> liveList() {
        return new AbstractList<>() {
            @Override public L get(int index) {
                int at = nextLive(0);
                for (int i = 0; i < index; i++) at = nextLive(at + 1);
                if (at < 0) throw new IndexOutOfBoundsException();
                return level(at);
            }

            @Override public int size() { return liveLevels; }

            @Override public Iterator<L> iterator() { return walk(0, levels.length - 1, false); }

            @Override public List<L> reversed() {
                var all = new ArrayList<L>(liveLevels);
                walk(levels.length - 1, 0, true).forEachRemaining(all::add);
                return all;
            }
        };
    }

    /** Totals for diagnostics: levels, rings, live rings, records, bitmap bits, live levels. */
    public final String debug() {
        int levelCount = 0, ringCount = 0, liveRings = 0, records = 0, bits = 0;
        for (var ring : rings) if (ring != null) {
            ringCount++;
            int live = ((RecordRing<?>) ring).live();
            if (live > 0) liveRings++;
            records += live;
        }
        for (long b : liveBits) bits += Long.bitCount(b);
        for (var level : levels) if (level != null) levelCount++;
        return "levels rows=" + levelCount + " rings=" + ringCount + " liveRings=" + liveRings + " items=" + records
                + " bits=" + bits + " liveLevels=" + liveLevels;
    }
}
