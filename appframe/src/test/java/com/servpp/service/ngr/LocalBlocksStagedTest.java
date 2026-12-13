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
}
