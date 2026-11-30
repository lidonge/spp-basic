package com.servpp.service.transaction;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * The fact ledger of a QService store: values come from its committed read (read-your-writes after a
 * settled command) and a position is opened by an idempotent provisioning. The application needs no
 * provisioning code of its own: the repository opens the position where it creates the owning object.
 */
public final class QServiceQuantumFactLedger implements QuantumFactLedger {
    private final SettlementQuantumAccessAdapter adapter;

    public QServiceQuantumFactLedger(SettlementQuantumAccessAdapter adapter) {
        this.adapter = Objects.requireNonNull(adapter, "adapter");
        if (!adapter.supportsCommittedReads()) {
            throw new IllegalStateException("QUANTUM_SERVICE_COMMITTED_READ_REQUIRED");
        }
    }

    @Override
    public Optional<BigDecimal> findCurrentValue(String attributeId, String objectId) {
        // A position this transaction just settled is served from the settle reply, without a read.
        Optional<BigDecimal> settled = adapter.settledValue(attributeId, objectId);
        return settled.isPresent() ? settled : adapter.readCommitted(attributeId, objectId);
    }

    @Override
    public void initializeZeroValueIfAbsent(String attributeId, String objectId) {
        adapter.provisionIfAbsent(attributeId, objectId, BigDecimal.ZERO);
    }

    @Override
    public void initializeValueIfAbsent(String attributeId, String objectId, BigDecimal initialValue) {
        adapter.provisionIfAbsent(attributeId, objectId, initialValue);
    }

    @Override
    public void insertInitialValue(String attributeId, String objectId, BigDecimal initialValue) {
        adapter.provisionIfAbsent(attributeId, objectId, initialValue);
    }

    @Override
    public DataSource getDataSource() {
        return null;
    }
}
