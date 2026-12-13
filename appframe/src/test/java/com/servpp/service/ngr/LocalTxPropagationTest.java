package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionPropagation;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

/**
 * NGR LocalTx b2: REQUIRES_NEW and NESTED blocks in their generated LocalTx form (LocalBlocks.localPlan(propagation,
 * mode, ..)) inside an enclosing LocalTx block. REQUIRES_NEW commits on its own connection and survives the enclosing
 * failure; NESTED runs in a savepoint: its failure undoes only its rows and restores, the enclosing block commits.
 */
public class LocalTxPropagationTest {
    private static DataSource h2() throws SQLException {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:propagation-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        try (Connection connection = dataSource.getConnection()) { connection.createStatement().execute("create table t (v int)"); }
        return dataSource;
    }

    private static int count(DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection(); var rows = connection.createStatement().executeQuery("select count(*) from t")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static void insert(LocalTx tx, int value) {
        try { tx.connection().createStatement().execute("insert into t values (" + value + ")"); }
        catch (SQLException e) { throw new IllegalStateException(e); }
    }

    /** The emitted shape of a block of {@code propagation}: frames, its own try (LocalTx ...), commit or fail. */
    private static void block(TransactionPropagation propagation, DataSource dataSource, Consumer<LocalTx> body) {
        LocalBlocks.localPlan(propagation, TransactionMode.LOCAL, new Object[0], () -> {
            try (LocalTx tx = LocalTx.begin(dataSource)) {
                try {
                    body.accept(tx);
                    SourceTransactionBoundary.assertCommittable();
                    tx.commit();
                } catch (SQLException | RuntimeException | Error failure) { tx.fail(failure); throw failure; }
            } catch (SQLException sql) { throw new IllegalStateException(sql); }
        });
    }

    @Test
    public void requiresNewCommitsOnItsOwnAndSurvivesTheEnclosingFailure() throws SQLException {
        DataSource dataSource = h2();
        int[] inner = {0};
        assertThrows(IllegalStateException.class, () -> block(TransactionPropagation.REQUIRED, dataSource, outer -> {
            insert(outer, 1);
            block(TransactionPropagation.REQUIRES_NEW, dataSource, tx -> {
                insert(tx, 2);
                tx.onRollback(() -> inner[0] = -1);
                inner[0] = 2;
            });
            throw new IllegalStateException("OUTER");
        }));
        assertEquals("only the REQUIRES_NEW row is committed", 1, count(dataSource));
        assertEquals("the committed independent block is not undone", 2, inner[0]);
    }

    @Test
    public void nestedFailureUndoesOnlyItsOwnWork() throws SQLException {
        DataSource dataSource = h2();
        int[] inner = {0};
        block(TransactionPropagation.REQUIRED, dataSource, outer -> {
            insert(outer, 1);
            try {
                block(TransactionPropagation.NESTED, dataSource, tx -> {
                    insert(tx, 2);
                    inner[0] = 2;
                    tx.onRollback(() -> inner[0] = 0);
                    throw new IllegalStateException("NESTED");
                });
            } catch (IllegalStateException expected) {
                assertEquals("NESTED", expected.getMessage());
            }
            insert(outer, 3);
        });
        assertEquals("outer rows commit, the nested row is rolled back to its savepoint", 2, count(dataSource));
        assertEquals("the nested restore ran", 0, inner[0]);
    }
}
