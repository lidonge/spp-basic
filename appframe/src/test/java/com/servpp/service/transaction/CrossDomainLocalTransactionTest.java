package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.repository.*;
import com.servpp.service.scenario.*;
import com.servpp.service.scenario.IExecutor;
import com.servpp.service.scenario.ITransactionGroup;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import java.sql.SQLException;
import java.util.UUID;
import static org.junit.Assert.*;

/**
 * Documents the LOCAL contract for a scenario that calls write atomics of two domains: the writes of domain A, of
 * domain B and the quantum leg (a ledger row in the shared JDBC resource) belong to one JDBC transaction, so a
 * failure in B's atomic undoes A's write and the quantum leg. No write-back syntax is involved: the scenario simply
 * calls each domain's own atomic.
 */
public class CrossDomainLocalTransactionTest {
    private JdbcDataSource dataSource;
    private QuantumAccessAdapter previous;

    @Before public void setup() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:crossdomain_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        try (var c = dataSource.getConnection(); var s = c.createStatement()) {
            s.execute("create table a_account(id int primary key, balance int)");
            s.execute("create table b_record(id int primary key)");
            s.execute("create table quantum_leg(id int primary key)");
            s.execute("insert into a_account values(1, 500)");
        }
        var manager = DefaultTransactionManager.getInstance(); previous = manager.getQuantumAccessAdapter();
        manager.setQuantumAccessAdapter(new QuantumAccessAdapter() {
            public void executeInAccessScope(Runnable action) {
                try { JdbcTransactionScope.execute(dataSource, connection -> { action.run(); return null; }); }
                catch (SQLException failure) { throw new IllegalStateException(failure); }
            }
            public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { }
        });
    }

    @After public void cleanup() throws Exception {
        com.servpp.service.server.DefaultServiceContainer.getInstance().clear();
        DefaultTransactionManager.getInstance().setQuantumAccessAdapter(previous);
        DefaultTransactionManager.clearLastContext();
        try (var c = dataSource.getConnection(); var s = c.createStatement()) { s.execute("shutdown"); }
        assertTrue(JdbcTransactionScope.currentConnections().isEmpty());
    }

    @Test public void bothDomainsAndTheQuantumLegCommitTogether() throws Exception {
        scenario(false).execute();
        assertEquals(400, balance());
        assertEquals(1, count("b_record"));
        assertEquals(1, count("quantum_leg"));
    }

    @Test public void aFailureInDomainBRollsBackDomainAAndTheQuantumLeg() throws Exception {
        assertEquals("B_VALIDATION_FAILED", assertThrows(IllegalStateException.class, () -> scenario(true).execute()).getMessage());
        assertEquals(500, balance());
        assertEquals(0, count("b_record"));
        assertEquals(0, count("quantum_leg"));
    }

    private ITransactionGroup scenario(boolean failInB) {
        var repository = new JdbcObjectRepository(new JdbcObjectSnapshotStore(dataSource, value -> "{}"), new com.fasterxml.jackson.databind.ObjectMapper());
        // Both domains' atomics sit on the same JDBC resource; the scenario boundary opens one repository scope for them.
        var a = new Atomic(repository) { void run(boolean fail) { sql("update a_account set balance = balance - 100 where id = 1"); } };
        var leg = new Atomic(repository) { void run(boolean fail) { sql("insert into quantum_leg values(1)"); } };
        var b = new Atomic(repository) { void run(boolean fail) {
            sql("insert into b_record values(1)");
            if (fail) throw new IllegalStateException("B_VALIDATION_FAILED"); } };
        IExecutor body = new IExecutor() {
            public Service getService() { return null; }
            public java.util.List<Service> getRepositoryScopeServices() { return java.util.List.of(a, leg, b); }
            public TransactionMode getTransactionModeHint() { return TransactionMode.LOCAL; }
            public void execute() {
                for (var atomic : new Atomic[] { a, leg, b })   // the scenario only calls atomics, A then quantum leg then B
                    SourceTransactionUpdates.execute(new IExecutor() {
                        public Service getService() { return atomic; }
                        public void execute() { atomic.execute(failInB); }
                    });
            }
        };
        return new ITransactionGroup() {
            public TransactionMode getDeclaredTransactionMode() { return TransactionMode.LOCAL; }
            public boolean usesSourceTransactionPlan() { return true; }
            public IExecutor[] getServices() { return new IExecutor[] { body }; }
        };
    }

    /** Every write is a service of the owning domain; the scenario never touches a table itself. */
    private abstract class Atomic implements Service, TransactionalService, RepositoryWriteRuleProvider {
        private final JdbcObjectRepository repository;
        Atomic(JdbcObjectRepository repository) { this.repository = repository; }
        public String getName() { return "atomic"; }
        public Object execute(Object... args) { run(args.length > 0 && (Boolean) args[0]); return null; }
        abstract void run(boolean fail);
        public String getTransactionResourceId() { return "ordinary"; }
        public TransactionMode getTransactionMode() { return TransactionMode.LOCAL; }
        public java.util.List<RepositoryWriteRule> getRepositoryWriteRules() { return java.util.List.of(); }
        public void configureRepositoryWrites(java.util.function.Supplier<ObjectRepository> supplier) { }
        public void executeInRepositoryScope(Runnable work) { repository.executeInTransaction(work); }
    }

    private void sql(String statement) {
        var c = JdbcTransactionScope.currentConnection(dataSource).orElseThrow();
        try (var s = c.createStatement()) { s.executeUpdate(statement); }
        catch (SQLException failure) { throw new IllegalStateException(failure); }
    }

    private int balance() throws SQLException { return single("select balance from a_account where id = 1"); }
    private int count(String table) throws SQLException { return single("select count(*) from " + table); }
    private int single(String query) throws SQLException {
        try (var c = dataSource.getConnection(); var s = c.createStatement(); var r = s.executeQuery(query)) { r.next(); return r.getInt(1); }
    }
}
