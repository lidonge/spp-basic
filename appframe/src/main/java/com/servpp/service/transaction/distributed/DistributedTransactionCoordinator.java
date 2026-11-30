package com.servpp.service.transaction.distributed;

import com.servpp.service.transaction.distributed.TransactionEngineProvider.CommitOutcomeUnknownException;
import com.servpp.service.transaction.distributed.TransactionEngineProvider.GlobalTransaction;

/**
 * The distributed shape: quantum first (the conservation service answers one command), the writes as one AT global
 * transaction, and the SAGA layer between the two. The quantum reversal is passed in; the saga branch supplies the
 * durable, retrying implementation of it. Here it is a plain callback.
 */
public final class DistributedTransactionCoordinator {
    /** What the technical layer achieved when the boundary failed; the cause is the original failure. */
    public enum Recovery { ROLLED_BACK, REVERSED, RECOVERY_REQUIRED }

    public static final class DistributedTransactionFailed extends RuntimeException {
        private final Recovery recovery;
        DistributedTransactionFailed(Recovery recovery, Throwable cause) { super(cause.getMessage(), cause); this.recovery = recovery; }
        public Recovery recovery() { return recovery; }
    }

    /** Called when the saga recovery driver or a human must finish the job. */
    public interface RecoveryRecorder { void required(String businessKey, String reason, Throwable cause); }

    private DistributedTransactionCoordinator() { }

    /** Returns when everything committed; otherwise throws {@link DistributedTransactionFailed} saying what was undone. */
    public static void run(String businessKey, TransactionEngineProvider engine, long timeoutMillis, Runnable settleQuantum,
                           Runnable reverseQuantum, Runnable rows, RecoveryRecorder recovery) {
        settleQuantum.run();                       // a refusal here leaves nothing to undo and is not wrapped
        GlobalTransaction global;
        try { global = engine.beginAt(businessKey, timeoutMillis); }
        catch (RuntimeException failure) { throw reverse(businessKey, reverseQuantum, recovery, failure); }
        try {
            rows.run();
            global.commit();
        } catch (CommitOutcomeUnknownException unknown) {
            // The rows may have committed: reversing the quantum now could break conservation, so stop for recovery.
            recovery.required(businessKey, "AT_COMMIT_OUTCOME_UNKNOWN", unknown);
            throw new DistributedTransactionFailed(Recovery.RECOVERY_REQUIRED, unknown);
        } catch (RuntimeException failure) {
            try { global.rollback(); }
            catch (RuntimeException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
                recovery.required(businessKey, "AT_ROLLBACK_FAILED", rollbackFailure);
                throw new DistributedTransactionFailed(Recovery.RECOVERY_REQUIRED, failure);
            }
            throw reverse(businessKey, reverseQuantum, recovery, failure);
        }
    }

    private static DistributedTransactionFailed reverse(String businessKey, Runnable reverseQuantum, RecoveryRecorder recovery, RuntimeException failure) {
        try { reverseQuantum.run(); }
        catch (RuntimeException reversalFailure) {
            failure.addSuppressed(reversalFailure);
            recovery.required(businessKey, "QUANTUM_REVERSAL_FAILED", reversalFailure);
            return new DistributedTransactionFailed(Recovery.RECOVERY_REQUIRED, failure);
        }
        return new DistributedTransactionFailed(Recovery.REVERSED, failure);
    }
}
