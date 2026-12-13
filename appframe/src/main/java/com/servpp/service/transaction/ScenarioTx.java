package com.servpp.service.transaction;

/**
 * The generic transaction engine that was here is deleted (NGR, owner 12-12: all transaction logic is generated from
 * S++). Only this holder name remains, without behaviour: spp-distributed's SettleReplyBalancesTest (pinned 082cc660)
 * reaches the last-context holder by reflection on {@code LAST_CONTEXT}. NGR step (e) points it at
 * {@link com.servpp.service.ngr.LocalBlocks#lastContextHolder()}; then this class is deleted.
 */
@Deprecated(forRemoval = true)
public final class ScenarioTx {
    @SuppressWarnings("unused")
    private static final ThreadLocal<TransactionContext> LAST_CONTEXT = com.servpp.service.ngr.LocalBlocks.lastContextHolder();

    private ScenarioTx() { }
}
