import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The shared read cache of the tables with the APP key {@code readCache: caffeine} (A-213, A-450): rows read by primary
 * key without a lock, and the results of its queries by other keys, are served from a per-process Caffeine cache; a miss reads the database and stores the row.
 *
 * <p>Invalidation by write set: each write to a table (insert, update, delete) records the table as written by the
 * transaction; when the transaction commits, exactly the tables it wrote get a new epoch, so a row read before the
 * commit is never found after it, even if its store races with the invalidation. A rollback invalidates nothing. Until
 * it commits, a transaction does not read a table it has written from the cache (it sees its own writes) and does not
 * fill it. A write outside a transaction invalidates at once. A table that holds quantum facts is never cached.
 *
 * <p>A read by primary key that finds no row caches that too (absent reference data is the normal case for some
 * tables); the same write-set invalidation removes it, so a row this process inserts is seen as soon as the insert
 * commits. A row inserted by another process or by SQL by hand is seen after the time-to-live, like any other write
 * of another process. Absent keys share the size bound with the rows.
 *
 * <p>Sizes and time-to-live: the system property {@code caffeine.spec} (Caffeine's {@code CaffeineSpec} syntax),
 * default {@code maximumSize=10000,expireAfterWrite=10m}. The cache is per process: a write by another process or by
 * SQL by hand is seen after the time-to-live.
 */
public final class SppReadCache {
    private static final System.Logger LOG = System.getLogger(SppReadCache.class.getName());
    private static final ConcurrentHashMap<String, Region> REGIONS = new ConcurrentHashMap<>();

    private record Entry(long epoch, Object row) { }

    /** The cached result of a primary-key read that found no row. */
    private static final Object ABSENT = new Object();

    private static final class Region {
        private final AtomicLong epoch = new AtomicLong();
        private final Cache<List<Object>, Entry> rows = Caffeine.from(System.getProperty("caffeine.spec",
                "maximumSize=10000,expireAfterWrite=10m")).build();
        private final Cache<List<Object>, Entry> queries = Caffeine.from(System.getProperty("caffeine.spec",
                "maximumSize=10000,expireAfterWrite=10m")).build();
    }

    private SppReadCache() {
    }

    private static Region region(String table) {
        return REGIONS.computeIfAbsent(table, unused -> new Region());
    }

    /** The tables the current transaction has written, invalidated when it commits. */
    private static final class Written implements TransactionSynchronization {
        private final Set<String> tables = new HashSet<>();

        @Override
        public void suspend() {
            TransactionSynchronizationManager.unbindResource(Written.class);
        }

        @Override
        public void resume() {
            TransactionSynchronizationManager.bindResource(Written.class, this);
        }

        @Override
        public void afterCommit() {
            for (String table : tables) invalidate(table);
        }

        @Override
        public void afterCompletion(int status) {
            TransactionSynchronizationManager.unbindResourceIfPossible(Written.class);
        }
    }

    private static Written current() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) return null;
        return (Written) TransactionSynchronizationManager.getResource(Written.class);
    }

    /**
     * The row by primary key from the cache, or {@code load}ed from the database and stored; {@code null} (no row) is
     * stored too. A hit is the cached object itself, shared by every reader (A-591: no copy for a read): callers only
     * read it (a participant is filled from it, or a private copy made for a row the scenario changes). What is stored
     * is {@code copy} of the loaded row, never the loaded object, which MyBatis may hand out again in the same session.
     */
    public static <T> T read(String table, List<Object> key, Supplier<T> load, UnaryOperator<T> copy) {
        var own = current();
        if (own != null && own.tables.contains(table)) return load.get();
        var region = region(table);
        long epoch = region.epoch.get();
        try {
            var hit = region.rows.getIfPresent(key);
            if (hit != null && hit.epoch() == epoch) {
                if (hit.row() == ABSENT) return null;
                @SuppressWarnings("unchecked")
                T row = (T) hit.row();
                return row;
            }
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "read cache unavailable for " + table, failure);
        }
        T row = load.get();
        if (region.epoch.get() == epoch) {
            try {
                region.rows.put(key, new Entry(epoch, row == null ? ABSENT : copy.apply(row)));
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "read cache store failed for " + table, failure);
            }
        }
        return row;
    }

    /**
     * The rows of a query on the table by other than the primary key (a collection read by a key), from the cache or
     * {@code load}ed and stored. The result depends on the table only, so the write-set invalidation of the table covers
     * it. Every call returns its own list; the rows of a hit are the cached objects, shared like a {@link #read} hit.
     */
    public static <T> List<T> readList(String table, List<Object> key, Supplier<List<T>> load, UnaryOperator<T> copy) {
        var own = current();
        if (own != null && own.tables.contains(table)) return load.get();
        var region = region(table);
        long epoch = region.epoch.get();
        try {
            var hit = region.queries.getIfPresent(key);
            if (hit != null && hit.epoch() == epoch) {
                @SuppressWarnings("unchecked")
                List<T> rows = (List<T>) hit.row();
                return new java.util.ArrayList<>(rows);
            }
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "read cache unavailable for " + table, failure);
        }
        List<T> rows = load.get();
        if (region.epoch.get() == epoch) {
            try {
                region.queries.put(key, new Entry(epoch, List.copyOf(copies(rows, copy))));
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "read cache store failed for " + table, failure);
            }
        }
        return rows;
    }

    private static <T> List<T> copies(List<T> rows, UnaryOperator<T> copy) {
        var result = new java.util.ArrayList<T>(rows.size());
        for (T row : rows) result.add(copy.apply(row));
        return result;
    }

    /** The transaction wrote the table: its rows leave the cache when the transaction commits. */
    public static void written(String table) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            invalidate(table);
            return;
        }
        var own = current();
        if (own == null) {
            own = new Written();
            TransactionSynchronizationManager.bindResource(Written.class, own);
            TransactionSynchronizationManager.registerSynchronization(own);
        }
        own.tables.add(table);
    }

    private static void invalidate(String table) {
        var region = REGIONS.get(table);
        if (region == null) return;
        region.epoch.incrementAndGet();
        region.rows.invalidateAll();
        region.queries.invalidateAll();
    }

    /** Drops every cached row (a new application context, or a test that changed the database by hand). */
    public static void reset() {
        REGIONS.values().forEach(region -> {
            region.epoch.incrementAndGet();
            region.rows.invalidateAll();
            region.queries.invalidateAll();
        });
    }

    /** A new application context starts with an empty cache. */
    @org.springframework.stereotype.Component
    public static class Lifecycle implements org.springframework.beans.factory.InitializingBean, org.springframework.beans.factory.DisposableBean {
        @Override
        public void afterPropertiesSet() {
            reset();
        }

        @Override
        public void destroy() {
            reset();
        }
    }
}
