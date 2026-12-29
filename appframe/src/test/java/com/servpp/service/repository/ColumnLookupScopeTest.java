package com.servpp.service.repository;

import java.sql.Connection;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import static org.junit.Assert.*;

/** hasColumn looks at the connection's own schema and matches table names literally. */
public class ColumnLookupScopeTest {
    private Connection connection() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:cols_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return source.getConnection();
    }

    private static void run(Connection connection, String sql) throws Exception {
        try (var statement = connection.createStatement()) { statement.execute(sql); }
    }

    @Test public void aTableOfAnotherSchemaIsNotThisTable() throws Exception {
        try (var connection = connection()) {
            run(connection, "create schema other");
            run(connection, "create table other.\"T1\" (code varchar(10), spp_version bigint)");
            run(connection, "create table \"T1\" (code varchar(10))");
            assertFalse(JdbcObjectSnapshotStore.hasColumn(connection, "T1", "SPP_VERSION", true));
            run(connection, "alter table \"T1\" add column spp_version bigint");
            assertTrue(JdbcObjectSnapshotStore.hasColumn(connection, "T1", "SPP_VERSION", true));
            assertFalse(JdbcObjectSnapshotStore.hasColumn(connection, "T1", "spp_version", true));
        }
    }

    @Test public void underscoreIsNotAWildcard() throws Exception {
        try (var connection = connection()) {
            run(connection, "create table \"AXB\" (code varchar(10), spp_version bigint)");
            run(connection, "create table \"A_B\" (code varchar(10))");
            assertFalse(JdbcObjectSnapshotStore.hasColumn(connection, "A_B", "SPP_VERSION", true));
            assertTrue(JdbcObjectSnapshotStore.hasColumn(connection, "AXB", "SPP_VERSION", true));
        }
    }

    @Test public void exactNameDoesNotTryOtherCases() throws Exception {
        try (var connection = connection()) {
            run(connection, "create table \"t2\" (code varchar(10), spp_version bigint)");
            assertFalse(JdbcObjectSnapshotStore.hasColumn(connection, "T2", "SPP_VERSION", true));
            assertTrue(JdbcObjectSnapshotStore.hasColumn(connection, "T2", "spp_version", false));
        }
    }
}
