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
    @Test public void caughtRequiredFailurePreventsOuterCommit() throws Exception {
        var failure = assertThrows(IllegalStateException.class, () -> group(TransactionPropagation.REQUIRED,
            action(() -> {
                insert(1);
                try { group(TransactionPropagation.REQUIRED, action(() -> { insert(2); failTransaction(); })).execute(); }
                catch (IllegalStateException expected) { }
                insert(3);
            })).execute());
        assertEquals("TRANSACTION_ROLLBACK_ONLY", failure.getMessage());
        assertEquals(List.of(), facts());
    }
    @Test public void nestedFailureRollsBackOnlyInnerFacts() throws Exception {
        group(TransactionPropagation.REQUIRED, action(() -> {
            insert(1);
            try { group(TransactionPropagation.NESTED, action(() -> { insert(2); failTransaction(); })).execute(); }
            catch (IllegalStateException expected) { }
            insert(3);
        })).execute();
        assertEquals(List.of(1, 3), facts());
    }
    @Test public void successfulNestedWorkStillRollsBackWithOuter() throws Exception {
        assertThrows(IllegalStateException.class, () -> group(TransactionPropagation.REQUIRED, action(() -> {
            insert(1); group(TransactionPropagation.NESTED, action(() -> insert(2))).execute(); failTransaction();
        })).execute());
        assertEquals(List.of(), facts());
    }
    @Test public void independentCommitSurvivesOuterRollback() throws Exception {
        assertThrows(IllegalStateException.class, () -> group(TransactionPropagation.REQUIRED, action(() -> {
            insert(1); group(TransactionPropagation.REQUIRES_NEW, action(() -> insert(2))).execute(); failTransaction();
        })).execute());
        assertEquals(List.of(2), facts());
    }

    @Test public void localReadAndWriteUseOneConnectionDespiteDifferentServiceModes() throws Exception {
        var writer = new LocalNode(dataSource) {
            public TransactionMode getTransactionMode() { return TransactionMode.LOCAL; }
        };
        class Query extends LocalNode implements com.servpp.service.runtime.GeneratedServiceKindProvider {
            Query() { super(dataSource); }
            public String getName() { return "read"; }
            public TransactionMode getTransactionMode() { return TransactionMode.AT; }
            public com.servpp.service.runtime.GeneratedServiceKind getGeneratedServiceKind() {
                return com.servpp.service.runtime.GeneratedServiceKind.ATOMIC_QUERY;
            }
        }
        var writerConnection = new java.util.concurrent.atomic.AtomicReference<java.sql.Connection>();
        var query = new IExecutor() {
            public Service getService() { return new Query(); }
            public void execute() {
                var connection = JdbcTransactionScope.currentConnection(dataSource).orElseThrow();
                assertSame(writerConnection.get(), connection);
                try (var sql = connection.createStatement(); var rows = sql.executeQuery("select id from facts")) {
                    assertTrue(rows.next());
                    assertEquals(1, rows.getInt(1));
                } catch (SQLException failure) {
                    throw new IllegalStateException(failure);
                }
            }
        };
        SourceTransactionPlan.execute(new ITransactionGroup() {
            public TransactionMode getDeclaredTransactionMode() { return TransactionMode.LOCAL; }
            public IExecutor[] getServices() {
                return new IExecutor[]{prepared(writer, () -> {
                    writerConnection.set(JdbcTransactionScope.currentConnection(dataSource).orElseThrow());
                    insert(1);
                }), query, prepared(writer, 2)};
            }
        });
        assertEquals(List.of(1, 2), facts());
    }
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

    private void failTransaction() { throw new IllegalStateException("business rejected"); }


    @Test public void failedLocalGroupRollsBackEveryMemberInBothSchedulingModes() throws Exception {
        for (boolean parallel : new boolean[]{false, true}) {
            var node = new LocalNode(dataSource);
            var boundary = new ITransactionGroup() {
                public boolean parallelOrdinaryUpdates() { return parallel; }
                public IExecutor[] getServices() { return new IExecutor[]{
                        prepared(node, () -> insert(1)),
                        prepared(node, () -> { insert(2); failTransaction(); })}; }
            };
            assertThrows(IllegalStateException.class, () -> SourceTransactionPlan.execute(boundary));
            assertEquals(List.of(), facts());
        }
    }


    @Test public void preparationBarrierPreventsLocalReordering() throws Exception {
        var node = new LocalNode(dataSource);
        var order = new ArrayList<String>();
        SourceTransactionPlan.execute(group(TransactionPropagation.REQUIRED,
                prepared(node, () -> { insert(1); order.add("A"); }),
                action(() -> {
                    try { assertEquals(List.of(1), facts()); }
                    catch (Exception failure) { throw new IllegalStateException(failure); }
                    order.add("prepare");
                }),
                prepared(node, () -> { insert(2); order.add("B"); })));
        assertEquals(List.of("A", "prepare", "B"), order);
    }

    @Test public void equalLogicalNamesDoNotMergeDistinctPhysicalResources() throws Exception {
        var alias = new JdbcDataSource(); alias.setURL(dataSource.getURL());
        var one = new LocalNode(dataSource);
        var two = new LocalNode(alias);
        SourceTransactionPlan.execute(group(TransactionPropagation.REQUIRED,
                prepared(one, () -> insert(1)),
                prepared(two, () -> {
                    assertTrue(JdbcTransactionScope.currentConnection(alias).isPresent());
                    assertFalse(JdbcTransactionScope.currentConnection(dataSource).isPresent());
                    try { assertEquals(List.of(1), facts()); }
                    catch (Exception failure) { throw new IllegalStateException(failure); }
                })));
        assertEquals(List.of(1), facts());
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
    public static final class MutableId extends com.servpp.service.ngr.TestModel {
        private int id;
        public int getId() { return id; }
        public void setId(int id) { this.id = id; }
    }
    private IExecutor prepared(Service service, int id) {
        return new IExecutor() {
            public Service getService() { return service; }
            public Object[] getArguments() { return new Object[]{id}; }
            public boolean isPreparedOrdinaryUpdate() { return true; }
            public void execute() { insert(id); }
        };
    }
    private void delete(int id) {
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                try (var statement = connection.prepareStatement("delete from facts where id=?")) { statement.setInt(1, id); statement.executeUpdate(); }
                return null;
            });
        } catch (SQLException failure) { throw new IllegalStateException(failure); }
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
