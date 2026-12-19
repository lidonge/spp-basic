package com.servpp.service.repository;

import java.sql.Connection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * Coordinates APP shared read caches and agreed table snapshots (A-213).
 *
 * <p>Write set: every write the repository makes through {@link TableOps} (and the SAGA row restores) records its table
 * as written on the transaction's connection. When the owning transaction commits, exactly those tables are
 * invalidated in their cache ({@link #committed}); when it rolls back the record is dropped and the cache is left as
 * it was ({@link #discard}). Until then the transaction itself never reads such a table from the cache and never fills
 * it ({@link #dirty}), so it sees its own writes. A read with a lock never uses the cache.
 *
 * <p>A failed eventual-cache lookup or store counts as a miss. Agreed reads propagate the failure to preserve
 * the agreed version boundary. A failed post-commit invalidation is logged at ERROR.
 */
public final class SharedReadCaches {
    private static final System.Logger LOG = System.getLogger(SharedReadCaches.class.getName());
    private static final ConcurrentHashMap<String, SharedReadCache> PROVIDERS = new ConcurrentHashMap<>();
    /** Normalised table name to the provider that serves it (filled when a repository meets a table naming one). */
    private static final ConcurrentHashMap<String, SharedReadCache> TABLES = new ConcurrentHashMap<>();
    private static final Map<Connection, Set<String>> WRITTEN = new IdentityHashMap<>();
    /** Tables written inside a caller-owned transaction whose S++ work has ended but whose commit is the caller's. */
    private static final Map<Connection, Set<String>> PENDING = new java.util.WeakHashMap<>();
    private static volatile boolean active;
    private static final LongAdder HITS = new LongAdder(), MISSES = new LongAdder();

    private SharedReadCaches() { }

    /** Normalised table name (quotes and case removed) shared by the cache keys, the write set and the SAGA images. */
    static String normal(String table) {
        return table.replace("\"", "").replace("`", "").toLowerCase(Locale.ROOT);
    }

    /** The adapter of that name on the classpath; a clear failure when the module is absent. */
    public static SharedReadCache provider(String name) {
        return PROVIDERS.computeIfAbsent(name, key -> {
            boolean agreed = "agreed".equals(key);
            return ServiceLoader.load(SharedReadCache.class).stream()
                    .filter(candidate -> !agreed || SharedReadCache.Agreed.class.isAssignableFrom(candidate.type()))
                    .map(ServiceLoader.Provider::get)
                    .filter(provider -> provider.name().equals(key))
                    .findFirst()
                    .orElseThrow(() -> new ProviderMissingException(
                            agreed ? "consistency: agreed" : "readCache: " + key,
                            agreed ? "appframe-cache-agreed" : "appframe-cache"));
        });
    }

    public static final class ProviderMissingException extends IllegalStateException {
        public static final String CODE = "PERSISTENCE_SHARED_CACHE_PROVIDER_MISSING";

        private ProviderMissingException(String binding, String module) {
            super(CODE + ": APP key " + binding + " needs the " + module + " module on the classpath");
        }
    }

    /** Uses {@code provider} for its name instead of the one found by the service loader (tests, embedding). */
    public static void install(SharedReadCache provider) { PROVIDERS.put(provider.name(), provider); }

    /** Forgets installed providers and table bindings (tests). */
    public static void reset() {
        PROVIDERS.clear(); TABLES.clear();
        synchronized (WRITTEN) { WRITTEN.clear(); PENDING.clear(); }
        active = false; HITS.reset(); MISSES.reset();
    }

    /**
     * Empties the caches of every bound table and forgets the open write sets: the store behind them was replaced
     * (a test application starts or closes its private database).
     */
    public static void invalidateAll() {
        synchronized (WRITTEN) { WRITTEN.clear(); PENDING.clear(); }
        invalidate(new HashSet<>(TABLES.keySet()), true);
    }

    /** Binds a table that names a provider; fails at once when the provider is absent. */
    static SharedReadCache bind(TableOps table) {
        var provider = provider(table.sharedReadCache());
        TABLES.put(normal(table.name()), provider);
        active = true;
        return provider;
    }

    /** Lookup of a row by key; a failing cache answers as a miss with no epoch (-1: nothing is stored afterwards). */
    static SharedReadCache.Lookup lookup(SharedReadCache cache, String table, List<?> key) {
        try {
            var found = cache.lookup(normal(table), key);
            if (found.row() != null) HITS.increment(); else MISSES.increment();
            return found;
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "shared read cache lookup failed, reading the database", failure);
            MISSES.increment();
            return new SharedReadCache.Lookup(-1, null);
        }
    }

    static void put(SharedReadCache cache, String table, long epoch, List<?> key, TableOps.Row row) {
        if (epoch < 0) return;
        try { cache.put(normal(table), epoch, key, row); }
        catch (RuntimeException failure) { LOG.log(System.Logger.Level.WARNING, "shared read cache store failed", failure); }
    }

    static List<TableOps.Row> readQuery(SharedReadCache.QueryResults cache, String table, List<?> key, boolean fill,
                                       Supplier<List<TableOps.Row>> load) {
        String name = normal(table);
        long epoch = -1;
        try {
            var found = cache.lookupQuery(name, key);
            if (found.rows() != null) {
                HITS.increment();
                return found.rows();
            }
            epoch = found.epoch();
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "shared read cache lookup failed, reading the database", failure);
        }
        MISSES.increment();
        var rows = load.get();
        if (fill && epoch >= 0) {
            try { cache.putQuery(name, epoch, key, rows); }
            catch (RuntimeException failure) { LOG.log(System.Logger.Level.WARNING, "shared read cache store failed", failure); }
        }
        return rows;
    }

    /** The transaction on {@code connection} wrote {@code table}. A no-op for a table without a shared cache. */
    static void written(Connection connection, TableOps table) {
        if (table.sharedReadCache() == null || connection == null) return;
        if (!TABLES.containsKey(normal(table.name()))) bind(table);
        synchronized (WRITTEN) { WRITTEN.computeIfAbsent(connection, c -> new HashSet<>()).add(normal(table.name())); }
    }

    /** A SAGA row restore wrote the table named by this SQL identifier (bound earlier by the stage's own write). */
    static void written(Connection connection, String identifier) {
        if (!active || connection == null) return;
        String key = normal(identifier);
        if (!TABLES.containsKey(key)) return;
        synchronized (WRITTEN) { WRITTEN.computeIfAbsent(connection, c -> new HashSet<>()).add(key); }
    }

    /** Whether the open transaction on {@code connection} has written {@code table} (its reads must bypass the cache). */
    static boolean dirty(Connection connection, String table) {
        if (connection == null) return false;
        synchronized (WRITTEN) {
            var tables = WRITTEN.get(connection);
            var pending = PENDING.get(connection);
            return tables != null && tables.contains(normal(table)) || pending != null && pending.contains(normal(table));
        }
    }

    /** The transaction on {@code connection} committed: its write set is stale in the caches. */
    public static void committed(Connection connection) {
        if (!active) return;
        Set<String> tables;
        synchronized (WRITTEN) { tables = WRITTEN.remove(connection); }
        if (tables == null) return;
        invalidate(tables, true);
    }

    /**
     * The S++ work inside a caller-owned transaction ended. Eventual caches invalidate now. The write set stays pending
     * so that reads on this connection still bypass the cache until the caller reports its outcome
     * ({@link #callerCommitted}, {@link #callerRolledBack}).
     */
    public static void endOfCallerWork(Connection connection) {
        if (!active) return;
        Set<String> tables;
        synchronized (WRITTEN) {
            tables = WRITTEN.remove(connection);
            if (tables != null) PENDING.computeIfAbsent(connection, c -> new HashSet<>()).addAll(tables);
        }
        if (tables != null) invalidate(tables, false);
    }

    /** The caller committed its own transaction: the tables written in it are invalidated again, after the commit. */
    public static void callerCommitted(Connection connection) {
        if (!active) return;
        Set<String> tables;
        synchronized (WRITTEN) { tables = PENDING.remove(connection); }
        if (tables == null) return;
        invalidate(tables, true);
    }

    /** The caller rolled back its own transaction: nothing was written, the pending record is dropped. */
    public static void callerRolledBack(Connection connection) {
        if (!active) return;
        synchronized (WRITTEN) { PENDING.remove(connection); }
    }

    private static void invalidate(Set<String> tables, boolean committed) {
        for (String table : tables) {
            var provider = TABLES.get(table);
            if (provider == null || !committed && provider instanceof SharedReadCache.Agreed) continue;
            try { provider.invalidate(table); }
            catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.ERROR, "shared read cache invalidation of " + table
                        + " failed", failure);
            }
        }
    }

    /** Restores the agreed-cache write set when a JDBC savepoint rolls back. */
    public static Runnable agreedSavepoint(Connection connection) {
        var retained = writtenOn(connection).orElseGet(Set::of);
        return () -> {
            synchronized (WRITTEN) {
                var tables = WRITTEN.get(connection);
                if (tables == null) return;
                tables.removeIf(table -> !retained.contains(table) && TABLES.get(table) instanceof SharedReadCache.Agreed);
                if (tables.isEmpty()) WRITTEN.remove(connection);
            }
        };
    }

    /** The transaction on {@code connection} rolled back or ended without committing: nothing to invalidate. */
    public static void discard(Connection connection) {
        if (!active) return;
        synchronized (WRITTEN) { WRITTEN.remove(connection); }
    }

    /** Lookups answered by a cache / sent to the database (tests, diagnostics). */
    public static long hits() { return HITS.sum(); }
    public static long misses() { return MISSES.sum(); }
    public static void resetCounters() { HITS.reset(); MISSES.reset(); }

    /** Tables currently recorded as written on {@code connection} (tests). */
    static Optional<Set<String>> writtenOn(Connection connection) {
        synchronized (WRITTEN) { var tables = WRITTEN.get(connection); return Optional.ofNullable(tables == null ? null : Set.copyOf(tables)); }
    }
}
