package com.servpp.service.transaction;

import java.util.List;

import com.servpp.service.scenario.IExecutor;

/**
 * In-process execution of a SAGA transaction group. Community has no cross-process saga engine (NGR S6): a PHY
 * transaction coordinator is rejected at generation time, so every group runs on the default transaction manager.
 */
public final class SagaTransactionGroupManager {

    private SagaTransactionGroupManager() {
    }

    public static void execute(List<IExecutor> executors) {
        DefaultTransactionManager.getInstance().execute(executors == null ? List.of() : List.copyOf(executors));
    }

    /** Nothing to scan: in-process groups recover in their own boundary. */
    public static SagaRecoveryScanResult recoverPending(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("Saga recovery scan limit must be positive");
        }
        return SagaRecoveryScanResult.empty();
    }
}
