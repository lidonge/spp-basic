package spp.lib;

/**
 * An ordered map from a non-negative int key (a tick index) to a FIFO of fixed-width long records, 8 words per record
 * (the width is the constant {@link #SHIFT}, so loops specialise on it). A record is addressed by the word index
 * {@link #append} returns inside {@link #words}. The accessors expose the ring arrays, head and tail so a generated
 * loop keeps them in locals; {@link #head(int, int)} stores a new head and leaves the ordered key set when the FIFO is
 * empty. Keys are optionally grid positions of a decimal key: {@code key = (value - low) / step}.
 */
public final class RecordLadder8 {
    public static final int SHIFT = 3, WIDTH = 1 << SHIFT;
    public final long[][] rings;
    public final int[] head, tail;
    public final long[] live;

    public RecordLadder8(int slots) {
        if (slots < 1) throw new IllegalArgumentException("slots must be positive");
        rings = new long[slots][];
        head = new int[slots];
        tail = new int[slots];
        live = new long[(slots + 63) / 64];
    }

    /** Reserve a record at the tail of the key's FIFO; returns its first word index in {@code words(key)}. */
    public int append(int key) {
        long[] ring = rings[key];
        if (ring == null) ring = rings[key] = new long[64 << SHIFT];
        int capacity = ring.length >> SHIFT;
        int count = tail[key] - head[key];
        if (count == capacity) {
            long[] bigger = new long[ring.length * 2];
            for (int i = 0; i < count; i++)
                System.arraycopy(ring, ((head[key] + i) & (capacity - 1)) << SHIFT, bigger, i << SHIFT, WIDTH);
            rings[key] = ring = bigger;
            head[key] = 0;
            tail[key] = count;
            capacity *= 2;
        }
        live[key >> 6] |= 1L << key;
        return (tail[key]++ & (capacity - 1)) << SHIFT;
    }

    public long[] words(int key) { return rings[key]; }

    public int head(int key) { return head[key]; }

    public int tail(int key) { return tail[key]; }

    /** Store the new head; an empty FIFO leaves the ordered key set. */
    public void head(int key, int h) {
        head[key] = h;
        if (h == tail[key]) live[key >> 6] &= ~(1L << key);
    }

    /** Word index of the record at logical position {@code at} (head-relative index {@code at - head}) of a key's FIFO. */
    public int base(int key, int at) { return (at & ((rings[key].length >> SHIFT) - 1)) << SHIFT; }

    /** Lowest key with records, or -1. */
    public int first() {
        for (int w = 0; w < live.length; w++) if (live[w] != 0) return (w << 6) + Long.numberOfTrailingZeros(live[w]);
        return -1;
    }

    /** Lowest key above {@code key} with records, or -1. */
    public int next(int key) {
        int from = key + 1;
        if (from >= rings.length) return -1;
        for (int w = from >> 6; w < live.length; w++) {
            long bits = live[w] & (w == (from >> 6) ? -1L << from : -1L);
            if (bits != 0) return (w << 6) + Long.numberOfTrailingZeros(bits);
        }
        return -1;
    }

    /** Highest key with records, or -1. */
    public int last() {
        for (int w = live.length - 1; w >= 0; w--) if (live[w] != 0) return (w << 6) + 63 - Long.numberOfLeadingZeros(live[w]);
        return -1;
    }
}
