package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.TransactionOutcomes;
import java.util.List;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Test;

/**
 * The emitted LOCAL block (NGR LocalTx; formerly DefaultTransactionManagerTest participant cases): a failed restore keeps
 * the cause and makes the outcome UNKNOWN; the quantum frame (and so the entanglement boundary) exists only in blocks
 * that move quantum.
 */
public class LocalTxBlockOutcomeTest {
    @After public void clear() { QuantumStores.clearLastContext(); }

    private static JdbcDataSource dataSource() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:block_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    /** A request restore that throws while the block rolls back: cause kept, restore failure suppressed, UNKNOWN. */
    @Test
    public void failedRestorePreservesCauseAndUnknownOutcome() {
        JdbcDataSource ds = dataSource();
        IllegalStateException cause = new IllegalStateException("BUSINESS_FAILED");
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> EmittedBlock.run(new Object[0],
                () -> LocalTx.begin(ds), null, tx -> {
                    tx.onRollback(() -> { throw new IllegalStateException("RESTORE_FAILED"); });
                    throw cause;
                }));
        assertSame(cause, failure);
        assertEquals(1, failure.getSuppressed().length);
        assertEquals("RESTORE_FAILED", failure.getSuppressed()[0].getMessage());
        // A successful database rollback must not erase a failed request restore.
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK);
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
    }

    /** Control: the same block whose restores all succeed reports ROLLED_BACK. */
    @Test
    public void restoredBlockReportsRolledBack() {
        JdbcDataSource ds = dataSource();
        int[] restored = {0};
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> EmittedBlock.run(new Object[0],
                () -> LocalTx.begin(ds), null, tx -> {
                    tx.onRollback(() -> restored[0]++);
                    throw new IllegalStateException("BUSINESS_FAILED");
                }));
        assertEquals(1, restored[0]);
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    /** A block that moves quantum opens the frame: its context carries the boundary of the block's quantum resource. */
    @Test
    public void quantumBlockBuildsTheEntanglementBoundary() {
        QuantumStores.with(new QuantumStores(), () -> EmittedBlock.quantumOnly(new Object[0], "creditAccounting", tx -> { }));
        QuantumEntanglementBoundary boundary = QuantumStores.lastContext().getQuantumEntanglementBoundary();
        assertEquals(List.of("creditAccounting"), boundary.getResourceIds());
        assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, boundary.getStatus());
    }

    /** A block that moves no quantum has no frame, so no quantum context or boundary is built. */
    @Test
    public void blockWithoutQuantumBuildsNoBoundary() throws Exception {
        JdbcDataSource ds = dataSource();
        Object[] context = {"unset"};
        QuantumStores.with(new QuantumStores(), () -> EmittedBlock.run(new Object[0], () -> LocalTx.begin(ds), null,
                tx -> context[0] = tx.quantumContext()));
        assertNull(context[0]);
        assertNull(QuantumStores.lastContext());
    }

    /** Was DeclaredTransactionGroupTest.failureRunsParticipantRecoveryInsideTheDeclaredBoundary: restores run newest first. */
    @Test
    public void restoresRunNewestFirstWhenTheBlockFails() {
        JdbcDataSource ds = dataSource();
        List<String> events = new java.util.ArrayList<>();
        assertThrows(IllegalStateException.class, () -> EmittedBlock.run(new Object[0], () -> LocalTx.begin(ds), null, tx -> {
            tx.onRollback(() -> events.add("restore:first")); events.add("execute:first");
            tx.onRollback(() -> events.add("restore:second")); events.add("execute:second");
            throw new IllegalStateException("injected");
        }));
        assertEquals(List.of("execute:first", "execute:second", "restore:second", "restore:first"), events);
    }

    /**
     * Was DeclaredTransactionGroupTest.sourceSelectedUpdatesAreRecoveredWhenLaterOuterActionFails: a check failing after
     * an update in the same block restores that update, and the declared mode ends with the block.
     */
    @Test
    public void aLaterCheckFailureRestoresTheEarlierUpdate() {
        JdbcDataSource ds = dataSource();
        int[] value = {1};
        assertThrows(IllegalStateException.class, () -> EmittedBlock.run(new Object[0], () -> LocalTx.begin(ds), null, tx -> {
            int before = value[0];
            tx.onRollback(() -> value[0] = before);
            value[0] = 2;
            throw new IllegalStateException("later source check");
        }));
        assertEquals(1, value[0]);
        assertNull(com.servpp.service.transaction.DeclaredTransactionContext.currentMode());
    }
}
