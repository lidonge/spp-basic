package com.servpp.service.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assume;
import org.junit.Test;

import com.servpp.service.transaction.JdbcQuantumJournalStore;

/**
 * The fewer-statement paths of the PostgreSQL demo latency fix give the same stored state as the paths they replace:
 * the snapshot of a just-inserted object (one upsert on PostgreSQL), and the per-object batch read of quantum values.
 * Runs on H2; on PostgreSQL too when {@code -Dspp.test.postgres.url=jdbc:postgresql://host:port/db} is given.
 */
public class PostgresRoundTripTest {
    @Test public void insertedSnapshotH2() throws Exception { insertedSnapshot(h2()); }
    @Test public void insertedSnapshotPostgres() throws Exception { insertedSnapshot(postgres()); }
    @Test public void batchedQuantumValuesH2() throws Exception { batchedQuantumValues(h2(), "decimal"); batchedQuantumValues(h2(), "text"); }
    @Test public void batchedQuantumValuesPostgres() throws Exception { batchedQuantumValues(postgres(), "decimal"); batchedQuantumValues(postgres(), "text"); }

    private static void insertedSnapshot(DataSource source) throws Exception {
        String table = "rt_snap_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(source, value -> "json:" + value, table);
        try (Connection connection = source.getConnection()) {
            connection.setAutoCommit(false);
            String first = store.saveInserted(connection, "Line", "L-1", "a");
            // A stale snapshot of the same identity is overwritten, exactly as rewrite-else-insert did.
            String second = store.saveInserted(connection, "Line", "L-1", "b");
            String plain = store.save(connection, "Line", "L-2", "c");
            connection.commit();
            var one = store.find("Line", "L-1").orElseThrow();
            assertEquals("json:b", one.payloadJson());
            assertEquals(second, one.revision());
            assertFalse(first.equals(second));
            assertEquals(plain, store.find("Line", "L-2").orElseThrow().revision());
            assertEquals("json:c", store.find("Line", "L-2").orElseThrow().payloadJson());
        }
    }

    private static void batchedQuantumValues(DataSource source, String storage) throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        JdbcQuantumJournalStore store = new JdbcQuantumJournalStore(source, "rt_qj_" + suffix, "rt_qv_" + suffix, storage);
        store.seedCurrentValue("g", "Account.balance", "A-1", new BigDecimal("45.000000"));
        store.seedCurrentValue("g", "Account.hold", "A-1", new BigDecimal("0"));
        store.seedCurrentValue("g", "Account.balance", "A-2", new BigDecimal("7"));
        List<String> ids = List.of("Account.balance", "Account.hold", "Account.missing");
        Map<String, BigDecimal> batched = store.findCurrentValues(ids, "A-1");
        assertEquals(2, batched.size());
        for (String id : ids) {
            var single = store.findCurrentValue(id, "A-1");
            assertEquals(single.isPresent(), batched.containsKey(id));
            single.ifPresent(value -> assertEquals(0, value.compareTo(batched.get(id))));
        }
    }

    private static DataSource h2() {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:rt_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return source;
    }

    private static DataSource postgres() {
        String url = System.getProperty("spp.test.postgres.url");
        Assume.assumeNotNull(url);
        org.postgresql.ds.PGSimpleDataSource source = new org.postgresql.ds.PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(System.getProperty("spp.test.postgres.user", "postgres"));
        source.setPassword(System.getProperty("spp.test.postgres.password", "postgres"));
        return source;
    }
}
