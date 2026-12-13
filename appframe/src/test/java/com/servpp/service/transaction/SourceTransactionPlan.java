package com.servpp.service.transaction;

import com.servpp.service.scenario.ITransactionGroup;
import com.servpp.service.scenario.TestTransactionBlocks;

/** Test support (NGR S2): the former source plan entry, now the generated-block runtime. */
public final class SourceTransactionPlan {
    private SourceTransactionPlan() { }

    static boolean isActive() { return com.servpp.service.ngr.LocalBlocks.planActive(); }

    public static void execute(ITransactionGroup boundary) { TestTransactionBlocks.executePlan(boundary); }
}
