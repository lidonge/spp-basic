package com.servpp.service.transaction;

import java.util.List;

import com.servpp.service.scenario.IExecutor;

@FunctionalInterface
public interface SagaTransactionGroupCoordinator {
    void execute(SagaExecutionScope scope, List<IExecutor> executors);

    default void executeSourceStages(SagaExecutionScope scope, List<SourceSagaStage> stages) {
        throw new IllegalStateException("SOURCE_SAGA_COORDINATOR_UNSUPPORTED");
    }

    /**
     * Whether the engine needs a persistent business key per boundary occurrence (derived from the global serial
     * number). An engine that issues its own transaction ids (DTM) does not.
     */
    default boolean requiresBusinessKey() { return true; }

    default SagaRecoveryScanResult recoverPending(int limit) {
        return SagaRecoveryScanResult.empty();
    }
}
