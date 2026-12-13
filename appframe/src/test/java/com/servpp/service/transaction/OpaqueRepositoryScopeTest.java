package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.ngr.EmittedBlock;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.repository.RepositoryWriteRuleProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

import java.util.ArrayList;
import java.util.UUID;

import static org.junit.Assert.*;

/**
 * Serial writes of one LOCAL block share the block's connection and commit or roll back together, also when the
 * quantum store sits on another resource and when the block's first callee is an APP-bound delegate whose provider
 * owns the repository (LocalTx.forService resolves the provider's data source). Emitted LocalTx block shape.
 */
public class OpaqueRepositoryScopeTest {
    @Test public void serialWritesRollbackTogetherWhenBootstrapUsesAnotherResource() throws Exception { verify(true, false); }
    @Test public void successfulSerialWritesUseOneConnectionAndCommitTogether() throws Exception { verify(false, false); }
    @Test public void appBoundWritesRollbackTogetherThroughTheirProviderRepository() throws Exception { verify(true, true); }
    @Test public void appBoundWritesCommitOnTheProviderConnection() throws Exception { verify(false, true); }

    private void verify(boolean failure, boolean delegated) throws Exception {
        var source = new JdbcDataSource(); source.setURL("jdbc:h2:mem:opaque_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        try (var c = source.getConnection(); var s = c.createStatement()) { s.execute("create table facts(id int primary key)"); }
        var stores = QuantumStores.process(); var previous = stores.getQuantumAccessAdapter();
        stores.setQuantumAccessAdapter(new QuantumAccessAdapter() {
            public void executeInAccessScope(Runnable work) { work.run(); }
            public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { }
        });
        class Writer implements Service, TransactionalService, RepositoryWriteRuleProvider {
            public String getName() { return "provider.write"; } public Object execute(Object... args) { return null; }
            public String getTransactionResourceId() { return "ordinary"; } public TransactionMode getTransactionMode() { return TransactionMode.LOCAL; }
            public java.util.Set<String> repositoryFootprint(Object[] arguments) { return java.util.Set.of(); }
            public void configureRepositoryWrites(java.util.function.Supplier<ObjectRepository> supplier) { }
            public Object getRepositoryTransactionResource() { return source; }
        }
        var writer = new Writer();
        class Delegate implements Service, com.servpp.service.runtime.LocalServiceDelegateProvider {
            public String getName() { return "consumer.write"; } public Object execute(Object... arguments) { return null; }
            public String getLocalDelegateServiceName() { return writer.getName(); }
        }
        var container = com.servpp.service.server.DefaultServiceContainer.getInstance();
        if (delegated) container.registerService(writer.getName(), writer);
        Service first = delegated ? new Delegate() : writer;
        var connections = new ArrayList<java.sql.Connection>();
        EmittedBlock.Body body = tx -> {
            for (int id = 1; id <= 2; id++) {
                var c = tx.connection(); connections.add(c);
                try (var s = c.prepareStatement("insert into facts values(?)")) { s.setInt(1, id); s.executeUpdate(); }
                if (id == 2 && failure) throw new IllegalStateException("SYNTHETIC_SECOND_WRITE_FAILURE");
            }
        };
        try {
            if (failure) assertEquals("SYNTHETIC_SECOND_WRITE_FAILURE", assertThrows(IllegalStateException.class,
                    () -> EmittedBlock.local(new Object[0], first, null, body)).getMessage());
            else EmittedBlock.local(new Object[0], first, null, body);
            assertEquals(2, connections.size()); assertSame(connections.get(0), connections.get(1));
            try (var c = source.getConnection(); var s = c.createStatement(); var rows = s.executeQuery("select count(*) from facts")) {
                rows.next(); assertEquals(failure ? 0 : 2, rows.getInt(1));
            }
            assertTrue(JdbcTransactionScope.currentConnections().isEmpty());
        } finally {
            if (delegated) container.clear();
            stores.setQuantumAccessAdapter(previous); QuantumStores.clearLastContext();
            try (var c = source.getConnection(); var s = c.createStatement()) { s.execute("shutdown"); }
        }
    }
}
