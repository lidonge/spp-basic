package com.servpp.service.transaction;

import com.servpp.service.scenario.IExecutor;
import java.util.List;

/** A source-planned stage already owns its resource transaction and preparation barriers. */
public interface SourceSagaStage extends IExecutor {
    TransactionMode getStageMode();
    List<IExecutor> getStageCalls();
    default boolean isIndependentBoundary() { return false; }
    default String getCommittedQuantumBoundary() { return ""; }

    /** True when the stage only calls external atomics marked irreversible: no technical layer ever undoes it. */
    default boolean isIrreversible() { return false; }

    /**
     * Technical compensation of this stage after it committed, from the evidence the live stage retained.
     * An engine that owns recovery calls this; a stage that is irreversible or independent does nothing.
     */
    default void compensate() { throw new IllegalStateException("SOURCE_SAGA_STAGE_COMPENSATION_UNSUPPORTED"); }

    /**
     * Durable, self-contained evidence of the committed stage (quantum boundary payload and compensation calls),
     * empty before the stage committed. A coordinator persists it so another process can compensate after a crash.
     */
    default String compensationEvidence() { return ""; }

    /** Compensates a committed stage from persisted {@link #compensationEvidence()} in a process that never ran it. */
    static void compensateFromEvidence(String evidence) {
        // Community generates no staged source plans (NGR S2): there is no evidence of such a stage to compensate.
        throw new IllegalStateException("SOURCE_SAGA_STAGES_UNSUPPORTED");
    }
}
