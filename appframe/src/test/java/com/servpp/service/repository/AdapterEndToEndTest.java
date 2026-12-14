package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.transaction.*;
import java.util.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * The shared cache with a real adapter (Caffeine or Valkey) behind the repository on H2. Skipped unless the adapters
 * are on the test classpath and {@code -Dspp.test.cache=caffeine|valkey} names one (the {@code appframe-cache} module
 * has them; see docs/reference/app-performance-keys.md). For Valkey also set {@code -Dvalkey.uri=...}.
 */
public class AdapterEndToEndTest {
    public static class Item extends com.servpp.service.ngr.TestModel {
        private String code, name;
        public String getCode() { return code; }
        public void setCode(String value) { code = value; }
        public String getName() { return name; }
        public void setName(String value) { name = value; }
    }

    private JdbcDataSource source;
    private TestRepository repository;

    @After public void cleanUp() { SharedReadCaches.reset(); }

    private void open(String provider) throws Exception {
        SharedReadCaches.reset();
        source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:adapter_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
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
        p.setProperty("table.ITEMS.readCache", provider);
        var catalog = AppDdlCatalog.fromProperties(p);
        new JdbcAppDdlSchemaManager(source).ensureTables(catalog);
        repository = new TestRepository(store, mapper);
        repository.useAppDdlCatalog(catalog);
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
        if (failure[0] != null) throw new AssertionError(failure[0]);
    }

    @Test public void sharedHitsOwnWritesOtherInvocationsAndRollback() throws Exception {
        String provider = System.getProperty("spp.test.cache");
        Assume.assumeNotNull(provider);
        open(provider);
        String code = "k" + System.nanoTime();     // a shared server may hold rows of earlier runs
        var item = new Item(); item.setCode(code); item.setName("first");
        transaction(() -> write(TestWriteRule.Operation.INSERT, item));
        SharedReadCaches.resetCounters();
        transaction(() -> assertEquals("first", name(code)));
        transaction(() -> assertEquals("first", name(code)));
        inOtherThread(() -> assertEquals("first", name(code)));
        assertEquals(1, SharedReadCaches.misses());
        assertEquals(2, SharedReadCaches.hits());
        // own write, then another invocation's write
        transaction(() -> {
            var read = repository.require("Item", code, Item.class);
            read.setName("second");
            write(TestWriteRule.Operation.UPDATE, read);
            assertEquals("second", name(code));
        });
        transaction(() -> assertEquals("second", name(code)));
        inOtherThread(() -> update(code, "third"));
        transaction(() -> assertEquals("third", name(code)));
        assertEquals("third", name(code));
        // rollback keeps the cached row and never shows the rolled-back write
        SharedReadCaches.resetCounters();
        assertThrows(IllegalStateException.class, () -> transaction(() -> {
            var read = repository.require("Item", code, Item.class);
            read.setName("rolled back");
            write(TestWriteRule.Operation.UPDATE, read);
            throw new IllegalStateException("injected failure");
        }));
        transaction(() -> assertEquals("third", name(code)));
        assertTrue(SharedReadCaches.hits() >= 1);
    }
}
