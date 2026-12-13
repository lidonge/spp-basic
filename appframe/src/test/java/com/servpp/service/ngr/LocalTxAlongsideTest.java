package com.servpp.service.ngr;

import com.servpp.service.Service;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.repository.RepositoryWriteRuleProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

/**
 * An update of an AT / XA / QUANTUM LocalTx block whose repository is on another data source runs on a boundary of that
 * data source: committed with the block, rolled back with it, its restores run by the block's boundary.
 */
public class LocalTxAlongsideTest {
    private record Writer(Object resource) implements Service, RepositoryWriteRuleProvider {
        @Override public Object execute(Object... role) { return null; }
        @Override public String getName() { return "test.write"; }
        @Override public Set<String> repositoryFootprint(Object[] arguments) { return Set.of("*"); }
        @Override public void configureRepositoryWrites(Supplier<ObjectRepository> repository) { }
        @Override public Object getRepositoryTransactionResource() { return resource; }
    }

    private static DataSource h2(String name) throws SQLException {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:alongside-" + name + "-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        try (Connection connection = dataSource.getConnection()) {
            connection.createStatement().execute("create table t (v int)");
        }
        return dataSource;
    }

    private static void insert(LocalTx tx, int value) throws SQLException {
        tx.connection().createStatement().execute("insert into t values (" + value + ")");
    }

    private static int count(DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection(); var rows = connection.createStatement().executeQuery("select count(*) from t")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    @Test public void theSameDataSourceRunsOnTheBlockTx() throws SQLException {
        DataSource first = h2("same");
        try (LocalTx tx = LocalTx.begin(first)) {
            assertSame(tx, tx.alongside(new Writer(first)));
            assertSame(tx, tx.alongside(new Writer(null)));
            tx.commit();
        }
    }

    @Test public void anotherDataSourceCommitsWithTheBlock() throws SQLException {
        DataSource first = h2("a"), second = h2("b");
        try (LocalTx tx = LocalTx.begin(first)) {
            LocalTx other = tx.alongside(new Writer(second));
            assertSame(other, tx.alongside(new Writer(second)));
            insert(tx, 1);
            insert(other, 2);
            tx.commit();
        }
        assertEquals(1, count(first));
        assertEquals(1, count(second));
    }

    @Test public void aFailedBlockRollsBackEveryDataSourceAndRunsTheRestores() throws SQLException {
        DataSource first = h2("c"), second = h2("d");
        List<String> restored = new ArrayList<>();
        var cause = new IllegalStateException("BUSINESS_RULE");
        try (LocalTx tx = LocalTx.begin(first)) {
            LocalTx other = tx.alongside(new Writer(second));
            insert(tx, 1);
            insert(other, 2);
            tx.onRollback(() -> restored.add("block"));
            other.onRollback(() -> restored.add("alongside"));
            tx.fail(cause);
        }
        assertEquals(0, count(first));
        assertEquals(0, count(second));
        assertEquals(List.of("alongside", "block"), restored);
    }

    @Test public void anXaOrAtBlockRefusesASecondDataSource() throws SQLException {
        DataSource first = h2("xa1"), second = h2("xa2");
        for (String mode : new String[]{"XA", "AT"})
            try (LocalTx tx = LocalTx.begin(first)) {
                var failure = org.junit.Assert.assertThrows(IllegalStateException.class, () -> tx.alongside(new Writer(second), mode));
                org.junit.Assert.assertTrue(failure.getMessage(), failure.getMessage().startsWith("SPP_XA_MULTI_DATASOURCE: test.write in a " + mode + " block"));
                org.junit.Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("Seata/DTM"));
            }
        assertEquals(0, count(second));
    }

    @Test public void anXaOrAtBlockOnOneDataSourceRunsOnItsOwnTx() throws SQLException {
        DataSource first = h2("xa3");
        for (String mode : new String[]{"XA", "AT"})
            try (LocalTx tx = LocalTx.begin(first)) {
                assertSame(tx, tx.alongside(new Writer(first), mode));
                assertSame(tx, tx.alongside(new Writer(null), mode));
                insert(tx, 1);
                tx.commit();
            }
        assertEquals(2, count(first));
    }

    @Test public void aQuantumBlockStillTakesASecondDataSource() throws SQLException {
        DataSource first = h2("q1"), second = h2("q2");
        try (LocalTx tx = LocalTx.begin(first)) {
            LocalTx other = tx.alongside(new Writer(second), "QUANTUM");
            insert(other, 1);
            tx.commit();
        }
        assertEquals(1, count(second));
    }
}
