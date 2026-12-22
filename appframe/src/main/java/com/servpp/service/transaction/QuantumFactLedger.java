package com.servpp.service.transaction;

import java.math.BigDecimal;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Where the application reads and opens the committed value of a quantum fact: the local journal store, or
 * a quantum service. Reads never take part in the settlement path's locks.
 */
public interface QuantumFactLedger {
    /** The committed value of one quantum, or empty when it was never opened. */
    Optional<BigDecimal> findCurrentValue(String attributeId, String objectId);

    /**
     * The committed values of several quantums of one object (absent ones are missing from the map): the same values
     * as {@link #findCurrentValue} per attribute; a ledger may read them together.
     */
    default java.util.Map<String, BigDecimal> findCurrentValues(java.util.List<String> attributeIds, String objectId) {
        java.util.Map<String, BigDecimal> values = new java.util.HashMap<>();
        for (String attributeId : attributeIds) findCurrentValue(attributeId, objectId).ifPresent(value -> values.put(attributeId, value));
        return values;
    }

    /** Opens a quantum at zero when absent; never overwrites a traded value. */
    void initializeZeroValueIfAbsent(String attributeId, String objectId);

    /** Opens a quantum at its initial value when absent. */
    void initializeValueIfAbsent(String attributeId, String objectId, BigDecimal initialValue);

    /** Opens a quantum at its initial value. */
    void insertInitialValue(String attributeId, String objectId, BigDecimal initialValue);

    /**
     * Gives a native test fixture its quantum value, using only the ledger operations above. Open when absent, no
     * effect when the committed value is already equal, {@code QUANTUM_FIXTURE_REPLACEMENT_UNSUPPORTED} when it
     * differs: a quantum service can only move value by transfers, so a fixture never rewrites a committed value.
     * Only a test fixture context may conjure a value this way. Every ledger inherits this unless it overrides it,
     * including the distributed TCC ledger ({@code TccQuantumFactLedger}), which therefore opens fixture quantums
     * instead of failing.
     */
    default void replaceFixtureValue(String attributeId, String objectId, BigDecimal value) {
        if (!com.servpp.service.runtime.TestFixtureContext.isActive())
            throw new IllegalStateException("TEST_FIXTURE_CONTEXT_REQUIRED");
        Optional<BigDecimal> existing = findCurrentValue(attributeId, objectId);
        if (existing.isEmpty()) initializeValueIfAbsent(attributeId, objectId, value);
        else if (existing.get().compareTo(value) != 0)
            throw new UnsupportedOperationException("QUANTUM_FIXTURE_REPLACEMENT_UNSUPPORTED: " + attributeId + "/" + objectId
                    + " already holds " + existing.get().toPlainString() + ", fixture expects " + value.toPlainString());
    }

    /** The database this ledger lives in, or null for a ledger that is not a database of this process. */
    DataSource getDataSource();
}
