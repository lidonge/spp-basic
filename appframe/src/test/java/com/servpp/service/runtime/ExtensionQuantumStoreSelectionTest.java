package com.servpp.service.runtime;

import com.servpp.service.extension.MissingQuantumStoreAdapter;
import com.servpp.service.extension.QuantumStoreAdapterFactory;
import com.servpp.service.transaction.QuantumAccessAdapter;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.TransactionContext;
import org.junit.Test;

import java.util.Optional;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Explicitly supplied extension adapters retain their SPI independently of Community wiring. */
public class ExtensionQuantumStoreSelectionTest {
    @Test public void suppliedStoreReadsFactsThroughItsOwnFactory() {
        var factory = QuantumStoreAdapterFactory.find("testSettlement").orElseThrow();
        var installed = new RecordingAdapter("orders");
        var ledger = factory.factLedger(installed).orElseThrow();
        assertSame(installed, ((RecordingLedger) ledger).installed);
    }

    @Test public void missingProviderCannotSettleInTheJournal() {
        var installed = new MissingQuantumStoreAdapter("closedSettlement");
        var error = assertThrows(UnsupportedOperationException.class,
                () -> installed.commit(new TransactionContext(java.util.Map.of()),
                        new QuantumEntanglementBoundary("orders", java.util.List.of("orders"))));
        assertTrue(error.getMessage().contains("requires spp-distributed"));
        assertTrue(error.getMessage().contains("closedSettlement"));
    }

    /** Test-only factory registered in META-INF/services; supports only {@code testSettlement}. */
    public static final class TestSettlementFactory implements QuantumStoreAdapterFactory {
        @Override public boolean supports(String adapterName) { return "testSettlement".equals(adapterName); }

        @Override public String quantumSystem() { return "TEST_SYSTEM"; }

        @Override public String coordinatorIdentity(java.util.Map<String, String> configuration) {
            return configuration.get("coordinator");
        }

        @Override public Optional<QuantumAccessAdapter> install(Context context) {
            return Optional.of(new RecordingAdapter(context.store().name()));
        }

        @Override public Optional<com.servpp.service.transaction.QuantumFactLedger> factLedger(QuantumAccessAdapter installed) {
            return installed instanceof RecordingAdapter ? Optional.of(new RecordingLedger(installed)) : Optional.empty();
        }
    }

    static final class RecordingLedger implements com.servpp.service.transaction.QuantumFactLedger {
        final QuantumAccessAdapter installed;

        RecordingLedger(QuantumAccessAdapter installed) { this.installed = installed; }

        @Override public Optional<java.math.BigDecimal> findCurrentValue(String attributeId, String objectId) { return Optional.empty(); }

        @Override public void initializeZeroValueIfAbsent(String attributeId, String objectId) { }

        @Override public void initializeValueIfAbsent(String attributeId, String objectId, java.math.BigDecimal initialValue) { }

        @Override public void insertInitialValue(String attributeId, String objectId, java.math.BigDecimal initialValue) { }

        @Override public javax.sql.DataSource getDataSource() { return null; }
    }

    static final class RecordingAdapter implements QuantumAccessAdapter {
        final String store;

        RecordingAdapter(String store) { this.store = store; }

        @Override public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { }

        @Override public void reverse(TransactionContext context, QuantumEntanglementBoundary boundary) { }
    }
}
