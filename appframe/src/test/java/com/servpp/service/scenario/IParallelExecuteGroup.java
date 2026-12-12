package com.servpp.service.scenario;

/** Test support (NGR S2): a parallel group runs its members through {@code ScenarioTx.concurrently}. */
public interface IParallelExecuteGroup extends IExecuteGroup {
    @Override
    default void execute() {
        IExecutor[] members = getServices();
        Runnable[] runs = new Runnable[members.length];
        for (int i = 0; i < members.length; i++) runs[i] = members[i]::execute;
        com.servpp.service.transaction.ScenarioTx.concurrently(runs);
    }
}
