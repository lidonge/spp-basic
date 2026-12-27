package com.servpp.generated.shelves;

import static org.junit.jupiter.api.Assertions.*;

import com.servpp.generated.BusinessException;
import com.servpp.generated.SourceTransactions;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionSystemException;

class SettlementOutcomeSpringTest {
    @Test void aLocalRollbackCannotResolveAnUncertainSettlement() {
        check("ROLLED_BACK", new TransactionSystemException("unconfirmed settlement"), "UNKNOWN");
    }

    @Test void aRejectionAfterCommitCannotBecomeAnOrdinaryBusinessReply() {
        check("COMMITTED", new BusinessException("LIMIT_EXCEEDED"), "COMMITTED");
    }

    private void check(String localOutcome, RuntimeException failure, String expected) {
        var service = new ApplyOrNoteService(new SourceTransactions() {
            @Override public void withOutcome(Consumer<String> record, Runnable block) {
                record.accept(localOutcome);
                throw failure;
            }
        }, null);
        var batch = new Batch();
        assertThrows(TransactionSystemException.class, () -> service.applyOrNote(batch, new Line(), new Account()));
        var result = batch.getResultInfo();
        assertFalse(result.getHandled());
        assertEquals(expected, result.getFailure().getTransactionOutcome());
        assertEquals("RECOVERY_REQUIRED", result.getFailure().getRecoveryStatus());
    }
}
