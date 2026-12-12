package com.servpp.generator.deploy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.servpp.service.extension.QuantumStoreAdapterFactory;
import com.servpp.service.transaction.QuantumAccessAdapter;
import java.util.Optional;
import java.util.Properties;
import org.junit.Test;

/** Compile-time resolution of the per-domain and unified quantum stores of an application. */
public class DeploymentResolutionTest {
    @Test
    public void extensionCoordinatedStoresStayPerDomainUnderTheirOwnNames() {
        Properties applications = new Properties();
        applications.setProperty("app.quantumSystem", "TEST_SYSTEM");
        applications.setProperty("app.quantumResource", "ledger");
        var domains = new java.util.LinkedHashMap<String, Properties>();
        domains.put("orders", properties("quantumStores=ledger\nquantumStore.ledger.adapter=testSettlement\n"
                + "quantumStore.ledger.attributes=Order.qty\nquantumStore.ledger.config.coordinator=hub\n"
                + "backends=records\nbackend.records.quantumStore=ledger\n"));
        domains.put("stock", properties("quantumStores=ledger\nquantumStore.ledger.adapter=testSettlement\n"
                + "quantumStore.ledger.attributes=Stock.qty\nquantumStore.ledger.config.coordinator=hub\n"));
        domains.put("web", properties("backends=pages\n"));
        assertTrue(DeploymentCompiler.extensionCoordinated(applications, "app.", domains));

        var renamed = DeploymentCompiler.perDomainStore(domains.get("orders"), "ledger", "orders");
        assertEquals("ledger_orders", renamed.getProperty("quantumStores"));
        assertEquals("testSettlement", renamed.getProperty("quantumStore.ledger_orders.adapter"));
        assertEquals("Order.qty", renamed.getProperty("quantumStore.ledger_orders.attributes"));
        assertEquals("hub", renamed.getProperty("quantumStore.ledger_orders.config.coordinator"));
        assertEquals("ledger_orders", renamed.getProperty("backend.records.quantumStore"));
        assertTrue(renamed.stringPropertyNames().stream().noneMatch(key -> key.startsWith("quantumStore.ledger.")));

        // A journal store in any quantum-owning domain, or another quantum system, keeps the unified LOCAL store.
        domains.put("stock", properties("quantumStores=ledger\nquantumStore.ledger.adapter=jdbcQuantum\n"));
        assertFalse(DeploymentCompiler.extensionCoordinated(applications, "app.", domains));
        domains.remove("stock");
        applications.setProperty("app.quantumSystem", "OTHER");
        assertFalse(DeploymentCompiler.extensionCoordinated(applications, "app.", domains));
    }

    private static Properties properties(String text) {
        Properties result = new Properties();
        try { result.load(new java.io.StringReader(text)); } catch (java.io.IOException e) { throw new AssertionError(e); }
        return result;
    }

    /** Test-only factory registered in META-INF/services; supports only {@code testSettlement}. */
    public static final class TestSettlementFactory implements QuantumStoreAdapterFactory {
        @Override public boolean supports(String adapterName) { return "testSettlement".equals(adapterName); }
        @Override public String quantumSystem() { return "TEST_SYSTEM"; }
        @Override public String coordinatorIdentity(java.util.Map<String, String> configuration) { return configuration.get("coordinator"); }
        @Override public Optional<QuantumAccessAdapter> install(Context context) { return Optional.empty(); }
    }
}
