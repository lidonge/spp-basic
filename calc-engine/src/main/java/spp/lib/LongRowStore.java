package spp.lib;

/**
 * Fixed-capacity storage for a hosted row type. Implementations take the capacity in a public
 * int constructor. The host serializes column registration, allocation and release. A column's
 * array and a live row's position must remain stable for the lifetime of that row.
 */
public interface LongRowStore {
    int capacity();
    int size();
    long[] addColumn(long initialValue);
    /** Returns a position with every word reset to initialValue, or -1 if full. */
    int tryAllocate(long initialValue);
    void release(int position);
}
