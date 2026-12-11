package spp.lib;

/**
 * A FIFO of fixed-width records (8 long words each, constant {@link #SHIFT}) kept in one power-of-two ring of long words, with
 * parallel arrays: one object reference per record, one long of auxiliary columns per record, and optional cold values
 * (a fixed stride of objects per record). Records are ordered by the long word {@code orderWord} of the record: an
 * append goes in front of every record with a greater order key (ties keep arrival order), so for a monotonic key it is a
 * plain append at the tail. A record is retired in place (a tombstone: its reference is null) and the head passes leading
 * tombstones; every change has an inverse ({@link #undoRetireAt}, {@link #removeAt}) and {@link #checkpoint} /
 * {@link #finish} restore head and tail, so a host can roll a transaction back exactly.
 *
 * <p>The ring grows by doubling (one record at a time, or in at most two bulk spans). A reference may be "tracked" by the
 * owner (a host object that remembers where its record sits): {@link #tracked} says which references are, and
 * {@link #replaced} is called whenever a record moves or the arrays are replaced. The ring is generic storage; it knows
 * nothing about what the words mean. A level may listen for the ring becoming live or empty.
 */
public class RecordRing<L extends RecordRing.Level> {
    public static final int SHIFT = 3, WIDTH = 1 << SHIFT;

    /** Told when a ring gains its first live record or loses its last. */
    public interface Level { void liveChanged(int index, boolean live); }

    public long[] words;
    /** Per slot: the record's reference, or null (tombstone / free). */
    public Object[] refs;
    /** Per slot: an auxiliary long (the owner defines it). */
    public long[] cols;
    /** Optional per-slot cold values, {@link #stride} objects per slot; null until the owner sets it up. */
    protected Object[] cold;
    protected int stride;
    public int mask;
    public long head, tail;
    /** The ring's own key (for a ladder level: its price word). */
    public final long levelKey;
    public final L level;
    public int index;
    protected int live;
    /** How many references are {@linkplain #tracked tracked}; while none is, no reference is examined. */
    protected int trackedCount;
    private final boolean bulkGrowth;
    private final int orderWord;
    private long savedHead, savedTail;
    public boolean checkpointed;

    public RecordRing(int capacity, long levelKey, L level, int index, boolean bulkGrowth, int orderWord) {
        this.bulkGrowth = bulkGrowth;
        this.orderWord = orderWord;
        int size = capacity <= 1 ? 1 : Integer.highestOneBit(capacity - 1) << 1;
        words = new long[size << SHIFT];
        refs = new Object[size];
        cols = new long[size];
        java.util.Arrays.fill(cols, -1L);
        mask = size - 1;
        this.levelKey = levelKey;
        this.level = level;
        this.index = index;
    }

    /** Whether a reference is tracked by its owner (default none). */
    protected boolean tracked(Object ref) { return false; }

    /** A tracked reference's record now sits at {@code position} of this ring (after growth or a shift). */
    protected void replaced(Object ref, long position) { }

    public final int live() { return live; }

    public final void checkpoint() {
        checkpointed = true;
        savedHead = head;
        savedTail = tail;
    }

    public final void finish(boolean commit) {
        if (!commit) { head = savedHead; tail = savedTail; }
        checkpointed = false;
    }

    protected final void ensure() {
        long retained = checkpointed ? Math.min(savedHead, head) : head;
        if (tail - retained < refs.length) return;
        int size = refs.length * 2;
        var grownWords = new long[size << SHIFT];
        var grownRefs = new Object[size];
        var grownCols = new long[size];
        var grownCold = cold == null ? null : new Object[size * stride];
        int grownMask = size - 1;
        if (bulkGrowth) {
            int from = (int) retained & mask, to = (int) retained & grownMask;
            int count = (int) (tail - retained), first = Math.min(count, refs.length - from);
            copySpan(from, to, first, grownWords, grownRefs, grownCols, grownCold);
            if (first < count)
                copySpan(0, (to + first) & grownMask, count - first, grownWords, grownRefs, grownCols, grownCold);
        } else {
            for (long p = retained; p < tail; p++) {
                int from = (int) p & mask, to = (int) p & grownMask;
                System.arraycopy(words, from << SHIFT, grownWords, to << SHIFT, WIDTH);
                grownRefs[to] = refs[from];
                grownCols[to] = cols[from];
                if (grownCold != null) System.arraycopy(cold, from * stride, grownCold, to * stride, stride);
            }
        }
        words = grownWords;
        refs = grownRefs;
        cols = grownCols;
        cold = grownCold;
        mask = grownMask;
        if (trackedCount != 0) for (long p = retained; p < tail; p++) {
            Object ref = refs[(int) p & mask];
            if (tracked(ref)) replaced(ref, p);
        }
    }

