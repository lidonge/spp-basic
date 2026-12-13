package com.servpp.service.transaction;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.ngr.EmittedBlock;
import com.servpp.service.ngr.LocalTx;
import com.servpp.service.ngr.QuantumStores;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

/**
 * A LOCAL block that touches only ordinary repository rows is a plain JDBC transaction on the repository data source,
 * even when the installed quantum journal lives on another (bootstrap) data source. A LOCAL block that moves quantum
 * still requires the journal to share the JDBC resource. Runs the emitted LocalTx block shape ({@link EmittedBlock}).
 */
public class LocalTransactionWithoutQuantumTest {
    @Test public void ordinaryLocalUpdateCommitsWithoutSharedJournal() throws Exception { verify(false, false, false); }
    @Test public void ordinaryLocalUpdateRollsBackOnFailingCheck() throws Exception { verify(true, false, false); }
    @Test public void quantumLocalStillRequiresSharedJdbcResource() throws Exception { verify(false, true, false); }
    @Test public void readBeforeTheWritesDoesNotOpenTheJournalDataSource() throws Exception { verify(false, false, true); }

    private void verify(boolean failure, boolean quantum, boolean withRead) throws Exception {
        String url = "jdbc:h2:mem:localtx_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        var source = new JdbcDataSource(); source.setURL(url);
        var bootstrap = new JdbcDataSource(); bootstrap.setURL(url);   // same database, different resource
        try (var c = source.getConnection(); var s = c.createStatement()) { s.execute("create table facts(id int primary key)"); }
        var stores = QuantumStores.process();
        var previousAdapter = stores.getQuantumAccessAdapter(); var previousStore = stores.getQuantumJournalStore();
        var journal = new JdbcQuantumJournalStore(bootstrap);
        stores.setQuantumStores(journal, SettlementQuantumAccessAdapter.journal(journal));
        var writer = new com.servpp.service.repository.RepositoryWriteRuleProvider() {
            public java.util.Set<String> repositoryFootprint(Object[] arguments) { return java.util.Set.of(); }
            public void configureRepositoryWrites(java.util.function.Supplier<com.servpp.service.repository.ObjectRepository> s) { }
            public Object getRepositoryTransactionResource() { return source; }
        };
        var connections = new java.util.ArrayList<java.sql.Connection>();
        EmittedBlock.Body body = tx -> {
            // A plain read runs on the caller's thread without a transaction of its own.
            if (withRead) assertTrue(JdbcTransactionScope.currentConnection(bootstrap).isEmpty());
            for (int id = 1; id <= 2; id++) {
                write(tx, id);
                connections.add(tx.connection());
                if (id == 2 && failure) throw new IllegalStateException("SYNTHETIC_CHECK_FAILURE");
            }
        };
        try {
            int expected = 2;
            if (quantum) {
                assertEquals("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE", assertThrows(IllegalStateException.class,
                        () -> EmittedBlock.local(new Object[0], writer, "ordinary", body)).getMessage());
                expected = 0;
            } else if (failure) {
                assertEquals("SYNTHETIC_CHECK_FAILURE", assertThrows(IllegalStateException.class,
                        () -> EmittedBlock.local(new Object[0], writer, null, body)).getMessage());
                expected = 0;
            } else {
                EmittedBlock.local(new Object[0], writer, null, body);
                assertSame(connections.get(0), connections.get(1));
            }
            try (var c = source.getConnection(); var s = c.createStatement(); var rows = s.executeQuery("select count(*) from facts")) {
                rows.next(); assertEquals(expected, rows.getInt(1));
            }
            assertTrue(JdbcTransactionScope.currentConnections().isEmpty());
        } finally {
            stores.setQuantumStores(previousStore, previousAdapter);
            QuantumStores.clearLastContext();
            try (var c = source.getConnection(); var s = c.createStatement()) { s.execute("shutdown"); }
        }
    }

    private static void write(LocalTx tx, int value) {
        try (var s = tx.connection().prepareStatement("insert into facts values(?)")) { s.setInt(1, value); s.executeUpdate(); }
        catch (java.sql.SQLException e) { throw new IllegalStateException(e); }
    }
}
