package spp.lib;

/**
 * A fixed-capacity columnar store of {@code long} fields. A row is a position; each column is one {@code long[]}.
 * Freed positions are reused. Creating a row beyond capacity fails closed with COLUMN_STORE_FULL; columns never grow.
 */
public final class LongColumnStore implements LongRowStore {
    private long[][] columns;
    private static final java.lang.invoke.VarHandle WORDS = java.lang.invoke.MethodHandles.arrayElementVarHandle(long[].class);
    private final int capacity;
    private int[] free;
    private int freeCount;
    private int next;
    private final java.util.BitSet live = new java.util.BitSet();

    /** A store whose columns are registered by the host before use. */
    public LongColumnStore(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity must be positive");
        this.capacity = capacity;
        this.columns = new long[0][];
        this.free = new int[Math.min(16, capacity)];
    }

    public LongColumnStore(int columnCount, int capacity) {
        this(capacity);
        if (columnCount < 1) throw new IllegalArgumentException("column count must be positive");
        this.columns = new long[columnCount][capacity];
    }

    @Override public int capacity() { return capacity; }

    @Override public int size() { return next - freeCount; }

    @Override public long[] addColumn(long initialValue) {
        var column = new long[capacity];
        java.util.Arrays.fill(column, initialValue);
        columns = java.util.Arrays.copyOf(columns, columns.length + 1);
        columns[columns.length - 1] = column;
        return column;
    }

    /** A zeroed row; reuses a freed position first. */
    public int allocate() {
        int position = tryAllocate(0L);
        if (position < 0) throw new IllegalStateException("COLUMN_STORE_FULL");
        return position;
    }

    @Override public int tryAllocate(long initialValue) {
        int position;
        if (freeCount > 0) position = free[--freeCount];
        else if (next < capacity) position = next++;
        else return -1;
        live.set(position);
        for (long[] column : columns) WORDS.setVolatile(column, position, initialValue);
        return position;
    }

    @Override public void release(int position) {
        if (!live.get(position)) throw new IllegalStateException("COLUMN_STORE_DEAD_ROW");
        if (freeCount == free.length) free = java.util.Arrays.copyOf(free, (int) Math.min(capacity, 2L * free.length));
        live.clear(position);
        free[freeCount++] = position;
    }

    public long get(int column, int position) { return columns[column][position]; }

    public void set(int column, int position, long value) { columns[column][position] = value; }

    public long add(int column, int position, long delta) { return columns[column][position] += delta; }
}