    private void copySpan(int from, int to, int count, long[] grownWords, Object[] grownRefs,
                          long[] grownCols, Object[] grownCold) {
        System.arraycopy(words, from << SHIFT, grownWords, to << SHIFT, count << SHIFT);
        System.arraycopy(refs, from, grownRefs, to, count);
        System.arraycopy(cols, from, grownCols, to, count);
        if (grownCold != null) System.arraycopy(cold, from * stride, grownCold, to * stride, count * stride);
    }

    /** Sets up the cold values: {@code stride} objects per slot. */
    protected final void coldStride(int stride) {
        this.stride = stride;
        if (cold == null) cold = new Object[refs.length * stride];
    }

    /**
     * Makes room for a record of order key {@code key} and returns its position: the ring grows if full, and records
     * with a greater key shift up. The caller fills the slot ({@code words}, {@code refs}, {@code cols}, cold values) and
     * calls {@link #close}.
     */
    protected final long open(long key) {
        ensure();
        long position = tail;
        while (position > head && keyAt(position - 1) > key) position--;
        for (long p = tail; p > position; p--) move(p - 1, p);
        return position;
    }

    /** The opened record is in: the tail passes it and the ring is live. */
    protected final void close() {
        tail++;
        if (live++ == 0 && level != null) level.liveChanged(index, true);
    }

    /** Appends a record whose 8 words are {@code src[srcAt..]} (ordered by its order word); returns its position. */
    public final long append(Object ref, long[] src, int srcAt, long colsWord) {
        long position = open(src[srcAt + orderWord]);
        int i = (int) position & mask;
        System.arraycopy(src, srcAt, words, i << SHIFT, WIDTH);
        refs[i] = ref;
        if (tracked(ref)) trackedCount++;
        cols[i] = colsWord;
        close();
        return position;
    }

    /** Retires the record at {@code position} (a tombstone; the head passes leading tombstones). */
    public final void retireAt(long position) {
        int i = (int) position & mask;
        if (trackedCount != 0 && tracked(refs[i])) trackedCount--;
        refs[i] = null;
        while (head < tail && refs[(int) head & mask] == null) head++;
        if (--live == 0 && level != null) level.liveChanged(index, false);
    }

    /** Undo of {@link #retireAt}: the reference is back (the words and cold values were kept). */
    public final void undoRetireAt(long position, Object ref) {
        refs[(int) position & mask] = ref;
        if (tracked(ref)) trackedCount++;
        if (position < head) head = position;
        if (live++ == 0 && level != null) level.liveChanged(index, true);
    }

    /** Undo of an append: the record leaves the ring and the ones above it close the gap. */
    public final void removeAt(long position) {
        if (trackedCount != 0 && tracked(refs[(int) position & mask])) trackedCount--;
        for (long p = position; p + 1 < tail; p++) move(p + 1, p);
        refs[(int) --tail & mask] = null;
        if (head > tail) head = tail;
        if (--live == 0 && level != null) level.liveChanged(index, false);
    }

    /** The order key of the record at a position (a tombstone is below every key). */
    protected final long keyAt(long position) {
        int at = (int) position & mask;
        return refs[at] == null ? Long.MIN_VALUE : words[(at << SHIFT) + orderWord];
    }

    private void move(long from, long to) {
        int f = (int) from & mask, t = (int) to & mask;
        System.arraycopy(words, f << SHIFT, words, t << SHIFT, WIDTH);
        refs[t] = refs[f];
        cols[t] = cols[f];
        if (cold != null) System.arraycopy(cold, f * stride, cold, t * stride, stride);
        if (trackedCount != 0 && tracked(refs[t])) replaced(refs[t], to);
    }
}
