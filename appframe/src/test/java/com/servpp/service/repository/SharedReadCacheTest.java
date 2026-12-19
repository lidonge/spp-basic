package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.technical.ReadSource;
import com.servpp.service.transaction.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

/** APP key {@code readCache: caffeine|valkey} (A-213): shared rows, write-set invalidation after commit, rollback, bypasses. */
public class SharedReadCacheTest {
    public static class Item extends com.servpp.service.ngr.TestModel {
        private String code, name;
        private BigDecimal balance;
        public String getCode() { return code; }
        public void setCode(String value) { code = value; }
        public String getName() { return name; }
        public void setName(String value) { name = value; }
        public BigDecimal getBalance() { return balance; }
        public void setBalance(BigDecimal value) { balance = value; }
    }

    /** The smallest possible adapter: the contract of {@link SharedReadCache} over a map, with the same epoch rule. */
    static class MapCache implements SharedReadCache.QueryResults {
        record QueryEntry(String table, long epoch, List<?> key) { }
        final ConcurrentHashMap<String, AtomicLong> epochs = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, TableOps.Row> rows = new ConcurrentHashMap<>();
        final ConcurrentHashMap<QueryEntry, List<TableOps.Row>> results = new ConcurrentHashMap<>();
        final List<String> invalidations = Collections.synchronizedList(new ArrayList<>());
        @Override public String name() { return "caffeine"; }
        long epoch(String table) { return epochs.computeIfAbsent(table, t -> new AtomicLong()).get(); }
        @Override public Lookup lookup(String table, List<?> key) {
            long epoch = epoch(table);
            return new Lookup(epoch, rows.get(table + epoch + key));
        }
        @Override public void put(String table, long epoch, List<?> key, TableOps.Row row) { rows.put(table + epoch + List.copyOf(key), row); }
        @Override public QueryLookup lookupQuery(String table, List<?> key) {
            long epoch = epoch(table);
            return new QueryLookup(epoch, results.get(new QueryEntry(table, epoch, key)));
        }
        @Override public void putQuery(String table, long epoch, List<?> key, List<TableOps.Row> rows) {
            results.put(new QueryEntry(table, epoch, key), List.copyOf(rows));
        }
        @Override public void invalidate(String table) { invalidations.add(table); epochs.computeIfAbsent(table, t -> new AtomicLong()).incrementAndGet(); }
    }

    private JdbcDataSource source;
    private TestRepository repository;
    private MapCache cache;

    @After public void cleanUp() { SharedReadCaches.reset(); }

    private TestRepository open(String mode) throws Exception {
        return open(mode, false);
    }

    private TestRepository open(String mode, boolean quantum) throws Exception {
        SharedReadCaches.reset();
        cache = new MapCache() {
            @Override public String name() { return quantum && "valkey".equals(mode) ? mode : super.name(); }
        };
        SharedReadCaches.install(cache);
        source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:scache_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        var mapper = new ObjectMapper();
        var store = new JdbcObjectSnapshotStore(source, value -> {
            try { return mapper.writeValueAsString(value); } catch (Exception failure) { throw new IllegalStateException(failure); }
        });
        var p = new Properties();
        p.setProperty("tables", "ITEMS");
        p.setProperty("table.ITEMS.category", "entities");
        p.setProperty("table.ITEMS.businessType", "Item");
        p.setProperty("table.ITEMS.primaryKeys", "code");
        p.setProperty("table.ITEMS.columns", quantum ? "code,name,spaceOrdinal" : "code,name");
        if (quantum) {
            p.setProperty("table.ITEMS.column.spaceOrdinal.type", "BIGINT");
            p.setProperty("table.ITEMS.column.spaceOrdinal.objectBacked", "false");
        }
        p.setProperty("table.ITEMS.column.code.type", "VARCHAR");
        p.setProperty("table.ITEMS.column.code.objectBacked", "true");
        p.setProperty("table.ITEMS.column.name.type", "VARCHAR");
        p.setProperty("table.ITEMS.column.name.objectBacked", "true");
        if (mode != null) p.setProperty("table.ITEMS.readCache", mode);
        var catalog = AppDdlCatalog.fromProperties(p);
        new JdbcAppDdlSchemaManager(source).ensureTables(catalog);
        repository = new TestRepository(store, mapper);
        repository.useAppDdlCatalog(catalog);
        return repository;
    }

