package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.ngr.EmittedBlock;
import com.servpp.service.ngr.LocalTx;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.repository.RepositoryWriteRuleProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.sql.SQLException;
import java.util.UUID;

import static org.junit.Assert.*;

/**
 * The LOCAL contract for a scenario that calls write atomics of two domains: the writes of domain A, of domain B and
 * the quantum leg (a ledger row in the shared JDBC resource) belong to one JDBC transaction, so a failure in B's atomic
 * undoes A's write and the quantum leg. The scenario only calls each domain's own atomic, each on the block's LocalTx
 * (emitted LocalTx block shape).
 */
public class CrossDomainLocalTransactionTest {
    private JdbcDataSource dataSource;

    @Before public void setup() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:crossdomain_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        try (var c = dataSource.getConnection(); var s = c.createStatement()) {
            s.execute("create table a_account(id int primary key, balance int)");
            s.execute("create table b_record(id int primary key)");
            s.execute("create table quantum_leg(id int primary key)");
            s.execute("insert into a_account values(1, 500)");
        }
    }

    @After public void cleanup() throws Exception {
        QuantumStores.clearLastContext();
        try (var c = dataSource.getConnection(); var s = c.createStatement()) { s.execute("shutdown"); }
        assertTrue(JdbcTransactionScope.currentConnections().isEmpty());
    }

    @Test public void bothDomainsAndTheQuantumLegCommitTogether() throws Exception {
        scenario(false);
        assertEquals(400, balance());
        assertEquals(1, count("b_record"));
        assertEquals(1, count("quantum_leg"));
    }

    @Test public void aFailureInDomainBRollsBackDomainAAndTheQuantumLeg() throws Exception {
        assertEquals("B_VALIDATION_FAILED", assertThrows(IllegalStateException.class, () -> scenario(true)).getMessage());
        assertEquals(500, balance());
        assertEquals(0, count("b_record"));
        assertEquals(0, count("quantum_leg"));
    }

    private void scenario(boolean failInB) {
        var a = new Atomic("update a_account set balance = balance - 100 where id = 1", false);
        var leg = new Atomic("insert into quantum_leg values(1)", false);
        var b = new Atomic("insert into b_record values(1)", failInB);
        // A then the quantum leg then B, each atomic of its own domain on the block's transaction.
        EmittedBlock.local(new Object[0], a, null, tx -> { a.$body(tx); leg.$body(tx); b.$body(tx); });
    }

    /** Every write is a service of the owning domain; the scenario never touches a table itself. */
    private final class Atomic implements Service, TransactionalService, RepositoryWriteRuleProvider {
        private final String statement; private final boolean fail;
        Atomic(String statement, boolean fail) { this.statement = statement; this.fail = fail; }
        void $body(LocalTx tx) throws SQLException {
            try (var s = tx.connection().createStatement()) { s.executeUpdate(statement); }
            if (fail) throw new IllegalStateException("B_VALIDATION_FAILED");
        }
        public String getName() { return "atomic"; }
        public Object execute(Object... args) { throw new UnsupportedOperationException("called through $body"); }
        public String getTransactionResourceId() { return "ordinary"; }
        public TransactionMode getTransactionMode() { return TransactionMode.LOCAL; }
        public java.util.Set<String> repositoryFootprint(Object[] arguments) { return java.util.Set.of(); }
        public void configureRepositoryWrites(java.util.function.Supplier<ObjectRepository> supplier) { }
        public Object getRepositoryTransactionResource() { return dataSource; }
    }

    private int balance() throws SQLException { return single("select balance from a_account where id = 1"); }
    private int count(String table) throws SQLException { return single("select count(*) from " + table); }
    private int single(String query) throws SQLException {
        try (var c = dataSource.getConnection(); var s = c.createStatement(); var r = s.executeQuery(query)) { r.next(); return r.getInt(1); }
    }
}
