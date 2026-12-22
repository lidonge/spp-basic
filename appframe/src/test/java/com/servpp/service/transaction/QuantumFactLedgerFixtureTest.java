package com.servpp.service.transaction;

import com.servpp.service.runtime.TestFixtureContext;
import org.junit.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** The default fixture replacement of a ledger that only opens and reads (a quantum service, TCC). */
public class QuantumFactLedgerFixtureTest {
    private static final class Opening implements QuantumFactLedger {
        final Map<String, BigDecimal> values = new HashMap<>();
        @Override public Optional<BigDecimal> findCurrentValue(String attributeId, String objectId) {
            return Optional.ofNullable(values.get(attributeId + "/" + objectId));
        }
        @Override public void initializeZeroValueIfAbsent(String attributeId, String objectId) {
            initializeValueIfAbsent(attributeId, objectId, BigDecimal.ZERO);
        }
        @Override public void initializeValueIfAbsent(String attributeId, String objectId, BigDecimal value) {
            values.putIfAbsent(attributeId + "/" + objectId, value);
        }
        @Override public void insertInitialValue(String attributeId, String objectId, BigDecimal value) {
            initializeValueIfAbsent(attributeId, objectId, value);
        }
        @Override public DataSource getDataSource() { return null; }
    }

    @Test public void opensWhenAbsentAndIgnoresAnEqualRepeat() {
        var ledger = new Opening();
        TestFixtureContext.execute(() -> {
            ledger.replaceFixtureValue("Account.free", "A", new BigDecimal("10"));
            ledger.replaceFixtureValue("Account.free", "A", new BigDecimal("10.00"));
        });
        assertEquals(0, new BigDecimal("10").compareTo(ledger.values.get("Account.free/A")));
    }

    @Test public void aDifferentValueIsAnExplicitErrorAndLeavesTheCommittedValue() {
        var ledger = new Opening();
        TestFixtureContext.execute(() -> ledger.replaceFixtureValue("Account.free", "A", BigDecimal.TEN));
        var failure = assertThrows(UnsupportedOperationException.class, () -> TestFixtureContext.execute(
                () -> ledger.replaceFixtureValue("Account.free", "A", new BigDecimal("11"))));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("QUANTUM_FIXTURE_REPLACEMENT_UNSUPPORTED: Account.free/A")
                && failure.getMessage().contains("10") && failure.getMessage().contains("11"));
        assertEquals(BigDecimal.TEN, ledger.values.get("Account.free/A"));
    }

    @Test public void onlyATestFixtureMayConjureAValue() {
        var ledger = new Opening();
        var failure = assertThrows(IllegalStateException.class, () -> ledger.replaceFixtureValue("Account.free", "A", BigDecimal.TEN));
        assertEquals("TEST_FIXTURE_CONTEXT_REQUIRED", failure.getMessage());
        assertFalse(ledger.values.containsKey("Account.free/A"));
    }
}
