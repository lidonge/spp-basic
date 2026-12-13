package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.service.Service;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionOutcomes;
import com.servpp.service.transaction.TransactionPropagation;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * NGR LocalTx b2: {@link LocalBlocks#staged}, the generated form of a source block of several local modes. Stages run
 * in order, each committing on its own under its declared mode; a failure before anything committed is a clean
 * rollback; a committed local stage cannot be compensated in Community (unknown outcome, compensation required).
 */
public class LocalBlocksStagedTest {
    private static final Service SAVE = new Service() {
        public Object execute(Object... role) { return null; }
        public String getName() { return "save"; }
    };

    @Test
    public void stagesRunInOrderUnderTheirOwnMode() {
        List<String> events = new ArrayList<>();
        LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0],
                new LocalBlocks.Stage(TransactionMode.QUANTUM, new Service[0], () -> events.add("1 " + DeclaredTransactionContext.currentMode())),
                new LocalBlocks.Stage(TransactionMode.AT, new Service[]{SAVE}, () -> events.add("2 " + DeclaredTransactionContext.currentMode())));
        assertEquals(List.of("1 QUANTUM", "2 AT"), events);
    }

    @Test
    public void failureOfTheFirstStageIsACleanRollback() {
        List<String> events = new ArrayList<>();
        var failure = assertThrows(IllegalStateException.class, () -> LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0],
                new LocalBlocks.Stage(TransactionMode.AT, new Service[]{SAVE}, () -> { throw new IllegalStateException("FIRST"); }),
                new LocalBlocks.Stage(TransactionMode.XA, new Service[]{SAVE}, () -> events.add("second"))));
        assertEquals("FIRST", failure.getMessage());
        assertTrue(events.isEmpty());
        assertSame(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void aCommittedLocalStageCannotBeCompensatedInCommunity() {
        var failure = assertThrows(IllegalStateException.class, () -> LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0],
                new LocalBlocks.Stage(TransactionMode.AT, new Service[]{SAVE}, () -> { }),
                new LocalBlocks.Stage(TransactionMode.XA, new Service[]{SAVE}, () -> { throw new IllegalStateException("SECOND"); })));
        assertEquals("SECOND", failure.getMessage());
        assertEquals(1, failure.getSuppressed().length);
        assertTrue(failure.getSuppressed()[0].getMessage().startsWith("COMMITTED_STAGE_COMPENSATION_REQUIRED: save"));
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void nestedStagedBlocksAreRefused() {
        var failure = assertThrows(IllegalStateException.class, () -> LocalBlocks.staged(TransactionPropagation.NESTED, new Object[0],
                new LocalBlocks.Stage(TransactionMode.AT, new Service[]{SAVE}, () -> { })));
        assertEquals("TRANSACTION_PLAN_NESTED_UNSUPPORTED", failure.getMessage());
    }

    @Test
    public void tccBlocksFailClearlyInCommunity() {
        // The generator refuses TCC in Community (DistEmit.communityDiagnostics); code generated without that check throws.
        var failure = LocalBlocks.enterpriseOnly(TransactionMode.TCC);
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("TRANSACTION_MODE_REQUIRES_ENTERPRISE: TCC"));
    }
    @Test
    public void sagaStagesCommitOnTheirOwnAndACommittedOneNeedsCompensation() {
        // The generated form of a SAGA block (ngr-b4): one stage per resource, each a LocalTx block of SAGA mode.
        List<String> events = new ArrayList<>();
        var failure = assertThrows(IllegalStateException.class, () -> LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0],
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE}, () -> events.add("1 " + DeclaredTransactionContext.currentMode())),
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE}, () -> { throw new IllegalStateException("SECOND"); })));
        assertEquals(List.of("1 SAGA"), events);
        assertEquals("SECOND", failure.getMessage());
        assertTrue(failure.getSuppressed()[0].getMessage().startsWith("COMMITTED_STAGE_COMPENSATION_REQUIRED: save"));
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
    }

    // Ported from the old engine's SAGA tests (DeclaredTransactionGroupTest, SourceTransactionPropagationTest).

    private static javax.sql.DataSource facts() throws java.sql.SQLException {
        var dataSource = new org.h2.jdbcx.JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:saga-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        try (var connection = dataSource.getConnection()) { connection.createStatement().execute("create table facts(id int primary key)"); }
        return dataSource;
    }

    private static List<Integer> ids(javax.sql.DataSource dataSource) throws java.sql.SQLException {
        List<Integer> result = new ArrayList<>();
        try (var connection = dataSource.getConnection(); var rows = connection.createStatement().executeQuery("select id from facts order by id")) {
            while (rows.next()) result.add(rows.getInt(1));
        }
        return result;
    }

    /** The emitted body of a SAGA stage: its own LocalTx on the updates' data source; each update inserts a row. */
    private static Runnable stage(javax.sql.DataSource dataSource, List<java.sql.Connection> connections, int... ids) {
        return () -> {
            try (LocalTx tx = LocalTx.begin(dataSource)) {
                try {
                    for (int id : ids) {
                        assertEquals(TransactionMode.SAGA, DeclaredTransactionContext.currentMode());
                        connections.add(tx.connection());
                        tx.connection().createStatement().execute("insert into facts values(" + id + ")");
                    }
                    com.servpp.service.transaction.SourceTransactionBoundary.assertCommittable();
                    tx.commit();
                } catch (java.sql.SQLException | RuntimeException | Error failure) { tx.fail(failure); throw failure; }
            } catch (java.sql.SQLException sql) { throw new IllegalStateException(sql); }
        };
    }

    @Test
    public void sagaUpdatesOnOneResourceCommitTogetherInTheirStage() throws Exception {
        // was SourceTransactionPropagationTest.pureSagaPlanCommitsPreparedLocalNodesTogether
        var dataSource = facts();
        List<java.sql.Connection> connections = new ArrayList<>();
        LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0],
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE}, stage(dataSource, connections, 1, 2)));
        assertEquals(List.of(1, 2), ids(dataSource));
        assertEquals(2, connections.size());
        assertSame(connections.get(0), connections.get(1));
    }

    @Test
    public void aCommittedSagaStageIsNotRolledBackByALaterFailure() throws Exception {
        // was DeclaredTransactionGroupTest.sagaLocalCommitIsNotTechnicallyRolledBackByAnOuterFailure
        var dataSource = facts();
        var failure = assertThrows(IllegalStateException.class, () -> LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0],
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE}, stage(dataSource, new ArrayList<>(), 1)),
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE}, () -> { throw new IllegalStateException("later Saga node"); })));
        assertEquals("later Saga node", failure.getMessage());
        assertEquals("the committed stage stays committed", List.of(1), ids(dataSource));
        assertTrue(failure.getSuppressed()[0].getMessage().startsWith("COMMITTED_STAGE_COMPENSATION_REQUIRED"));
    }

    @Test
    public void sagaStagesOpenNoQuantumAccessScope() throws Exception {
        // was DeclaredTransactionGroupTest.sagaDoesNotWrapLocalNodesInOneQuantumAccessScope
        var stores = new QuantumStores();
        List<TransactionMode> scopes = new ArrayList<>();
        stores.setQuantumAccessAdapter(new com.servpp.service.transaction.QuantumAccessAdapter() {
            public void executeInAccessScope(Runnable action) { scopes.add(DeclaredTransactionContext.currentMode()); action.run(); }
            public void commit(com.servpp.service.transaction.TransactionContext context, com.servpp.service.transaction.QuantumEntanglementBoundary boundary) { }
        });
        var dataSource = facts();
        QuantumStores.with(stores, () -> LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0],
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE}, stage(dataSource, new ArrayList<>(), 1)),
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE}, stage(dataSource, new ArrayList<>(), 2))));
        assertEquals(List.of(), scopes);
        assertEquals(List.of(1, 2), ids(dataSource));
        assertEquals(null, DeclaredTransactionContext.currentMode());
    }
}
