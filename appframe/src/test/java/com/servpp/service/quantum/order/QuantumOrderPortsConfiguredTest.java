package com.servpp.service.quantum.order;

import org.junit.After;
import org.junit.Test;

import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.*;

/** The PHY selects the order port: {@code config orderPort} of the backend that binds the quantum unit. */
public class QuantumOrderPortsConfiguredTest {
    public static final class RecordingFactory implements QuantumOrderPortFactory {
        static String unit; static Map<String, String> configuration;
        @Override public QuantumOrderPort create(String unit, Map<String, String> configuration) {
            RecordingFactory.unit = unit; RecordingFactory.configuration = configuration;
            return new InMemoryQuantumOrderPort();
        }
    }

    @After public void clear() { QuantumOrderPorts.clear(); }

    private static Properties physical(String selector) {
        var physical = new Properties();
        physical.setProperty("backends", "core");
        physical.setProperty("backend.core.bindings", "quantum:units,repository:records");
        physical.setProperty("backend.core.config.orderPort", selector);
        physical.setProperty("backend.core.config.orderPortCluster", "main");
        physical.setProperty("backend.core.config.datasourceUrl", "jdbc:h2:mem:x");
        return physical;
    }

    @Test public void theMemoryAliasInstallsTheReferenceEngineForTheBoundUnit() {
        assertEquals(java.util.List.of("units"), QuantumOrderPorts.installConfigured(physical("memory")));
        assertTrue(QuantumOrderPorts.require("units") instanceof InMemoryQuantumOrderPort);
    }

    @Test public void aFactoryClassGetsTheUnitAndEveryConfigOfTheBackend() {
        QuantumOrderPorts.installConfigured(physical(RecordingFactory.class.getName()));
        assertEquals("units", RecordingFactory.unit);
        assertEquals("main", RecordingFactory.configuration.get("orderPortCluster"));
        assertEquals("jdbc:h2:mem:x", RecordingFactory.configuration.get("datasourceUrl"));
    }

    @Test public void aBackendWithoutOrderPortInstallsNothingAndABadFactoryIsRefused() {
        var none = physical("memory");
        none.remove("backend.core.config.orderPort");
        assertTrue(QuantumOrderPorts.installConfigured(none).isEmpty());
        try { QuantumOrderPorts.installConfigured(physical("no.such.Factory")); fail(); }
        catch (IllegalStateException refused) { assertTrue(refused.getMessage().startsWith("ORDER_PORT_FACTORY_INVALID")); }
    }
}
