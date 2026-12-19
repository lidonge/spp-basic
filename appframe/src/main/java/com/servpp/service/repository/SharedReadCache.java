package com.servpp.service.repository;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A shared row cache of APP tables (APP key {@code readCache: caffeine} or {@code readCache: valkey}, A-213): a thin
 * adapter over a widely used cache library, found by {@link java.util.ServiceLoader} under its {@link #name()}.
 * Sizes, time-to-live, hosts and credentials are the library's own native configuration, loaded by the adapter; the
 * APP only says which implementation serves which table.
 *
 * <p>Correctness does not rest on the library: every entry is stored under the table's <em>epoch</em>. A reader takes
 * the epoch together with its lookup, reads the database on a miss and stores the row under that same epoch.
 * {@link #invalidate} advances the epoch of a table, so a row read before a commit can never be found after it, even
 * when its store races with the invalidation. Entries of older epochs are never read again and only wait to expire.
 * The framework calls {@link #invalidate} for exactly the tables a transaction wrote, after it committed.
 */
public interface SharedReadCache {
    /** The epoch of a table at lookup time, with the cached row of the key (null on a miss). */
    record Lookup(long epoch, TableOps.Row row) { }

    /** Provider name used in the APP key ({@code caffeine}, {@code valkey}). */
    String name();

    Lookup lookup(String table, List<?> key);

    /** Stores a row read from the database after {@code epoch} was returned by a lookup. */
    void put(String table, long epoch, List<?> key, TableOps.Row row);

    /** Every cached row of the table is stale: later lookups start a new epoch. */
    void invalidate(String table);

    /** A provider that also keeps single-table query results under the same table epoch as primary-key rows. */
    interface QueryResults extends SharedReadCache {
        /** Null rows on a miss. An empty list is a cached result. */
        record QueryLookup(long epoch, List<TableOps.Row> rows) { }

        QueryLookup lookupQuery(String table, List<?> key);

        void putQuery(String table, long epoch, List<?> key, List<TableOps.Row> rows);
    }

    /** Agreed reads take a single committed image of the whole table, including the absence of keys. */
    interface Agreed extends SharedReadCache {
        Map<String, TableOps.Row> snapshot(String table, Supplier<List<TableOps.Row>> load);

        @Override default Lookup lookup(String table, List<?> key) {
            throw new UnsupportedOperationException("Agreed caches load a table snapshot");
        }

        @Override default void put(String table, long epoch, List<?> key, TableOps.Row row) {
            throw new UnsupportedOperationException("Agreed caches load a table snapshot");
        }
    }
}
