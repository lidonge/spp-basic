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

    /** Replace a native test fixture's value under the currently enlisted resource transaction. */
    default void replaceFixtureValue(String attributeId, String objectId, BigDecimal value) {
        throw new UnsupportedOperationException("QUANTUM_FIXTURE_REPLACEMENT_UNSUPPORTED");
    }

    /** The database this ledger lives in, or null for a ledger that is not a database of this process. */
    DataSource getDataSource();
}
