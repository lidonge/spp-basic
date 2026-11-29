package com.servpp.service.quantum.order;

import java.util.Map;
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
}
