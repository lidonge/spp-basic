package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.transaction.*;
import java.util.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import static org.junit.Assert.*;

/** APP key {@code readCache: invocation} (A-450): hits inside one transaction, invalidation by own writes, no leaks. */
public class ReadIdentityCacheTest {
    public static class Item extends com.servpp.service.ngr.TestModel {
        private String code, name;
        public String getCode() { return code; }
        public void setCode(String value) { code = value; }
        public String getName() { return name; }
        public void setName(String value) { name = value; }
    }

    private JdbcDataSource source;
    private TestRepository repository;

    private TestRepository open(boolean cached) throws Exception {
        source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:rcache_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        var mapper = new ObjectMapper();
        var store = new JdbcObjectSnapshotStore(source, value -> {
            try { return mapper.writeValueAsString(value); } catch (Exception failure) { throw new IllegalStateException(failure); }
        });
        var p = new Properties();
        p.setProperty("tables", "ITEMS");
        p.setProperty("table.ITEMS.category", "entities");
        p.setProperty("table.ITEMS.businessType", "Item");
        p.setProperty("table.ITEMS.primaryKeys", "code");
        p.setProperty("table.ITEMS.columns", "code,name");
        p.setProperty("table.ITEMS.column.code.type", "VARCHAR");
        p.setProperty("table.ITEMS.column.code.objectBacked", "true");
        p.setProperty("table.ITEMS.column.name.type", "VARCHAR");
        p.setProperty("table.ITEMS.column.name.objectBacked", "true");
        if (cached) p.setProperty("table.ITEMS.readCache", "invocation");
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

    private void invocation(Runnable action) { ReadIdentityCache.execute(action); }

    @Test public void repeatedReadInOneInvocationHitsTheCacheAcrossItsTransactions() throws Exception {
        open(true);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        ReadIdentityCache.resetCounters();
        invocation(() -> {
            var one = new Item[1];
            transaction(() -> one[0] = repository.require("Item", "a", Item.class));
            var two = new Item[1];
            transaction(() -> two[0] = repository.require("Item", "a", Item.class));
            var three = repository.require("Item", "a", Item.class);   // outside a transaction, same invocation
            assertEquals("first", one[0].getName());
            assertEquals("first", two[0].getName());
            assertEquals("first", three.getName());
            assertNotSame("each read returns its own object; the cache keeps the row, not the participant", one[0], two[0]);
            assertEquals(2, ReadIdentityCache.hits());
            assertEquals(1, ReadIdentityCache.misses());
        });
        assertEquals(0, ReadIdentityCache.rows());
    }

    @Test public void ownWriteInvalidatesAndTheNextReadSeesIt() throws Exception {
        open(true);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        invocation(() -> transaction(() -> {
            var read = repository.require("Item", "a", Item.class);
            repository.require("Item", "a", Item.class);
            read.setName("second");
            ReadIdentityCache.resetCounters();
            write(TestWriteRule.Operation.UPDATE, read);
            assertEquals("second", repository.require("Item", "a", Item.class).getName());
            assertEquals("the read after an own write goes to the database", 1, ReadIdentityCache.misses());
            assertEquals(0, ReadIdentityCache.hits());
            repository.require("Item", "a", Item.class);
            assertEquals(1, ReadIdentityCache.hits());
        }));
        invocation(() -> transaction(() -> assertEquals("second", repository.require("Item", "a", Item.class).getName())));
    }

    @Test public void otherInvocationsAreNotAffected() throws Exception {
        open(true);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        invocation(() -> {
            repository.require("Item", "a", Item.class);
            assertEquals(1, ReadIdentityCache.rows());
            var other = new Thread(() -> invocation(() -> transaction(() -> {
                assertEquals("another invocation starts with its own empty cache", 0, ReadIdentityCache.rows());
                var winner = repository.require("Item", "a", Item.class);
                winner.setName("committed elsewhere");
                write(TestWriteRule.Operation.UPDATE, winner);
            })));
            other.start();
            try { other.join(10000); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            assertFalse(other.isAlive());
            assertEquals("this invocation keeps reading what it read", "first", repository.require("Item", "a", Item.class).getName());
        });
        invocation(() -> assertEquals("a new invocation starts empty", "committed elsewhere", repository.require("Item", "a", Item.class).getName()));
    }

    @Test public void aWorkerOfTheInvocationNeverReadsTheCacheButItsWriteInvalidates() throws Exception {
        open(true);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        invocation(() -> {
            repository.require("Item", "a", Item.class);
            ReadIdentityCache.resetCounters();
            var worker = new Thread(ReadIdentityCache.bind(() -> {
                assertEquals("first", repository.require("Item", "a", Item.class).getName());
                ReadIdentityCache.invalidate("ITEMS");
            }));
            worker.start();
            try { worker.join(10000); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            assertEquals(0, ReadIdentityCache.hits());
            assertEquals(0, ReadIdentityCache.rows());
        });
    }

    @Test public void rollbackAndSavepointRollbackDropTheCache() throws Exception {
        open(true);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        invocation(() -> {
            repository.require("Item", "a", Item.class);
            assertEquals(1, ReadIdentityCache.rows());
            assertThrows(IllegalStateException.class, () -> transaction(() -> { throw new IllegalStateException("injected failure"); }));
            assertEquals("a failed boundary drops what the invocation cached", 0, ReadIdentityCache.rows());
            transaction(() -> {
                repository.require("Item", "a", Item.class);
                try {
                    JdbcTransactionScope.withSavepoints(() -> {
                        var read = repository.require("Item", "a", Item.class);
                        read.setName("rolled back");
                        write(TestWriteRule.Operation.UPDATE, read);
                        repository.require("Item", "a", Item.class);
                        throw new IllegalStateException("undo");
                    });
                } catch (IllegalStateException expected) { }
                assertEquals("first", repository.require("Item", "a", Item.class).getName());
            });
        });
    }

    @Test public void lockedReadAlwaysGoesToTheDatabase() throws Exception {
        open(true);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        invocation(() -> transaction(() -> {
            repository.require("Item", "a", Item.class);
            ReadIdentityCache.resetCounters();
            assertTrue(repository.findForUpdate("Item", "a", Item.class).isPresent());
            assertEquals(0, ReadIdentityCache.hits());
        }));
    }

    @Test public void keyOffNeverCaches() throws Exception {
        open(false);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        ReadIdentityCache.resetCounters();
        invocation(() -> transaction(() -> {
            repository.require("Item", "a", Item.class);
            repository.require("Item", "a", Item.class);
            assertEquals(0, ReadIdentityCache.rows());
        }));
        assertEquals(0, ReadIdentityCache.hits());
        assertEquals(0, ReadIdentityCache.misses());
    }

    @Test public void readsOutsideAnyInvocationAreNotCached() throws Exception {
        open(true);
        transaction(() -> write(TestWriteRule.Operation.INSERT, item("a", "first")));
        ReadIdentityCache.resetCounters();
        transaction(() -> {
            repository.require("Item", "a", Item.class);
            repository.require("Item", "a", Item.class);
        });
        assertEquals(0, ReadIdentityCache.hits());
        assertEquals(0, ReadIdentityCache.rows());
    }

    @Test public void snapshotConcurrencyRefusesTheKey() {
        var p = new Properties();
        p.setProperty("tables", "ITEMS");
        p.setProperty("table.ITEMS.category", "entities");
        p.setProperty("table.ITEMS.businessType", "Item");
        p.setProperty("table.ITEMS.primaryKeys", "code");
        p.setProperty("table.ITEMS.columns", "code");
        p.setProperty("table.ITEMS.column.code.type", "VARCHAR");
        p.setProperty("table.ITEMS.concurrency", "snapshot");
        p.setProperty("table.ITEMS.readCache", "invocation");
        assertFalse(AppDdlCatalog.fromProperties(p).tables().get(0).invocationCache());
        p.setProperty("table.ITEMS.readCache", "forever");
        assertThrows(IllegalStateException.class, () -> AppDdlCatalog.fromProperties(p));
    }
}
