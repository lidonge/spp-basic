package com.servpp.service.scenario;

import com.servpp.service.transaction.TransactionMode;

/**
 * Test support (NGR S2): the old hand-written transaction group. Generated scenarios now emit explicit blocks whose
 * plan TxEmit computes; {@link TestTransactionBlocks} computes the same plan from the executors at run time so the
 * runtime tests keep exercising ScenarioTx / ScenarioStages with hand-made executors.
 */
public interface ITransactionGroup extends IExecuteGroup {
    default TransactionMode getDeclaredTransactionMode() { return null; }

    default com.servpp.service.transaction.TransactionPropagation getPropagation() {
        return com.servpp.service.transaction.TransactionPropagation.REQUIRED;
    }

    default boolean parallelOrdinaryUpdates() { return false; }

    default boolean usesSourceTransactionPlan() { return false; }

    @Override
    default void execute() { TestTransactionBlocks.execute(this); }
}
