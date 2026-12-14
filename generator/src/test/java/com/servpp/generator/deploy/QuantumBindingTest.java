package com.servpp.generator.deploy;

import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

public class QuantumBindingTest {
    private String select(String first, String second) {
        var physical = new Properties();
        physical.setProperty("quantumStores", "orders,stock");
        physical.setProperty("quantumStore.orders.adapter", first);
        physical.setProperty("quantumStore.stock.adapter", second);
        return LocalWiringCompiler.selectStore(PhysicalRuntimeCatalog.fromProperties(physical)).name();
    }

    @Test public void communityDoesNotImplicitlyInstallAnExtension() {
        var failure = assertThrows(IllegalStateException.class, () -> select("testSettlement", "testSettlement"));
        assertTrue(failure.getMessage().contains("requires Enterprise"));
    }

    @Test public void mixedStoreKindsCannotSilentlyKeepThePreviousStore() {
        var failure = assertThrows(IllegalStateException.class, () -> select("jdbcQuantum", "closedSettlement"));
        assertTrue(failure.getMessage().contains("closedSettlement"));
    }

    @Test public void severalJournalsNeedAnExplicitBinding() {
        var failure = assertThrows(IllegalStateException.class, () -> select("jdbcQuantum", "jdbcQuantum"));
        assertTrue(failure.getMessage().contains("APP_QUANTUM_STORE_BINDING_REQUIRED"));
    }
}
