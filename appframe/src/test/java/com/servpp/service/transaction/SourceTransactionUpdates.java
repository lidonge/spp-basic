package com.servpp.service.transaction;

import com.servpp.service.scenario.IExecutor;
import com.servpp.service.scenario.TestTransactionBlocks;

import java.util.List;

/** Test support (NGR S2): the former runtime entry for updates inside a block, now {@link ScenarioTx#update}. */
public final class SourceTransactionUpdates {
    private SourceTransactionUpdates() { }

    private static void requireTransactional(IExecutor executor) {
        TransactionMode mode = DeclaredTransactionContext.currentMode();
        if (mode != TransactionMode.LOCAL && mode != TransactionMode.XA && mode != TransactionMode.AT && mode != TransactionMode.QUANTUM)
            throw new IllegalStateException("UNSUPPORTED_SOURCE_CONDITIONAL_TRANSACTION_MODE");
        if (!(executor.getService() instanceof TransactionalService))
            throw new IllegalStateException("SOURCE_UPDATE_TRANSACTION_MODE_MISMATCH");
    }

    public static void executeParallel(List<IExecutor> executors) {
        executors.forEach(SourceTransactionUpdates::requireTransactional);
        ScenarioTx.updateParallel(executors.stream().map(TestTransactionBlocks::call).toArray(ScenarioTx.Call[]::new));
    }

    public static void execute(IExecutor executor) {
        requireTransactional(executor);
        ScenarioTx.update(TestTransactionBlocks.call(executor));
    }
}
