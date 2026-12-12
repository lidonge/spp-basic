package spp.lib;

/**
 * Fixed-capacity storage for a hosted row type. An implementation has a public no-argument constructor and
 * receives the opaque APP parameters through {@link #configure}; it validates them itself and names the row
 * fields it stores in {@link #columns()}. The host serializes column registration, allocation and release. A column's
 * array and a live row's position must remain stable for the lifetime of that row.
 */
public interface LongRowStore {
    /** Takes the APP parameters; throws IllegalArgumentException with a clear message for a missing or invalid one. */
    void configure(java.util.Map<String, String> params);
    /** The unqualified row fields this store holds, in column order. Valid after {@link #configure}. */
    java.util.List<String> columns();
    /**
     * Builds a store from an APP descriptor {@code cls;key=value;key=value}: instantiates the class and passes it the
     * parameters. The host calls this when a hosted unit asks for its row table; generated code carries only the string.
     */
    static LongRowStore create(String descriptor) {
        String[] parts = descriptor.split(";");
        var params = new java.util.LinkedHashMap<String, String>();
        for (int i = 1; i < parts.length; i++) {
            int eq = parts[i].indexOf('=');
            params.put(parts[i].substring(0, eq), parts[i].substring(eq + 1));
        }
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            Class<?> type = Class.forName(parts[0], true, loader != null ? loader : LongRowStore.class.getClassLoader());
            if (!LongRowStore.class.isAssignableFrom(type))
                throw new IllegalStateException("ROW_STORE_IMPLEMENTATION_INVALID: " + parts[0] + " does not implement spp.lib.LongRowStore");
            var store = (LongRowStore) type.getDeclaredConstructor().newInstance();
            store.configure(params);
            return store;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("ROW_STORE_IMPLEMENTATION_INVALID: " + descriptor, failure);
        }
    }
    int capacity();
    int size();
    long[] addColumn(long initialValue);
    /** Returns a position with every word reset to initialValue, or -1 if full. */
    int tryAllocate(long initialValue);
    void release(int position);
}
