package com.servpp.service.transaction;

import java.util.Collection;
import java.util.Optional;

import com.servpp.service.Service;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.scenario.IExecutor;

/**
 * Old facade of the quantum store (NGR LocalTx). The store and the active-context lookups live in
 * {@link QuantumStores}. Nothing in spp-basic uses this class any more: it stays only for spp-distributed (main:
 * DomainServiceProtocol, DtmSagaTransactionGroupCoordinator; tests) until NGR step (e) moves those callers to
 * QuantumStores / generated LocalTx code, then it is deleted.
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

    /**
     * spp-distributed's hand-written executor calls (until step (e)): each executor is one single call on a LocalTx
     * ({@link com.servpp.service.ngr.LocalBlocks#single}), in order, joining the open declared transaction or quantum
     * frame. There is no generic engine behind it any more (no participant protocol, no batching).
     */
    public void execute(Collection<IExecutor> executors) { execute(executors, false); }

    public void execute(Collection<IExecutor> executors, boolean parallelUpdates) {
        QuantumStores.with(stores, () -> {
            for (IExecutor executor : executors) {
                Service service = executor.getService();
                if (service == null) executor.execute();
                else com.servpp.service.ngr.LocalBlocks.single(service, executor.getArguments(), executor.getQuantumBounds(),
                        executor.isQuantumUpdate(), executor::execute);
            }
        });
    }

    public void executeIndependently(Runnable action) { QuantumStores.executeIndependently(action); }

    public boolean isExecutingTransaction() { return QuantumStores.isExecutingTransaction(); }
}
