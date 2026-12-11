package spp.lib;

/**
 * A fixed-capacity columnar store of {@code long} fields. A row is a position; each column is one {@code long[]}.
 * Freed positions are reused. Creating a row beyond capacity fails closed with COLUMN_STORE_FULL; columns never grow.
 */
public final class LongColumnStore {
    private final long[][] columns;
    private final int capacity;
    private final int[] free;
    private int freeCount;
    private int next;
    private final java.util.BitSet live = new java.util.BitSet();

    public LongColumnStore(int columnCount, int capacity) {
        if (columnCount < 1 || capacity < 1) throw new IllegalArgumentException("columns and capacity must be positive");
        this.columns = new long[columnCount][capacity];
        this.capacity = capacity;
        this.free = new int[capacity];
    }

    public int capacity() { return capacity; }

    public int size() { return live.cardinality(); }

    /** A zeroed row; reuses a freed position first. */
    public int allocate() {
        int position;
        if (freeCount > 0) position = free[--freeCount];
        else if (next < capacity) position = next++;
        else throw new IllegalStateException("COLUMN_STORE_FULL");
        live.set(position);
        for (long[] column : columns) column[position] = 0L;
        return position;
    }

    public void release(int position) {
        if (!live.get(position)) throw new IllegalStateException("COLUMN_STORE_DEAD_ROW");
        live.clear(position);
        free[freeCount++] = position;
    }

    public long get(int column, int position) { return columns[column][position]; }

    public void set(int column, int position, long value) { columns[column][position] = value; }

    public long add(int column, int position, long delta) { return columns[column][position] += delta; }
}
