package com.servpp.service.cache;

import com.servpp.service.repository.SharedReadCache;
import com.servpp.service.repository.SharedReadCaches;
import com.servpp.service.repository.TableOps;
import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * The {@link SharedReadCache} contract over both adapters. The Valkey cases need a server: set
 * {@code SPP_TEST_VALKEY_URI} (for example {@code redis://127.0.0.1:16379}); without it they are skipped.
 */
public class AdapterContractTest {
    private static final String VALKEY = System.getenv("SPP_TEST_VALKEY_URI");
    private final java.util.List<ValkeySharedReadCache> opened = new java.util.ArrayList<>();

    @After public void close() { opened.forEach(ValkeySharedReadCache::close); SharedReadCaches.reset(); }

    private static TableOps.Row row(String id, String name) {
        var columns = new LinkedHashMap<String, Object>();
        columns.put("code", id); columns.put("name", name);
        return new TableOps.Row(id, "3", columns);
    }

    private ValkeySharedReadCache valkey(String prefix, Duration ttl) {
        Assume.assumeNotNull(VALKEY);
        var cache = new ValkeySharedReadCache(new ValkeyConfig(VALKEY, ttl, prefix));
        opened.add(cache);
        return cache;
    }

    private static String unique() { return "t" + System.nanoTime() + ":"; }

    private void contract(SharedReadCache cache, String table) {
        var miss = cache.lookup(table, List.of("a"));
        assertNull(miss.row());
        cache.put(table, miss.epoch(), List.of("a"), row("a", "first"));
        var hit = cache.lookup(table, List.of("a"));
        assertEquals(miss.epoch(), hit.epoch());
        assertEquals("first", hit.row().columns().get("name"));
        assertEquals("a", hit.row().id());
        assertEquals("3", hit.row().revision());
        assertNull("another key of the table", cache.lookup(table, List.of("b")).row());
        assertNull("another table", cache.lookup(table + "_other", List.of("a")).row());
        cache.put(table, miss.epoch(), List.of("x", "y"), row("x/y", "composite"));
        assertEquals("composite", cache.lookup(table, List.of("x", "y")).row().columns().get("name"));
        assertNull(cache.lookup(table, List.of("x")).row());
        // an invalidation starts a new epoch; the row of the old one is gone
        cache.invalidate(table);
        var after = cache.lookup(table, List.of("a"));
        assertTrue(after.epoch() > hit.epoch());
        assertNull(after.row());
        // a store that raced with the invalidation (taken the old epoch) is never found
        cache.put(table, hit.epoch(), List.of("a"), row("a", "stale"));
        assertNull(cache.lookup(table, List.of("a")).row());
        cache.put(table, after.epoch(), List.of("a"), row("a", "second"));
        assertEquals("second", cache.lookup(table, List.of("a")).row().columns().get("name"));
        var other = cache.lookup(table + "_other", List.of("a"));
        cache.put(table + "_other", other.epoch(), List.of("a"), row("a", "kept"));
        cache.invalidate(table);
        assertEquals("another table is untouched by the invalidation", "kept", cache.lookup(table + "_other", List.of("a")).row().columns().get("name"));
    }

    @Test public void caffeineKeepsTheContract() { contract(new CaffeineSharedReadCache("maximumSize=100"), "items"); }

    @Test public void M20_cachedRowsKeepDateTimeJdbcValues() {
        var cache = new CaffeineSharedReadCache("maximumSize=100");
        var columns = new LinkedHashMap<String, Object>();
        columns.put("at", java.time.OffsetDateTime.parse("2026-12-10T22:00:00.125+13:00"));
        columns.put("zero", java.time.OffsetDateTime.parse("2026-12-10T22:00:00+13:00"));
        columns.put("past", java.time.OffsetDateTime.parse("1970-01-01T12:59:59.875+13:00"));
        columns.put("missing", null);
        var row = new TableOps.Row("stamp", "1", columns);
        var key = List.of("stamp");
        var miss = cache.lookup("facts", key);
        assertNull(miss.row());
        cache.put("facts", miss.epoch(), key, row);
        assertEquals(columns, cache.lookup("facts", key).row().columns());
        assertEquals(columns, RowCodec.decode(RowCodec.encode(row)).columns());
        assertEquals(columns, RowCodec.decodeSnapshot(RowCodec.encodeSnapshot(List.of(row))).get("stamp").columns());
    }

    @Test public void caffeineQueryResultsAndRowsShareTheEpoch() {
        var cache = new CaffeineSharedReadCache("maximumSize=100");
        var key = List.of("a");
        var miss = cache.lookupQuery("items", key);
        assertNull(miss.rows());
        cache.putQuery("items", miss.epoch(), key, List.of());
        cache.put("items", miss.epoch(), key, row("a", "first"));
        assertEquals(List.of(), cache.lookupQuery("items", key).rows());
        assertEquals("a", cache.lookup("items", key).row().id());

        cache.invalidate("items");
        cache.putQuery("items", miss.epoch(), key, List.of(row("a", "stale")));
        assertNull(cache.lookupQuery("items", key).rows());
        assertNull(cache.lookup("items", key).row());
    }

    @Test public void valkeyKeepsTheContract() { contract(valkey(unique(), Duration.ofMinutes(5)), "items"); }

    @Test public void caffeineEntriesExpireByTheNativeSpec() throws Exception {
        var cache = new CaffeineSharedReadCache("expireAfterWrite=1s");
        var look = cache.lookup("items", List.of("a"));
        cache.put("items", look.epoch(), List.of("a"), row("a", "first"));
        assertNotNull(cache.lookup("items", List.of("a")).row());
        Thread.sleep(1300);
        assertNull(cache.lookup("items", List.of("a")).row());
    }

    @Test public void caffeineSpecComesFromTheComponentsOwnConfiguration() {
        assertEquals(CaffeineConfig.DEFAULT_SPEC, CaffeineConfig.spec());
        String previous = System.getProperty("caffeine.spec");
        System.setProperty("caffeine.spec", "maximumSize=5");
        try { assertEquals("maximumSize=5", CaffeineConfig.spec()); } finally { restoreProperty("caffeine.spec", previous); }
    }

    @Test public void valkeyEntriesExpireAfterTheConfiguredTtl() throws Exception {
        var cache = valkey(unique(), Duration.ofMillis(800));
        var look = cache.lookup("items", List.of("a"));
        cache.put("items", look.epoch(), List.of("a"), row("a", "first"));
        assertNotNull(cache.lookup("items", List.of("a")).row());
        Thread.sleep(1200);
        assertNull(cache.lookup("items", List.of("a")).row());
    }

    @Test public void twoProcessesShareRowsAndInvalidations() {
        String prefix = unique();
        var one = valkey(prefix, Duration.ofMinutes(5));
        var two = valkey(prefix, Duration.ofMinutes(5));
        var look = one.lookup("items", List.of("a"));
        one.put("items", look.epoch(), List.of("a"), row("a", "first"));
        assertEquals("first", two.lookup("items", List.of("a")).row().columns().get("name"));
        two.invalidate("items");
        assertNull("the other process's invalidation is seen at once", one.lookup("items", List.of("a")).row());
    }

    @Test public void aForgottenEpochCounterNeverBringsBackOldRows() throws Exception {
        String prefix = unique();
        var cache = valkey(prefix, Duration.ofMinutes(5));
        var first = cache.lookup("items", List.of("a"));
        cache.put("items", first.epoch(), List.of("a"), row("a", "old"));
        cache.invalidate("items");
        var current = cache.lookup("items", List.of("a"));
        cache.put("items", current.epoch(), List.of("a"), row("a", "new"));
        // the server loses the counter (eviction): delete it behind the adapter's back
        var raw = io.lettuce.core.RedisClient.create(io.lettuce.core.RedisURI.create(VALKEY));
        try (var connection = raw.connect()) { connection.sync().del(prefix + "items:epoch"); } finally { raw.shutdown(); }
        var restarted = cache.lookup("items", List.of("a"));
        assertTrue("a new epoch above every earlier one", restarted.epoch() > current.epoch());
        assertNull(restarted.row());
    }

    @Test public void rowsKeepTheirJdbcValuesThroughTheServer() {
        var cache = valkey(unique(), Duration.ofMinutes(5));
        var columns = new LinkedHashMap<String, Object>();
        columns.put("amount", new BigDecimal("12.3400"));
        columns.put("opened", LocalDate.of(2026, 12, 13));
        columns.put("stamp", Timestamp.valueOf("2026-12-13 10:11:12.345"));
        columns.put("count", 7L);
        columns.put("flag", true);
        columns.put("blob", new byte[]{1, 2, 3});
        columns.put("none", null);
        var look = cache.lookup("items", List.of("k"));
        cache.put("items", look.epoch(), List.of("k"), new TableOps.Row("k", null, columns));
        var back = cache.lookup("items", List.of("k")).row();
        assertEquals(new BigDecimal("12.3400"), back.columns().get("amount"));
        assertEquals(LocalDate.of(2026, 12, 13), back.columns().get("opened"));
        assertEquals(Timestamp.valueOf("2026-12-13 10:11:12.345"), back.columns().get("stamp"));
        assertEquals(7L, back.columns().get("count"));
        assertArrayEquals(new byte[]{1, 2, 3}, (byte[]) back.columns().get("blob"));
        assertTrue(back.columns().containsKey("none"));
        assertNull(back.revision());
    }

    @Test public void theRowCodecRefusesClassesOutsideTheJdk() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ObjectOutputStream(bytes)) {
            out.writeObject(new Object[]{"k", "1", new LinkedHashMap<>(Map.of("x", new ForeignValue()))});
        }
        assertThrows(IllegalStateException.class, () -> RowCodec.decode(bytes.toByteArray()));
    }

    public static final class ForeignValue implements java.io.Serializable { }

    @Test public void missingAgreedProviderIsReportedBeforeLoadingValkeyConfiguration() {
        String prior = System.setProperty("valkey.ttl", "invalid-duration");
        try {
            var failure = assertThrows(SharedReadCaches.ProviderMissingException.class,
                    () -> SharedReadCaches.provider("agreed"));
            assertTrue(failure.getMessage(), failure.getMessage().contains("appframe-cache-agreed"));
        } finally {
            if (prior == null) System.clearProperty("valkey.ttl");
            else System.setProperty("valkey.ttl", prior);
        }
    }

    @Test public void theServiceLoaderFindsBothAdapters() {
        assertEquals(CaffeineSharedReadCache.class, SharedReadCaches.provider("caffeine").getClass());
        Assume.assumeNotNull(VALKEY);
        String previous = System.getProperty("valkey.uri");
        System.setProperty("valkey.uri", VALKEY);
        try {
            var provider = SharedReadCaches.provider("valkey");
            assertEquals(ValkeySharedReadCache.class, provider.getClass());
            ((ValkeySharedReadCache) provider).close();
        } finally { restoreProperty("valkey.uri", previous); }
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) System.clearProperty(name);
        else System.setProperty(name, value);
    }
}
