package com.servpp.service.ngr;

import com.servpp.service.transaction.InMemoryQuantumJournalStore;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.QuantumAccessAdapter;
import com.servpp.service.transaction.QuantumJournalStore;
import com.servpp.service.transaction.ScenarioTx;
import com.servpp.service.transaction.SettlementQuantumAccessAdapter;
import com.servpp.service.transaction.TransactionContext;
import com.servpp.service.transaction.TransactionMode;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The quantum store of the process (NGR LocalTx): the journal store and the access adapter that settles it. Centralized
 * mode has ONE quantum store for all domains, so there is one process holder ({@link #process()}); a hand-written
 * caller may run work against its own pair ({@link #with}). The static lookups answer, for the quantum code, which
 * context the running LocalTx block (or, until it is deleted, the open ScenarioTx block) books into.
 */
public final class QuantumStores {
    private static final QuantumStores PROCESS = new QuantumStores();
    private static final ThreadLocal<QuantumStores> BOUND = new ThreadLocal<>();

    private volatile QuantumJournalStore journalStore = new InMemoryQuantumJournalStore();
    private volatile QuantumAccessAdapter accessAdapter = SettlementQuantumAccessAdapter.journal(journalStore);

    /** The process quantum store. */
    public static QuantumStores process() { return PROCESS; }

    /** The quantum store of this thread: the process one unless a hand-written caller bound its own. */
    public static QuantumStores current() {
        QuantumStores bound = BOUND.get();
        return bound == null ? PROCESS : bound;
    }

    /** Runs {@code action} with {@code stores} as this thread's quantum store. */
    public static void with(QuantumStores stores, Runnable action) {
        QuantumStores previous = BOUND.get();
        if (stores == PROCESS) BOUND.remove(); else BOUND.set(stores);
        try { action.run(); }
        finally { if (previous == null) BOUND.remove(); else BOUND.set(previous); }
    }

    public QuantumJournalStore getQuantumJournalStore() { return journalStore; }

    public QuantumAccessAdapter getQuantumAccessAdapter() { return accessAdapter; }

    public void setQuantumJournalStore(QuantumJournalStore journalStore) {
        this.journalStore = Objects.requireNonNull(journalStore, "quantumJournalStore");
        this.accessAdapter = SettlementQuantumAccessAdapter.journal(this.journalStore);
    }

    public void setQuantumAccessAdapter(QuantumAccessAdapter accessAdapter) {
        this.accessAdapter = Objects.requireNonNull(accessAdapter, "quantumAccessAdapter");
    }

    /**
     * Installs the journal store and the quantum access adapter together. Re-installing the same pair is a no-op, so
     * a runtime that re-installs on every call never exposes the journal adapter in between: with a store settled
     * elsewhere (QService, TCC) a concurrent caller would otherwise settle in the local journal.
     */
    public synchronized void setQuantumStores(QuantumJournalStore journalStore, QuantumAccessAdapter accessAdapter) {
        Objects.requireNonNull(journalStore, "quantumJournalStore");
        Objects.requireNonNull(accessAdapter, "quantumAccessAdapter");
        if (this.journalStore == journalStore && this.accessAdapter == accessAdapter) return;
        // Adapter first: a reader never pairs the new journal with the journal adapter of an extension store.
        this.accessAdapter = accessAdapter;
        this.journalStore = journalStore;
    }

    // ------------------------------------------------------------------------------------------- active context

    /** The context the running block books quantum into: the open quantum frame's, else the open ScenarioTx block's. */
    public static TransactionContext activeContext() {
        TransactionContext frame = LocalBlocks.activeQuantumContext();
        if (frame != null) return frame;
        ScenarioTx tx = ScenarioTx.current();
        return tx == null ? null : tx.context();
    }

    /** The context of the last block opened on this thread (quantum results, settled balances, saga trace). */
    public static TransactionContext lastContext() { return LocalBlocks.lastContext(); }

    public static void clearLastContext() { LocalBlocks.clearLastContext(); }

    /** Undo the running service registers for a rollback of the open block. */
    public static void onRollback(Consumer<Throwable> undo) { LocalBlocks.onRollback(undo); }

    /** Independently committed work: it joins neither the open quantum frame nor the open block nor their undo. */
    public static void executeIndependently(Runnable action) { LocalBlocks.independently(action); }

    /** Whether a transaction block (a quantum frame or a ScenarioTx block) is open on this thread. */
    public static boolean isExecutingTransaction() {
        return LocalBlocks.activeQuantumContext() != null || ScenarioTx.current() != null;
    }

    /**
     * The value the open LOCAL block has booked but not yet settled for one position of {@code store}'s value table,
     * if the block's journal is that table.
     */
    public static Optional<BigDecimal> pendingLocalQuantumValue(JdbcQuantumJournalStore store, String attributeId,
                                                                String objectId) {
        TransactionContext context = LocalBlocks.activeQuantumContext();
        ScenarioTx active = ScenarioTx.current();
        if (context == null && active != null && active.mode() == TransactionMode.LOCAL) context = active.context();
        if (context == null
                || !(context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore owner)
                || owner.getDataSource() != store.getDataSource() || !owner.getValueTable().equals(store.getValueTable()))
            return Optional.empty();
        return QuantumCall.pendingValue(context, attributeId, objectId);
    }
}
