import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The shared read cache of the tables with the APP key {@code readCache: caffeine} (A-213, A-450, A-591): rows read by
 * primary key without a lock, and the results of its queries by other keys, are served from a per-process Caffeine
 * cache; a miss reads the database and stores the row.
 *
 * <p>A hit is the cached object itself (A-591): a read-only participant is filled from it without a copy per read; a
 * participant the scenario changes is a private copy. Tables with quantum attributes are never served by reference
 * (see SppQuantumReadCache).
 *
 * <p>Invalidation by written key (A-591): each write to a table (insert, update, delete) records its primary key as
 * written by the transaction; when the transaction commits, exactly those keys leave the cache (the next read loads
 * the full row) and the table's cached queries by other keys are dropped (any write can change a query's result). A
 * write whose key is not known (bulk SQL) drops the whole table at commit, and so does any mix of the two in one
 * transaction. Nothing is written back into the cache. A rollback invalidates nothing; a commit whose outcome is
 * unknown invalidates like a commit. Until it commits, a transaction does not read a table it has written from the
 * cache (it sees its own writes) and does not fill it. A write outside a transaction invalidates at once.
 *
 * <p>A reader never stores a row it loaded before a write's invalidation: each table counts its invalidations, a
 * reader notes the count before it loads, and stores its row atomically on the key only if the count is unchanged.
 *
 * <p>A read by primary key that finds no row caches that too (absent reference data is the normal case for some
 * tables); the insert of that key removes it, so a row this process inserts is seen as soon as the insert commits. A
 * row inserted by another process or by SQL by hand is seen after the time-to-live, like any other write of another
 * process. Absent keys share the size bound with the rows.
 *
 * <p>Sizes and time-to-live: the system property {@code caffeine.spec} (Caffeine's {@code CaffeineSpec} syntax),
 * default {@code maximumSize=10000,expireAfterWrite=10m}. The cache is per process: a write by another process or by
 * SQL by hand is seen after the time-to-live; in a deployment of several instances an invalidation reaches only the
 * instance that wrote (consistency across instances is not part of this cache, A-591).
 *
 * <p>Key precondition: entries are found by Java {@code equals} on the key list built by {@code SppTxRows.key}; only a
 * {@code BigDecimal} part is normalised (trailing zeros stripped). A reader and a writer must therefore pass the key
 * parts with the same Java types (a {@code Long} key never equals an {@code Integer} one).
 */
public final class SppReadCache {
    private static final System.Logger LOG = System.getLogger(SppReadCache.class.getName());
    private static final ConcurrentHashMap<String, Region> REGIONS = new ConcurrentHashMap<>();

    /** {@code load} and {@code copy} are kept for {@link #audit} only. */
    private record Entry(long epoch, Object row, Supplier<?> load, UnaryOperator<?> copy) { }

    /** The cached result of a primary-key read that found no row. */
    private static final Object ABSENT = new Object();

    private static final class Region {
        /** Advanced by every invalidation of the table, whole or by key: a reader's store checks it. */
        private final AtomicLong changes = new AtomicLong();
        /** Advanced when the whole table is invalidated: a row entry of an older epoch is stale. */
        private final AtomicLong rowEpoch = new AtomicLong();
        /** Advanced by every invalidation (any write can change a query's result): a query entry of an older epoch is stale. */
        private final AtomicLong queryEpoch = new AtomicLong();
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

    /** The keys the current transaction has written by table ({@code null}: key unknown, the whole table). */
    private static final class Written implements TransactionSynchronization {
        private final Map<String, Set<List<Object>>> tables = new HashMap<>();

        void add(String table, List<Object> key) {
            if (key == null) {
                tables.put(table, null);
                return;
            }
            if (tables.containsKey(table) && tables.get(table) == null) return;
            tables.computeIfAbsent(table, unused -> new HashSet<>()).add(key);
        }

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
            invalidateAll();
        }

        private void invalidateAll() {
            tables.forEach((table, keys) -> {
                if (keys == null) invalidate(table);
                else for (var key : keys) invalidate(table, key);
            });
        }

        @Override
        public void afterCompletion(int status) {
            TransactionSynchronizationManager.unbindResourceIfPossible(Written.class);
            if (status == STATUS_UNKNOWN) invalidateAll();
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
     * is {@code copy} of the loaded row, never the loaded object (MyBatis may hand it out again in the same session; a
     * table with quantum attributes stores its ordinary image only).
     */
    public static <T> T read(String table, List<Object> key, Supplier<T> load, UnaryOperator<T> copy) {
        var own = current();
        if (own != null && own.tables.containsKey(table)) return load.get();
        var region = region(table);
        long changes = region.changes.get();
        long epoch = region.rowEpoch.get();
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
        if (region.changes.get() == changes) {
            try {
                var entry = new Entry(epoch, row == null ? ABSENT : copy.apply(row), load, copy);
                // Atomic on the key: an invalidation after this reader noted the count wins over its store.
                region.rows.asMap().compute(key, (unused, prior) -> region.changes.get() == changes ? entry : prior);
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "read cache store failed for " + table, failure);
            }
        }
        return row;
    }

    /**
     * The rows of a query on the table by other than the primary key (a collection read by a key), from the cache or
     * {@code load}ed and stored. The result depends on the whole table, so any write of the table invalidates it. Every
     * call returns its own list; the rows of a hit are the cached objects, shared like a {@link #read} hit.
     */
    public static <T> List<T> readList(String table, List<Object> key, Supplier<List<T>> load, UnaryOperator<T> copy) {
        var own = current();
        if (own != null && own.tables.containsKey(table)) return load.get();
        var region = region(table);
        long changes = region.changes.get();
        long epoch = region.queryEpoch.get();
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
        if (region.changes.get() == changes) {
            try {
                var entry = new Entry(epoch, List.copyOf(copies(rows, copy)), load, copy);
                region.queries.asMap().compute(key, (unused, prior) -> region.changes.get() == changes ? entry : prior);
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

    /** The transaction wrote the table where the key is not known (bulk SQL): the whole table leaves the cache. */
    public static void written(String table) {
        written(table, null);
    }

    /**
     * The transaction wrote the row of the table with this primary key ({@code null}, or a key with a {@code null} part:
     * not known, the whole table): it leaves the cache when the transaction commits, at once outside a transaction.
     */
    public static void written(String table, List<Object> key) {
        if (key != null && key.contains(null)) key = null;
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            if (key == null) invalidate(table);
            else invalidate(table, key);
            return;
        }
        var own = current();
        if (own == null) {
            own = new Written();
            TransactionSynchronizationManager.bindResource(Written.class, own);
            TransactionSynchronizationManager.registerSynchronization(own);
        }
        own.add(table, key);
    }

    private static void invalidate(String table, List<Object> key) {
        var region = REGIONS.get(table);
        if (region == null) return;
        region.changes.incrementAndGet();
        region.rows.invalidate(key);
        region.queryEpoch.incrementAndGet();
        region.queries.invalidateAll();
    }

    private static void invalidate(String table) {
        var region = REGIONS.get(table);
        if (region == null) return;
        region.changes.incrementAndGet();
        region.rowEpoch.incrementAndGet();
        region.queryEpoch.incrementAndGet();
        region.rows.invalidateAll();
        region.queries.invalidateAll();
    }

    /** Drops every cached row (a new application context, or a test that changed the database by hand). */
    public static void reset() {
        REGIONS.keySet().forEach(SppReadCache::invalidate);
    }

    /** One cached entry compared with the database: {@code expected} is the entry as a fresh load would store it. */
    public interface AuditCheck {
        void check(String table, List<Object> key, Object cached, Object expected);
    }

    /**
     * Test support, not a product switch (gate G1): loads every current entry again (call outside a transaction) and
     * hands it with the cached value to {@code check}; an absent row is {@code null} on both sides.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void audit(AuditCheck check) {
        REGIONS.forEach((table, region) -> {
            long rowEpoch = region.rowEpoch.get();
            long queryEpoch = region.queryEpoch.get();
            region.rows.asMap().forEach((key, entry) -> {
                if (entry.epoch() != rowEpoch) return;
                Object fresh = entry.load().get();
                Object expected = fresh == null ? null : ((UnaryOperator) entry.copy()).apply(fresh);
                check.check(table, key, entry.row() == ABSENT ? null : entry.row(), expected);
            });
            region.queries.asMap().forEach((key, entry) -> {
                if (entry.epoch() != queryEpoch) return;
                check.check(table, key, entry.row(), copies((List) entry.load().get(), (UnaryOperator) entry.copy()));
            });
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