    private void transaction(Runnable action) {
        DeclaredTransactionContext.execute(TransactionMode.AT, () -> {
            try { JdbcTransactionScope.execute(source, connection -> { action.run(); return null; }); }
            catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
        });
    }

    private void write(TestWriteRule.Operation operation, Item value) {
        TestWriteSession.prepare(() -> repository,
                List.of(new TestWriteRule(operation, 0, "Item", List.of("code"), null)), new Object[]{value}).persist();
    }

    private Item item(String code, String name) { var i = new Item(); i.setCode(code); i.setName(name); return i; }

    @Test public void quantumTransfersRetainOrdinaryRowsInEveryCacheMode() throws Exception {
        for (var mode : List.of("invocation", "caffeine", "valkey")) {
            open(mode, true);
            var ledger = new JdbcQuantumJournalStore(source);
            repository.useQuantumFacts(ledger, List.of("Item.balance"));
            var debit = item("a", "first"); debit.setBalance(BigDecimal.TEN);
            transaction(() -> {
                write(TestWriteRule.Operation.INSERT, debit);
                write(TestWriteRule.Operation.INSERT, item("b", "second"));
            });
            try (var connection = source.getConnection(); var sql = connection.createStatement()) {
                sql.executeUpdate("update ITEMS set spaceOrdinal = 4 where code = 'a'");
            }

            ReadIdentityCache.execute(() -> {
                assertEquals(10, account("a").getBalance().intValueExact());
                if ("caffeine".equals(mode))
                    assertEquals(10, repository.findBy("Item", "name", "first", Item.class).getFirst().getBalance().intValueExact());
                SharedReadCaches.resetCounters();
                ReadIdentityCache.resetCounters();
                cache.invalidations.clear();
                var transfer = new QuantumEntanglementBoundary("move", List.of("ledger"));
                var amount = BigDecimal.valueOf(3);
                transfer.addRecord(new QuantumConservationRecord("total", "Item.balance", "a",
                        BigDecimal.TEN, amount.negate(), BigDecimal.valueOf(7)));
                transfer.addRecord(new QuantumConservationRecord("total", "Item.balance", "b",
                        BigDecimal.ZERO, amount, amount));
                transfer.validateConservation();
                transfer.markCommitted();
                ledger.append(new TransactionContext(Map.of("ledger", TransactionMode.QUANTUM)), transfer);

                var hit = account("a");
                assertEquals(7, hit.getBalance().intValueExact());
                assertEquals(4L, RepositoryParticipantSnapshots.platform(hit, "spaceOrdinal"));
                assertEquals(mode, 1, SharedReadCaches.hits() + ReadIdentityCache.hits());
                assertEquals(mode, List.of(), cache.invalidations);
                if ("caffeine".equals(mode)) {
                    assertEquals(7, repository.findBy("Item", "name", "first", Item.class).getFirst().getBalance().intValueExact());
                    assertEquals(2, SharedReadCaches.hits());
                }

                RowImage before = storeWithConnection(connection ->
                        RowImage.read(connection, "ITEMS", List.of("CODE"), List.of("a")));
                var image = new WriteImage(source, "Item:a", List.of(before));
                transaction(() -> {
                    var locked = repository.findForUpdate("Item", "a", Item.class).orElseThrow();
                    assertEquals(7, locked.getBalance().intValueExact());
                    assertEquals(mode, "caffeine".equals(mode) ? 2 : 1, SharedReadCaches.hits() + ReadIdentityCache.hits());
                    locked.setName("stage");
                    write(TestWriteRule.Operation.UPDATE, locked);
                    image.captureAfter(JdbcTransactionScope.currentConnection(source).orElseThrow());
                });
                assertEquals("stage", account("a").getName());

                assertThrows(IllegalStateException.class, () -> transaction(() -> {
                    var row = account("a"); row.setName("rolled back");
                    write(TestWriteRule.Operation.UPDATE, row);
                    assertEquals("rolled back", account("a").getName());
                    throw new IllegalStateException("rollback");
                }));
                assertEquals("stage", account("a").getName());
                storeWithConnection(connection -> { image.restore(connection, "SAGA"); return null; });
                assertEquals("first", account("a").getName());
                assertEquals(7, account("a").getBalance().intValueExact());
            });
        }
    }

