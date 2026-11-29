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

    /** Opens a quantum at zero when absent; never overwrites a traded value. */
    void initializeZeroValueIfAbsent(String attributeId, String objectId);

    /** Opens a quantum at its initial value when absent. */
    void initializeValueIfAbsent(String attributeId, String objectId, BigDecimal initialValue);

    /** Opens a quantum at its initial value. */
    void insertInitialValue(String attributeId, String objectId, BigDecimal initialValue);

    /** The database this ledger lives in, or null for a ledger that is not a database of this process. */
    DataSource getDataSource();
}
