package com.servpp.service.transaction;
import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.repository.*;
import com.servpp.service.runtime.QuantumServiceMetadataProvider;
import com.servpp.service.scenario.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

/**
 * A LOCAL transaction that touches only ordinary repository rows is a plain JDBC transaction on the repository
 * datasource, even when the installed quantum journal lives on another (bootstrap) datasource. A LOCAL transaction in
 * which a quantum transfer participates still requires the journal to share the JDBC resource.
 */
public class LocalTransactionWithoutQuantumTest {
    @Test public void ordinaryLocalUpdateCommitsWithoutSharedJournal() throws Exception { verify(false, false, false); }
    @Test public void ordinaryLocalUpdateRollsBackOnFailingCheck() throws Exception { verify(true, false, false); }
    @Test public void quantumLocalStillRequiresSharedJdbcResource() throws Exception { verify(false, true, false); }
    @Test public void queryServiceWithoutRepositoryScopeDoesNotEnterQuantumScope() throws Exception { verify(false, false, true); }

    private void verify(boolean failure, boolean quantum, boolean withQueryService) throws Exception {
        String url = "jdbc:h2:mem:localtx_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        var source = new JdbcDataSource(); source.setURL(url);
        var bootstrap = new JdbcDataSource(); bootstrap.setURL(url);   // same database, different resource
        try (var c = source.getConnection(); var s = c.createStatement()) { s.execute("create table facts(id int primary key)"); }
        var repository = new TestRepository(new JdbcObjectSnapshotStore(source, value -> "{}"), new com.fasterxml.jackson.databind.ObjectMapper());
        var manager = DefaultTransactionManager.getInstance();
        var previousAdapter = manager.getQuantumAccessAdapter(); var previousStore = manager.getQuantumJournalStore();
        var journal = new JdbcQuantumJournalStore(bootstrap);
        manager.setQuantumJournalStore(journal);
        manager.setQuantumAccessAdapter(SettlementQuantumAccessAdapter.journal(journal));
        class Writer implements Service, TransactionalService, RepositoryWriteRuleProvider, QuantumServiceMetadataProvider {
            public String getName() { return "local.write"; } public Object execute(Object... args) { return null; }
            public String getTransactionResourceId() { return "ordinary"; } public TransactionMode getTransactionMode() { return TransactionMode.LOCAL; }
            public java.util.Set<String> repositoryFootprint(Object[] arguments) { return java.util.Set.of(); }
            public void configureRepositoryWrites(java.util.function.Supplier<ObjectRepository> supplier) { }
            public void executeInRepositoryScope(Runnable work) { repository.executeInTransaction(work); }
            public List<String> getQuantumAttributeIds() { return quantum ? List.of("Account.balance") : List.of(); }
        }
        var writer = new Writer();
        // A hydration/query service: no repository scope of its own, so no reason to open the journal datasource.
        Service query = new Service() { public String getName() { return "local.query"; } public Object execute(Object... args) { return null; } };
        IExecutor opaque = new IExecutor() {
            public Service getService() { return null; }
            public List<Service> getRepositoryScopeServices() { return withQueryService ? List.of(query, writer) : List.of(writer); }
            public TransactionMode getTransactionModeHint() { return TransactionMode.LOCAL; }
            public void execute() {
                for (int id = 1; id <= 2; id++) { final int value = id;
                    SourceTransactionUpdates.execute(new IExecutor() { public Service getService() { return writer; } public void execute() {
                        var c = JdbcTransactionScope.currentConnection(source).orElseThrow();
                        try (var s = c.prepareStatement("insert into facts values(?)")) { s.setInt(1, value); s.executeUpdate(); }
                        catch (java.sql.SQLException e) { throw new IllegalStateException(e); }
                        if (value == 2 && failure) throw new IllegalStateException("SYNTHETIC_CHECK_FAILURE");
                    } });
                }
            }
        };
        ITransactionGroup boundary = new ITransactionGroup() {
            public TransactionMode getDeclaredTransactionMode() { return TransactionMode.LOCAL; }
            public boolean usesSourceTransactionPlan() { return true; }
            public IExecutor[] getServices() { return new IExecutor[] { opaque }; }
        };
        try {
            int expected = 2;
            if (quantum) {
                assertEquals("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE",
                        assertThrows(IllegalStateException.class, boundary::execute).getMessage());
                expected = 0;
            } else if (failure) {
                assertEquals("SYNTHETIC_CHECK_FAILURE", assertThrows(IllegalStateException.class, boundary::execute).getMessage());
                expected = 0;
            } else boundary.execute();
            try (var c = source.getConnection(); var s = c.createStatement(); var rows = s.executeQuery("select count(*) from facts")) {
                rows.next(); assertEquals(expected, rows.getInt(1));
            }
            assertTrue(JdbcTransactionScope.currentConnections().isEmpty());
        } finally {
            manager.setQuantumJournalStore(previousStore); manager.setQuantumAccessAdapter(previousAdapter);
            DefaultTransactionManager.clearLastContext();
            try (var c = source.getConnection(); var s = c.createStatement()) { s.execute("shutdown"); }
        }
    }
}
