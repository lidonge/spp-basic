package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionPropagation;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

/**
 * Emitted LocalTx blocks with database outcomes (NGR LocalTx; ported from AutomaticTransactionUpdatesTest and
 * SourceTransactionPropagationTest, which drove hand-written plans through ScenarioTx): prepared updates batched by
 * {@link LocalBlocks#parallel} run inside the block's transaction, and REQUIRED / NESTED propagation decide which rows
 * commit.
 */
public class LocalTxBlockSchedulingTest {
    private static JdbcDataSource h2() throws SQLException {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:scheduling_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        try (Connection connection = dataSource.getConnection()) {
            connection.createStatement().execute("create table facts(id int primary key)");
        }
        return dataSource;
    }

    private static void insert(LocalTx tx, int id) {
        try (var statement = tx.connection().prepareStatement("insert into facts values(?)")) {
            assertFalse("a block write never autocommits", tx.connection().getAutoCommit());
            statement.setInt(1, id);
            statement.executeUpdate();
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }

    private static List<Integer> facts(DataSource dataSource) throws SQLException {
        List<Integer> result = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             var rows = connection.createStatement().executeQuery("select id from facts order by id")) {
            while (rows.next()) result.add(rows.getInt(1));
        }
        return result;
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue("updates did not overlap", latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }

    private static LocalBlocks.Update update(Object argument, Runnable body) {
        return new LocalBlocks.Update(null, new Object[]{argument}, null, body);
    }

    /** The emitted shape of a LOCAL block of {@code propagation} on {@code dataSource} (compare TxEmit output). */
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

    /**
     * Was ordinaryWritesOverlapAndInheritTheOriginalTransaction: disjoint batched updates overlap and each worker runs
     * inside the caller's block (declared mode, plan, the block's quantum frame). Workers sharing a JDBC connection take
     * turns on it (see {@link #aFailingMemberRollsBackEveryMemberBatchedOrSerial}), so this block has no JDBC resource.
     */
    @Test
    public void batchedUpdatesOverlapInsideTheBlock() {
        var entered = new CountDownLatch(2);
        Set<Object> contexts = Collections.synchronizedSet(new HashSet<>());
        List<String> problems = Collections.synchronizedList(new ArrayList<>());
        Object[] caller = {null};
        // Own in-memory stores: a JDBC quantum journal would bind a shared connection the workers take turns on.
        QuantumStores.with(new QuantumStores(), () -> EmittedBlock.run(new Object[0], LocalTx::detached, "records", tx -> {
            caller[0] = LocalBlocks.activeQuantumContext();
            Runnable member = () -> {
                if (DeclaredTransactionContext.currentMode() != TransactionMode.LOCAL) problems.add("mode");
                if (!LocalBlocks.planActive()) problems.add("plan");
                contexts.add(LocalBlocks.activeQuantumContext());
                entered.countDown();
                await(entered);
            };
            LocalBlocks.parallel(null, update(new Object(), member), update(new Object(), member));
        }));
        assertEquals(List.of(), problems);
        assertTrue(caller[0] != null);
        assertEquals(Set.of(caller[0]), contexts);
    }

    /** Was failureWaitsForStartedSiblingBeforeRollback: the block rolls back (restores) only after the sibling finished. */
    @Test
    public void aFailureWaitsForTheStartedSiblingBeforeTheRestores() {
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        var entered = new CountDownLatch(2);
        var failure = assertThrows(IllegalStateException.class, () -> EmittedBlock.run(new Object[0], LocalTx::detached, null, tx ->
                LocalBlocks.parallel(null,
                        update(new Object(), () -> {
                            tx.onRollback(() -> events.add("restore:a"));
                            entered.countDown(); await(entered);
                            throw new IllegalStateException("WRITE_FAILED");
                        }),
                        update(new Object(), () -> {
                            tx.onRollback(() -> events.add("restore:b"));
                            entered.countDown(); await(entered);
                            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                            events.add("sibling-finished");
                        }))));
        assertEquals("WRITE_FAILED", failure.getMessage());
        assertTrue(events.toString(), events.indexOf("restore:a") > events.indexOf("sibling-finished"));
        assertTrue(events.toString(), events.indexOf("restore:b") > events.indexOf("sibling-finished"));
    }

    /**
     * Was borrowedJdbcWorkersRollBackTogetherAndNeverAutocommit and
     * failedLocalGroupRollsBackEveryMemberInBothSchedulingModes: members write on the block's connection (never
     * autocommit); one failing member rolls back every member's rows, batched or serial, and unbinds the connection.
     */
    @Test
    public void aFailingMemberRollsBackEveryMemberBatchedOrSerial() throws Exception {
        for (boolean batched : new boolean[]{true, false}) {
            JdbcDataSource dataSource = h2();
            Runnable first = () -> insert(currentTx(dataSource), 1);
            Runnable second = () -> { insert(currentTx(dataSource), 2); throw new IllegalStateException("WRITE_FAILED"); };
            var failure = assertThrows(IllegalStateException.class, () -> EmittedBlock.run(new Object[0],
                    () -> LocalTx.begin(dataSource), null, tx -> {
                        if (batched) LocalBlocks.parallel(null, update(new Object(), first), update(new Object(), second));
                        else { first.run(); second.run(); }
                    }));
            assertEquals("WRITE_FAILED", failure.getMessage());
            assertTrue(JdbcTransactionScope.currentConnections().isEmpty());
            assertEquals("batched=" + batched, List.of(), facts(dataSource));
        }
    }

    /** The block's LocalTx as a worker reaches it: the owner of the data source bound to the thread. */
    private static LocalTx currentTx(DataSource dataSource) {
        LocalTx owner = JdbcTransactionScope.currentOwner(dataSource);
        assertTrue("worker sees the block's transaction", owner != null);
        return owner;
    }

    /** Was localReadAndWriteUseOneConnectionDespiteDifferentServiceModes: a read inside the block sees its writes. */
    @Test
    public void aReadInsideTheBlockUsesTheBlockConnection() throws Exception {
        JdbcDataSource dataSource = h2();
        EmittedBlock.run(new Object[0], () -> LocalTx.begin(dataSource), null, tx -> {
            insert(tx, 1);
            Connection read = JdbcTransactionScope.currentConnection(dataSource).orElseThrow();
            assertSame(tx.connection(), read);
            try (var rows = read.createStatement().executeQuery("select id from facts")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
            insert(tx, 2);
        });
        assertEquals(List.of(1, 2), facts(dataSource));
    }

    /** Was caughtRequiredFailurePreventsOuterCommit: a caught failure of a joined REQUIRED block makes the outer rollback-only. */
    @Test
    public void aCaughtRequiredFailurePreventsTheOuterCommit() throws Exception {
        JdbcDataSource dataSource = h2();
        var failure = assertThrows(IllegalStateException.class, () -> block(TransactionPropagation.REQUIRED, dataSource, outer -> {
            insert(outer, 1);
            try { block(TransactionPropagation.REQUIRED, dataSource, inner -> { insert(inner, 2); throw new IllegalStateException("business rejected"); }); }
            catch (IllegalStateException expected) { assertEquals("business rejected", expected.getMessage()); }
            insert(outer, 3);
        }));
        assertEquals("TRANSACTION_ROLLBACK_ONLY", failure.getMessage());
        assertEquals(List.of(), facts(dataSource));
    }

    /** Was successfulNestedWorkStillRollsBackWithOuter: a committed NESTED savepoint is undone with its enclosing block. */
    @Test
    public void successfulNestedWorkStillRollsBackWithTheOuterBlock() throws Exception {
        JdbcDataSource dataSource = h2();
        assertThrows(IllegalStateException.class, () -> block(TransactionPropagation.REQUIRED, dataSource, outer -> {
            insert(outer, 1);
            block(TransactionPropagation.NESTED, dataSource, nested -> insert(nested, 2));
            throw new IllegalStateException("business rejected");
        }));
        assertEquals(List.of(), facts(dataSource));
    }
}
