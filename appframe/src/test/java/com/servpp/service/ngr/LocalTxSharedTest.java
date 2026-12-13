package com.servpp.service.ngr;

import com.servpp.service.Service;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.repository.RepositoryWriteRuleProvider;
import org.junit.Test;

import javax.sql.DataSource;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

/** An update naming another resource joins the block's LocalTx only when its repository shares the data source. */
public class LocalTxSharedTest {
    private record Writer(Object resource) implements Service, RepositoryWriteRuleProvider {
        @Override public Object execute(Object... role) { return null; }
        @Override public String getName() { return "test.write"; }
        @Override public Set<String> repositoryFootprint(Object[] arguments) { return Set.of("*"); }
        @Override public void configureRepositoryWrites(Supplier<ObjectRepository> repository) { }
        @Override public Object getRepositoryTransactionResource() { return resource; }
    }

    private static DataSource dataSource() {
        return (DataSource) java.lang.reflect.Proxy.newProxyInstance(LocalTxSharedTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test public void aNonJdbcRepositoryRunsOnTheBlockTx() {
        LocalTx tx = LocalTx.detached();
        assertSame(tx, tx.shared(new Writer(null)));
        assertSame(tx, tx.shared("not a service"));
    }

    @Test public void anotherDataSourceFailsTheLocalBlock() {
        LocalTx tx = LocalTx.detached();
        var failure = assertThrows(IllegalStateException.class, () -> tx.shared(new Writer(dataSource())));
        assertEquals("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE", failure.getMessage());
    }
}
