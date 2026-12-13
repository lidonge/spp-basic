package com.servpp.service.transaction;

import java.util.Collection;
import java.util.Optional;

import com.servpp.service.Service;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.scenario.IExecutor;

/**
 * Old facade of the quantum store (NGR LocalTx). The store and the active-context lookups live in
 * {@link QuantumStores}; this class only forwards to it for the callers outside spp-basic that still name it
 * (spp-distributed, demos), and keeps {@link #execute(Collection)} for hand-written callers of the old executor API.
 * Deleted with ScenarioTx.
 */
public class DefaultTransactionManager {
    private static final DefaultTransactionManager INSTANCE = new DefaultTransactionManager(QuantumStores.process());

    private final QuantumStores stores;

    public DefaultTransactionManager() { this(new QuantumStores()); }

    private DefaultTransactionManager(QuantumStores stores) { this.stores = stores; }

    public static DefaultTransactionManager getInstance() { return INSTANCE; }

    /** The quantum store this facade forwards to. */
    public QuantumStores stores() { return stores; }

    public void onRollback(java.util.function.Consumer<Throwable> undo) { QuantumStores.onRollback(undo); }

    public static TransactionContext getLastContext() { return QuantumStores.lastContext(); }

    public static void clearLastContext() { QuantumStores.clearLastContext(); }

    public QuantumJournalStore getQuantumJournalStore() { return stores.getQuantumJournalStore(); }

    public void setQuantumJournalStore(QuantumJournalStore quantumJournalStore) { stores.setQuantumJournalStore(quantumJournalStore); }

    public void setQuantumStores(QuantumJournalStore journalStore, QuantumAccessAdapter accessAdapter) {
        stores.setQuantumStores(journalStore, accessAdapter);
    }

    public QuantumAccessAdapter getQuantumAccessAdapter() { return stores.getQuantumAccessAdapter(); }

    public void setQuantumAccessAdapter(QuantumAccessAdapter quantumAccessAdapter) { stores.setQuantumAccessAdapter(quantumAccessAdapter); }

    public Optional<String> committedQuantumBoundaryPayload() { return QuantumBoundaries.committedPayload(); }

    public void reverseCommittedQuantumBoundary(String payload) { reverseCommittedQuantumBoundary(payload, null); }

    public void reverseCommittedQuantumBoundary(String payload, TransactionContext original) {
        QuantumBoundaries.reverseCommitted(stores, payload, original);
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
        QuantumStores.with(stores, () -> ScenarioTx.execute(parallelUpdates, scopes.toArray(Service[]::new), calls));
    }

    public void executeIndependently(Runnable action) { QuantumStores.executeIndependently(action); }

    public boolean isExecutingTransaction() { return QuantumStores.isExecutingTransaction(); }
}