    private Item account(String code) { return repository.require("Item", code, Item.class); }

    private <T> T storeWithConnection(JdbcTransactionScope.JdbcWork<T> work) {
        try {
            return JdbcTransactionScope.execute(source, work);
        } catch (java.sql.SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private String name(String code) { return repository.require("Item", code, Item.class).getName(); }

    private void update(String code, String name) {
        transaction(() -> {
            var read = repository.require("Item", code, Item.class);
            read.setName(name);
            write(TestWriteRule.Operation.UPDATE, read);
        });
    }

    private void inOtherThread(Runnable action) {
        var failure = new Throwable[1];
        var thread = new Thread(() -> { try { action.run(); } catch (Throwable t) { failure[0] = t; } });
        thread.start();
        try { thread.join(10000); } catch (InterruptedException e) { throw new IllegalStateException(e); }
        assertFalse(thread.isAlive());
        if (failure[0] != null) throw new AssertionError(failure[0]);
    }

    @Test public void aRowIsSharedByLaterInvocationsAndTransactions() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        assertEquals("the insert itself invalidated the (empty) table", List.of("items"), cache.invalidations);
        SharedReadCaches.resetCounters();
        transaction(() -> assertEquals("first", name("a")));
        transaction(() -> assertEquals("first", name("a")));
        inOtherThread(() -> assertEquals("first", name("a")));         // outside any transaction, other thread
        assertEquals(1, SharedReadCaches.misses());
        assertEquals(2, SharedReadCaches.hits());
    }

    @Test public void replicaUsesSharedHitButCannotRefillANewEpochWithALaggingRow() throws Exception {
        open(null);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "lagging")));
        var replica = ReadSource.of(source);
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "committed")));
        assertEquals("committed", name("a"));
        SharedReadCaches.resetCounters();
        try (var lease = ReadSource.open(replica, () -> repository)) {
            assertEquals("committed", lease.repository().get().require("Item", "a", Item.class).getName());
            assertEquals(1, SharedReadCaches.hits());
            update("a", "new");
            assertEquals("lagging", lease.repository().get().require("Item", "a", Item.class).getName());
            assertEquals(1, SharedReadCaches.misses());
            assertNull(cache.lookup("items", List.of("a")).row());
        }
        assertEquals("new", name("a"));
        assertEquals(2, SharedReadCaches.misses());
    }

    @Test public void primaryReadSeesOwnWriteWithoutPublishingItBeforeCommit() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        assertEquals("first", name("a"));
        long epoch = cache.epoch("items");
        transaction(() -> {
            var read = repository.require("Item", "a", Item.class);
            read.setName("second");
            write(TestWriteRule.Operation.UPDATE, read);
            SharedReadCaches.resetCounters();
            try (var lease = ReadSource.open(ReadSource.primary(), () -> repository)) {
                var view = lease.repository().get();
                assertSame(repository.transactionConnection().orElseThrow(), view.transactionConnection().orElseThrow());
                assertEquals("second", view.require("Item", "a", Item.class).getName());
            }
            assertEquals(0, SharedReadCaches.hits() + SharedReadCaches.misses());
            assertEquals(epoch, cache.epoch("items"));
            inOtherThread(() -> assertEquals("first", name("a")));
        });
        assertEquals(epoch + 1, cache.epoch("items"));
        try (var lease = ReadSource.open(ReadSource.primary(), () -> repository)) {
            assertEquals("second", lease.repository().get().require("Item", "a", Item.class).getName());
        }
        assertEquals("explicit primary reads also bypass a clean table", 0, SharedReadCaches.misses());
        assertEquals("second", name("a"));
        assertEquals(1, SharedReadCaches.misses());
    }

    @Test public void ownWriteIsSeenInsideTheTransactionAndInvalidatesAfterCommit() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        transaction(() -> assertEquals("first", name("a")));           // cached
        cache.invalidations.clear();
        transaction(() -> {
            var read = repository.require("Item", "a", Item.class);
            read.setName("second");
            write(TestWriteRule.Operation.UPDATE, read);
            SharedReadCaches.resetCounters();
            assertEquals("a transaction reads its own uncommitted write", "second", name("a"));
            assertEquals("and does not touch the cache for a table it wrote", 0, SharedReadCaches.hits() + SharedReadCaches.misses());
            assertEquals("nothing is invalidated before the commit", List.of(), cache.invalidations);
            inOtherThread(() -> assertEquals("another transaction still sees the committed value", "first", name("a")));
        });
        assertEquals("exactly the written table, once, after the commit", List.of("items"), cache.invalidations);
        SharedReadCaches.resetCounters();
        transaction(() -> assertEquals("second", name("a")));
        transaction(() -> assertEquals("second", name("a")));
        assertEquals(1, SharedReadCaches.misses());
        assertEquals(1, SharedReadCaches.hits());
    }

    @Test public void anotherInvocationsCommittedWriteIsSeen() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        transaction(() -> assertEquals("first", name("a")));
        inOtherThread(() -> update("a", "changed elsewhere"));
        transaction(() -> assertEquals("changed elsewhere", name("a")));
        inOtherThread(() -> update("a", "again"));
        assertEquals("again", name("a"));                               // outside a transaction as well
    }

    @Test public void rollbackKeepsTheCacheAndNeverShowsTheRolledBackWrite() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        transaction(() -> assertEquals("first", name("a")));
        cache.invalidations.clear();
        assertThrows(IllegalStateException.class, () -> transaction(() -> {
            var read = repository.require("Item", "a", Item.class);
            read.setName("rolled back");
            write(TestWriteRule.Operation.UPDATE, read);
            assertEquals("rolled back", name("a"));
            throw new IllegalStateException("injected failure");
        }));
        assertEquals("a rolled-back transaction invalidates nothing", List.of(), cache.invalidations);
        assertTrue(SharedReadCaches.writtenOn(null).isEmpty());
        SharedReadCaches.resetCounters();
        transaction(() -> assertEquals("first", name("a")));
        assertEquals("still served from the cache", 1, SharedReadCaches.hits());
        assertEquals(0, SharedReadCaches.misses());
    }

    @Test public void lockedReadGoesToTheDatabaseAndNeverFillsTheCache() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        SharedReadCaches.resetCounters();
        transaction(() -> assertTrue(repository.findForUpdate("Item", "a", Item.class).isPresent()));
        assertEquals(0, SharedReadCaches.hits() + SharedReadCaches.misses());
        assertTrue(cache.rows.isEmpty());
        transaction(() -> name("a"));
        assertEquals(1, cache.rows.size());
        SharedReadCaches.resetCounters();
        transaction(() -> assertTrue(repository.findForUpdate("Item", "a", Item.class).isPresent()));
        assertEquals("a locked read does not look at a cached row", 0, SharedReadCaches.hits());
    }

    @Test public void aStoreRacingWithAnInvalidationIsNeverRead() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        // A reader takes its epoch, reads the old row; a writer commits and invalidates; only then the reader stores.
        var lookup = cache.lookup("items", List.of("a"));
        var oldRow = new TableOps.Row("a", "0", Map.of("code", "a", "name", "first"));
        update("a", "second");
        cache.put("items", lookup.epoch(), List.of("a"), oldRow);
        transaction(() -> assertEquals("second", name("a")));
    }

    @Test public void nonPrimaryQueriesShareResultsAndRespectTheTableWriteSet() throws Exception {
        open("caffeine");
        transaction(() -> {
            write(TestWriteRule.Operation.INSERT, item("a", "first"));
            write(TestWriteRule.Operation.INSERT, item("b", "first"));
        });
        var sql = repository.table("Item").selectHead() + " where p.name = ? order by p.code";
        var query = new TableQuery(0, false, new int[]{1}, new String[]{"code"}, new boolean[]{false},
                sql, null, null, true);
        var locked = new TableQuery(0, true, new int[]{1}, new String[]{"code"}, new boolean[]{false},
                sql, sql + " for update", null);
        SharedReadCaches.resetCounters();
        var first = repository.findWhere("Item", query, new Object[]{"first"}, Item.class);
        assertEquals(List.of("a", "b"), first.stream().map(Item::getCode).toList());
        first.getFirst().setName("local edit");
        assertEquals("first", repository.findWhere("Item", query, new Object[]{"first"}, Item.class).getFirst().getName());
        assertEquals(List.of(), codes(query, "second"));
        assertEquals(List.of(), codes(query, "second"));
        assertEquals(2, SharedReadCaches.hits());
        assertEquals(2, SharedReadCaches.misses());

        cache.invalidations.clear();
        transaction(() -> {
            assertEquals(List.of("a", "b"), codes(locked, "first"));
            var firstItem = repository.findBy("Item", "name", "first", Item.class).getFirst();
            firstItem.setName("second");
            write(TestWriteRule.Operation.UPDATE, firstItem);
            assertEquals(List.of("b"), codes(query, "first"));
            assertEquals(List.of("a"), codes(query, "second"));
            assertEquals(2, SharedReadCaches.hits());
            assertEquals(3, SharedReadCaches.misses());
        });
        assertEquals(List.of("items"), cache.invalidations);
        assertEquals(List.of("b"), codes(query, "first"));
        assertEquals(List.of("a"), codes(query, "second"));
        assertEquals(5, SharedReadCaches.misses());

        cache.invalidations.clear();
        assertThrows(IllegalStateException.class, () -> transaction(() -> {
            var secondItem = repository.findWhere("Item", query, new Object[]{"second"}, Item.class).getFirst();
            secondItem.setName("rolled back");
            write(TestWriteRule.Operation.UPDATE, secondItem);
            assertEquals(List.of(), codes(query, "second"));
            throw new IllegalStateException("injected rollback");
        }));
        assertTrue(cache.invalidations.isEmpty());
        assertEquals(List.of("a"), codes(query, "second"));
        assertEquals(4, SharedReadCaches.hits());
        assertEquals(5, SharedReadCaches.misses());
    }

    private List<String> codes(TableQuery query, String name) {
        return repository.findWhere("Item", query, new Object[]{name}, Item.class).stream().map(Item::getCode).toList();
    }

    private void callerOwned(java.sql.Connection connection, String name) throws Exception {
        DeclaredTransactionContext.execute(TransactionMode.AT, () -> {
            try {
                JdbcTransactionScope.withConnection(source, connection, c -> {
                    var read = repository.require("Item", "a", Item.class);
                    read.setName(name);
                    write(TestWriteRule.Operation.UPDATE, read);
                    assertEquals("the caller's own work reads its write", name, name("a"));
                    return null;
                });
            } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
        });
    }

    @Test public void callerOwnedTransactionIsInvalidatedAgainAfterTheCallersCommit() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        transaction(() -> assertEquals("first", name("a")));
        try (var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            callerOwned(connection, "second");                       // S++ work ends; the caller has not committed
            inOtherThread(() -> assertEquals("the committed row is still the old one", "first", name("a")));   // refills the cache
            connection.commit();
            JdbcTransactionScope.afterCallerCommit(connection);
            assertEquals("the new row after the hook, not the refilled old one", "second", name("a"));
            JdbcTransactionScope.afterCallerCommit(connection);      // twice is harmless
            assertEquals("second", name("a"));
        }
    }

    @Test public void withoutTheCallerHookTheRefilledOldRowStaysUntilTheTimeToLive() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        try (var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            callerOwned(connection, "second");
            inOtherThread(() -> assertEquals("first", name("a")));
            connection.commit();
            assertEquals("documented limit: no hook, stale until the TTL", "first", name("a"));
            JdbcTransactionScope.afterCallerCommit(connection);
            assertEquals("second", name("a"));
        }
    }

    @Test public void callerRollbackLeavesTheCacheAndDropsThePendingRecord() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        try (var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            callerOwned(connection, "second");
            connection.rollback();
            JdbcTransactionScope.afterCallerRollback(connection);
            assertEquals("first", name("a"));
            JdbcTransactionScope.afterCallerCommit(connection);      // nothing pending any more
            assertEquals("first", name("a"));
        }
    }

    @Test public void keyOffNeverTouchesTheCache() throws Exception {
        open(null);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        SharedReadCaches.resetCounters();
        transaction(() -> { name("a"); name("a"); });
        assertEquals(0, SharedReadCaches.hits() + SharedReadCaches.misses());
        assertTrue(cache.rows.isEmpty());
        assertTrue(cache.invalidations.isEmpty());
    }

    @Test public void theInvocationKeyStillWorksAndIsNotShared() throws Exception {
        open("invocation");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        SharedReadCaches.resetCounters();
        transaction(() -> { name("a"); name("a"); });
        assertEquals(0, SharedReadCaches.hits() + SharedReadCaches.misses());
        assertTrue(cache.invalidations.isEmpty());
    }

    @Test public void aMissingProviderFailsClearly() throws Exception {
        open("valkey");        // only "caffeine" is installed in this test and the appframe module has no adapters
        var failure = assertThrows(IllegalStateException.class, () -> transaction(() -> write(TestWriteRule.Operation.INSERT, item("b", "x"))));
        assertTrue(failure.getMessage(), failure.getMessage().contains("PERSISTENCE_SHARED_CACHE_PROVIDER_MISSING"));
    }

    @Test public void aFailingCacheIsAMissNotABusinessFailure() throws Exception {
        open("caffeine");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        SharedReadCaches.install(new MapCache() {
            @Override public Lookup lookup(String table, List<?> key) { throw new IllegalStateException("cache down"); }
            @Override public void put(String table, long epoch, List<?> key, TableOps.Row row) { throw new IllegalStateException("cache down"); }
            @Override public void invalidate(String table) { throw new IllegalStateException("cache down"); }
        });
        transaction(() -> assertEquals("first", name("a")));
        update("a", "second");           // the commit succeeds although the invalidation failed
        transaction(() -> assertEquals("second", name("a")));
    }

    @Test public void snapshotConcurrencyDoesNotUseTheSharedCache() {
        var p = new Properties();
        p.setProperty("tables", "ITEMS");
        p.setProperty("table.ITEMS.category", "entities");
        p.setProperty("table.ITEMS.businessType", "Item");
        p.setProperty("table.ITEMS.primaryKeys", "code");
        p.setProperty("table.ITEMS.columns", "code");
        p.setProperty("table.ITEMS.column.code.type", "VARCHAR");
        p.setProperty("table.ITEMS.concurrency", "snapshot");
        p.setProperty("table.ITEMS.readCache", "valkey");
        assertNull(AppDdlCatalog.fromProperties(p).tables().get(0).sharedCache());
        p.setProperty("table.ITEMS.concurrency", "version");
        assertEquals("valkey", AppDdlCatalog.fromProperties(p).tables().get(0).sharedCache());
        p.setProperty("table.ITEMS.readCache", "redis");
        assertThrows(IllegalStateException.class, () -> AppDdlCatalog.fromProperties(p));
    }
}
