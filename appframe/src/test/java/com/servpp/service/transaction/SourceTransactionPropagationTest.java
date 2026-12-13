package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.scenario.IExecutor;
import com.servpp.service.scenario.ITransactionGroup;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Database outcomes, rather than just invocation counts, define propagation. */
public class SourceTransactionPropagationTest {
    private JdbcDataSource dataSource;
    private QuantumAccessAdapter previous;
    @Before public void setup() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:propagation_" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("create table facts(id int primary key)");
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

    @After public void restore() { DefaultTransactionManager.getInstance().setQuantumAccessAdapter(previous); }

    @Test public void pureSagaPlanCommitsPreparedLocalNodesTogether() throws Exception {
        var connections = new ArrayList<java.sql.Connection>();
        var store = new com.servpp.service.repository.JdbcObjectSnapshotStore(dataSource, value -> "{}");
        var repository = new com.servpp.service.repository.TestRepository(store,
                new com.fasterxml.jackson.databind.ObjectMapper());
        DefaultTransactionManager.getInstance().setQuantumAccessAdapter(new QuantumAccessAdapter() {
            public void executeInAccessScope(Runnable action) { fail("Ordinary Saga writes must use their repository, not the quantum resource"); }
            public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { }
        });
        class Node implements Service, TransactionalService, com.servpp.service.repository.RepositoryWriteRuleProvider {
            public java.util.Set<String> repositoryFootprint(Object[] arguments) { return java.util.Set.of(); }
            public void configureRepositoryWrites(java.util.function.Supplier<com.servpp.service.repository.ObjectRepository> supplier) { }
            public void executeInRepositoryScope(Runnable action) { repository.executeInTransaction(action); }
            public Object getRepositoryTransactionResource() { return repository.transactionResourceIdentity(); }
            public String getName() { return "node"; }
            public Object execute(Object... args) { return null; }
            public String getTransactionResourceId() { return "records"; }
            public TransactionMode getTransactionMode() { return TransactionMode.SAGA; }
        }
        var node = new Node();
        IExecutor[] calls = new IExecutor[2];
        for (int i = 0; i < calls.length; i++) {
            final int id = i + 1;
            calls[i] = new IExecutor() {
                public Service getService() { return node; }
                public boolean isPreparedOrdinaryUpdate() { return true; }
                public void execute() {
                    assertEquals(TransactionMode.SAGA, DeclaredTransactionContext.currentMode());
                    repository.verifyWriteTransaction();
                    var connection = JdbcTransactionScope.currentConnection(dataSource).orElseThrow();
                    connections.add(connection);
                    if (id == 2) {
                        try { assertEquals(List.of(), facts()); }
                        catch (Exception e) { throw new IllegalStateException(e); }
                    }
                    insert(id);
                }
            };
        }
        SourceTransactionPlan.execute(group(TransactionPropagation.REQUIRED, calls));
        assertEquals(List.of(1, 2), facts());
        assertEquals(2, connections.size());
        assertSame(connections.get(0), connections.get(1));
    }

    private static class LocalNode implements Service, TransactionalService,
            com.servpp.service.repository.RepositoryWriteRuleProvider {
        private final com.servpp.service.repository.JdbcObjectRepository repository;
        LocalNode(javax.sql.DataSource source) {
            repository = new com.servpp.service.repository.TestRepository(
                    new com.servpp.service.repository.JdbcObjectSnapshotStore(source, value -> "{}"),
                    new com.fasterxml.jackson.databind.ObjectMapper());
        }
        public String getName() { return "node"; }
        public Object execute(Object... arguments) { return null; }
        public String getTransactionResourceId() { return "same-logical-name"; }
        public TransactionMode getTransactionMode() { return TransactionMode.SAGA; }
        public java.util.Set<String> repositoryFootprint(Object[] arguments) { return java.util.Set.of(); }
        public void configureRepositoryWrites(java.util.function.Supplier<com.servpp.service.repository.ObjectRepository> supplier) { }
        public Object getRepositoryTransactionResource() { return repository.transactionResourceIdentity(); }
        public void executeInRepositoryScope(Runnable action) { repository.executeInTransaction(action); }
    }
    private IExecutor prepared(Service service, int id) {
        return new IExecutor() {
            public Service getService() { return service; }
            public Object[] getArguments() { return new Object[]{id}; }
            public boolean isPreparedOrdinaryUpdate() { return true; }
            public void execute() { insert(id); }
        };
    }
    private IExecutor prepared(Service service, Runnable work) {
        return new IExecutor() {
            public Service getService() { return service; }
            public boolean isPreparedOrdinaryUpdate() { return true; }
            public void execute() { work.run(); }
        };
    }
    private void insert(int id) {
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                try (var statement = connection.prepareStatement("insert into facts values(?)")) { statement.setInt(1, id); statement.executeUpdate(); }
                return null;
            });
        } catch (SQLException failure) { throw new IllegalStateException(failure); }
    }
    private List<Integer> facts() throws Exception {
        List<Integer> result = new ArrayList<>();
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement(); var rows = statement.executeQuery("select id from facts order by id")) {
            while (rows.next()) result.add(rows.getInt(1));
        }
        return result;
    }
    private IExecutor action(Runnable work) {
        return new IExecutor() {
            public Service getService() { return null; }
            public void execute() { work.run(); }
        };
    }
    private ITransactionGroup group(TransactionPropagation propagation, IExecutor... actions) {
        return new ITransactionGroup() {
            public TransactionMode getDeclaredTransactionMode() { return TransactionMode.AT; }
            public TransactionPropagation getPropagation() { return propagation; }
            public IExecutor[] getServices() { return actions; }
        };
    }
}
