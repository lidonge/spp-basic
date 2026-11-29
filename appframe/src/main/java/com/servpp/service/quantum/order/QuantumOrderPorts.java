package com.servpp.service.quantum.order;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/** The order ports of a runtime, by unit name (the resource id of the APP {@code order resource(unit)}). */
public final class QuantumOrderPorts {
    private static final Map<String, QuantumOrderPort> PORTS = new ConcurrentHashMap<>();
    private QuantumOrderPorts() { }

    public static void install(String unit, QuantumOrderPort port) {
        if (unit == null || unit.isBlank() || port == null) throw new IllegalArgumentException("ORDER_PORT_REQUIRED");
        PORTS.put(unit, port);
    }
    public static void remove(String unit) { PORTS.remove(unit); }
    public static void clear() { PORTS.clear(); }
    public static QuantumOrderPort require(String unit) {
        var port = PORTS.get(unit);
        if (port == null) throw new IllegalStateException("ORDER_PORT_NOT_INSTALLED: " + unit);
        return port;
    }

    /**
     * Installs the ports a PHY selects: every backend with {@code config orderPort = "..."} creates one port for each
     * quantum unit it binds. {@code physical} is the aggregated physical catalog of the deployment.
     * @return the units installed
     */
    public static java.util.List<String> installConfigured(Properties physical) {
        var installed = new java.util.ArrayList<String>();
        for (String backend : physical.getProperty("backends", "").split(",")) {
            if (backend.isBlank()) continue;
            String root = "backend." + backend + ".config.";
            String selector = physical.getProperty(root + "orderPort");
            if (selector == null || selector.isBlank()) continue;
            var configuration = new LinkedHashMap<String, String>();
            for (String name : physical.stringPropertyNames())
                if (name.startsWith(root)) configuration.put(name.substring(root.length()), physical.getProperty(name));
            for (String binding : physical.getProperty("backend." + backend + ".bindings", "").split(",")) {
                if (!binding.startsWith("quantum:")) continue;
                String unit = binding.substring("quantum:".length());
                install(unit, factory(selector).create(unit, Map.copyOf(configuration)));
                installed.add(unit);
            }
        }
        return installed;
    }

    private static QuantumOrderPortFactory factory(String selector) {
        if (selector.equals("memory")) return (unit, configuration) -> new InMemoryQuantumOrderPort();
        try {
            return (QuantumOrderPortFactory) Class.forName(selector.trim()).getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | ClassCastException failure) {
            throw new IllegalStateException("ORDER_PORT_FACTORY_INVALID: " + selector, failure);
        }
    }
}
