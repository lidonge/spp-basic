package com.servpp.service.transaction;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Objects;
import java.util.Optional;

import com.servpp.service.Service;
import com.servpp.service.scenario.IExecutor;

/**
 * Holder of the quantum journal store and access adapter of the process (NGR S2). Generated scenarios no longer go
 * through a transaction manager: each S++ transaction block is emitted as an explicit {@link ScenarioTx} block whose
 * plan the generator fixed. What remains here is store selection, the open block's context for the quantum code, and
 * {@link #execute(Collection)} for hand-written callers of the old executor API (removed with them, S7/S8).
 */
public class DefaultTransactionManager {
    private static final DefaultTransactionManager INSTANCE = new DefaultTransactionManager();

    private volatile QuantumJournalStore quantumJournalStore = new InMemoryQuantumJournalStore();
    private volatile QuantumAccessAdapter quantumAccessAdapter = SettlementQuantumAccessAdapter.journal(quantumJournalStore);

    public static DefaultTransactionManager getInstance() {
        return INSTANCE;
    }

    TransactionContext activeContext() {
        TransactionContext frame = com.servpp.service.ngr.LocalBlocks.activeQuantumContext();
        if (frame != null) return frame;
        ScenarioTx tx = ScenarioTx.current();
        return tx == null ? null : tx.context();
    }

    /** Undo the running service registers for a rollback of the open block. */
    public void onRollback(java.util.function.Consumer<Throwable> undo) {
        com.servpp.service.ngr.LocalBlocks.onRollback(undo);
    }

    public static TransactionContext getLastContext() {
        return ScenarioTx.lastContext();
    }

    public static void clearLastContext() {
        ScenarioTx.clearLastContext();
    }

    public QuantumJournalStore getQuantumJournalStore() {
        return quantumJournalStore;
    }

    public void setQuantumJournalStore(QuantumJournalStore quantumJournalStore) {
        this.quantumJournalStore = Objects.requireNonNull(quantumJournalStore, "quantumJournalStore");
        this.quantumAccessAdapter = SettlementQuantumAccessAdapter.journal(this.quantumJournalStore);
    }

    /**
     * Installs the journal store and the quantum access adapter together. Re-installing the same pair is a no-op, so
     * a runtime that re-installs on every call never exposes the journal adapter in between: with a store settled
     * elsewhere (QService, TCC) a concurrent caller would otherwise settle in the local journal.
     */
    public synchronized void setQuantumStores(QuantumJournalStore journalStore, QuantumAccessAdapter accessAdapter) {
        Objects.requireNonNull(journalStore, "quantumJournalStore");
        Objects.requireNonNull(accessAdapter, "quantumAccessAdapter");
        if (quantumJournalStore == journalStore && quantumAccessAdapter == accessAdapter) return;
        // Adapter first: a reader never pairs the new journal with the journal adapter of an extension store.
        quantumAccessAdapter = accessAdapter;
        quantumJournalStore = journalStore;
    }

    public QuantumAccessAdapter getQuantumAccessAdapter() {
        return quantumAccessAdapter;
    }

    public void setQuantumAccessAdapter(QuantumAccessAdapter quantumAccessAdapter) {
        this.quantumAccessAdapter = Objects.requireNonNull(quantumAccessAdapter, "quantumAccessAdapter");
    }

    public Optional<String> committedQuantumBoundaryPayload() {
        return QuantumBoundaryPayloadCodec.encode(ScenarioTx.lastContext());
    }

    public void reverseCommittedQuantumBoundary(String payload) { reverseCommittedQuantumBoundary(payload, null); }

    public void reverseCommittedQuantumBoundary(String payload, TransactionContext original) {
        QuantumBoundaryPayloadCodec.DecodedBoundary decoded =
                QuantumBoundaryPayloadCodec.decode(payload, quantumJournalStore);
        quantumAccessAdapter.executeInAccessScope(
                () -> quantumAccessAdapter.reverse(decoded.context(), decoded.boundary()));
        if (original != null) QuantumParticipantResults.refill(original,
                quantumJournalStore.findByTransactionId(decoded.context().getId()));
    }

    /** Hand-written callers of the old executor API: each executor becomes one call of {@link ScenarioTx#execute}. */
    public void execute(Collection<IExecutor> executors) { execute(executors, false); }

    public void execute(Collection<IExecutor> executors, boolean parallelUpdates) {
        var calls = new ScenarioTx.Call[executors.size()];
        var scopes = new java.util.ArrayList<Service>();
        int index = 0;
        for (IExecutor executor : executors) {
            calls[index++] = ScenarioTx.Call.of(executor.getService(), executor.getArguments(), executor.getQuantumBounds(),
                    executor.getRoleArguments(), executor.isPreparedOrdinaryUpdate(), executor.isQuantumUpdate(),
                    executor.getTransactionModeHint(), executor::prepareForParallelExecution, executor::execute);
            scopes.addAll(executor.getRepositoryScopeServices());
        }
        ScenarioTx.withManager(this, () -> ScenarioTx.execute(parallelUpdates, scopes.toArray(Service[]::new), calls));
    }

    /** Suspend undo enlistment: independently committed work must not join outer undo. */
    public void executeIndependently(Runnable action) {
        com.servpp.service.ngr.LocalBlocks.independently(action);
    }

    public boolean isExecutingTransaction() {
        return ScenarioTx.current() != null || com.servpp.service.ngr.LocalBlocks.activeQuantumContext() != null;
    }

    Optional<BigDecimal> pendingLocalQuantumValue(JdbcQuantumJournalStore store, String attributeId, String objectId) {
        TransactionContext activeContext = com.servpp.service.ngr.LocalBlocks.activeQuantumContext();
        ScenarioTx active = ScenarioTx.current();
        if (activeContext == null && active != null && active.mode() == TransactionMode.LOCAL) activeContext = active.context();
        if (activeContext == null
                || !(activeContext.getQuantumJournalStore() instanceof JdbcQuantumJournalStore owner)
                || owner.getDataSource() != store.getDataSource() || !owner.getValueTable().equals(store.getValueTable()))
            return Optional.empty();
        return com.servpp.service.ngr.QuantumCall.pendingValue(activeContext, attributeId, objectId);
    }
}
