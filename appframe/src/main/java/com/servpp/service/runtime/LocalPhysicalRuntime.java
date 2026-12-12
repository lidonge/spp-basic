package com.servpp.service.runtime;

import java.util.Objects;

import javax.sql.DataSource;

import com.servpp.service.idempotency.BusinessIdempotencyManager;
import com.servpp.service.idempotency.JdbcBusinessIdempotencyStore;
import com.servpp.service.transaction.DefaultTransactionManager;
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
        DefaultTransactionManager.getInstance().setQuantumStores(quantumJournalStore, quantumAccessAdapter);
        BusinessIdempotencyManager.setStore(idempotencyStore);
        BusinessIdempotencyManager.setRequestStore(requestStore);
        SagaLogManager.setStore(sagaLogStore);
    }

    public void clear() {
        install();
        BusinessIdempotencyManager.clear();
        DefaultTransactionManager.clearLastContext();
        quantumJournalStore.clear();
        sagaLogStore.clear();
    }

    public JdbcQuantumJournalStore getQuantumJournalStore() {
        return quantumJournalStore;
    }

    public void setQuantumJournalStore(JdbcQuantumJournalStore quantumJournalStore) {
        this.quantumJournalStore = quantumJournalStore;
        this.quantumAccessAdapter = SettlementQuantumAccessAdapter.journal(quantumJournalStore);
        DefaultTransactionManager.getInstance().setQuantumJournalStore(quantumJournalStore);
    }

    public QuantumAccessAdapter getQuantumAccessAdapter() {
        return quantumAccessAdapter;
    }

    public void setQuantumAccessAdapter(QuantumAccessAdapter quantumAccessAdapter) {
        this.quantumAccessAdapter = Objects.requireNonNull(quantumAccessAdapter, "quantumAccessAdapter");
        DefaultTransactionManager.getInstance().setQuantumAccessAdapter(quantumAccessAdapter);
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
