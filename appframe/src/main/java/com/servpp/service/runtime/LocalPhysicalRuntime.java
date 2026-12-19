package com.servpp.service.runtime;

import java.util.Objects;

import javax.sql.DataSource;

import com.servpp.service.idempotency.BusinessIdempotencyManager;
import com.servpp.service.idempotency.JdbcBusinessIdempotencyStore;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.JdbcSagaLogStore;
import com.servpp.service.transaction.QuantumAccessAdapter;
import com.servpp.service.transaction.SettlementQuantumAccessAdapter;
import com.servpp.service.transaction.SagaLogManager;

public class LocalPhysicalRuntime {
    private JdbcQuantumJournalStore quantumJournalStore;
    private QuantumAccessAdapter quantumAccessAdapter;
    private JdbcBusinessIdempotencyStore idempotencyStore;
    private JdbcSagaLogStore sagaLogStore;

    public LocalPhysicalRuntime(JdbcQuantumJournalStore quantumJournalStore,
                                JdbcBusinessIdempotencyStore idempotencyStore,
                                JdbcSagaLogStore sagaLogStore) {
        this.quantumJournalStore = quantumJournalStore;
        this.quantumAccessAdapter = SettlementQuantumAccessAdapter.journal(quantumJournalStore);
        this.idempotencyStore = idempotencyStore;
        this.sagaLogStore = sagaLogStore;
    }

    public static LocalPhysicalRuntime jdbc(DataSource dataSource) {
        return new LocalPhysicalRuntime(
                new JdbcQuantumJournalStore(dataSource),
                new JdbcBusinessIdempotencyStore(dataSource),
                new JdbcSagaLogStore(dataSource));
    }

    private com.servpp.service.idempotency.RequestIdempotencyStore requestStore;
    public void setRequestStore(com.servpp.service.idempotency.RequestIdempotencyStore store) {
        requestStore = store; BusinessIdempotencyManager.setRequestStore(store);
    }
    public void install() {
        com.servpp.service.ngr.QuantumStores.process().setQuantumStores(quantumJournalStore, quantumAccessAdapter);
        BusinessIdempotencyManager.setStore(idempotencyStore);
        BusinessIdempotencyManager.setRequestStore(requestStore);
        SagaLogManager.setStore(sagaLogStore);
    }

    public void clear() {
        install();
        BusinessIdempotencyManager.clear();
        com.servpp.service.ngr.QuantumStores.clearLastContext();
        quantumJournalStore.clear();
        sagaLogStore.clear();
    }

    public JdbcQuantumJournalStore getQuantumJournalStore() {
        return quantumJournalStore;
    }

    public void setQuantumJournalStore(JdbcQuantumJournalStore quantumJournalStore) {
        this.quantumJournalStore = quantumJournalStore;
        this.quantumAccessAdapter = SettlementQuantumAccessAdapter.journal(quantumJournalStore);
        com.servpp.service.ngr.QuantumStores.process().setQuantumJournalStore(quantumJournalStore);
    }

    public QuantumAccessAdapter getQuantumAccessAdapter() {
        return quantumAccessAdapter;
    }

    public void setQuantumAccessAdapter(QuantumAccessAdapter quantumAccessAdapter) {
        if (quantumAccessAdapter instanceof com.servpp.service.transaction.QuantumStageStore store) {
            try { store.recover(quantumJournalStore); }
            catch (RuntimeException | Error failure) {
                try { store.close(); } catch (RuntimeException close) { failure.addSuppressed(close); }
                throw failure;
            }
        }
        this.quantumAccessAdapter = Objects.requireNonNull(quantumAccessAdapter, "quantumAccessAdapter");
        com.servpp.service.ngr.QuantumStores.process().setQuantumAccessAdapter(quantumAccessAdapter);
    }

    public JdbcBusinessIdempotencyStore getIdempotencyStore() {
        return idempotencyStore;
    }

    public void setIdempotencyStore(JdbcBusinessIdempotencyStore idempotencyStore) {
        this.idempotencyStore = idempotencyStore;
        BusinessIdempotencyManager.setStore(idempotencyStore);
        BusinessIdempotencyManager.setRequestStore(requestStore);
    }

    public JdbcSagaLogStore getSagaLogStore() {
        return sagaLogStore;
    }

    public void setSagaLogStore(JdbcSagaLogStore sagaLogStore) {
        this.sagaLogStore = sagaLogStore;
        SagaLogManager.setStore(sagaLogStore);
    }








}
