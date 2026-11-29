package com.servpp.service.quantum.order;

import java.util.Map;

/**
 * Creates the order port of one unit from the PHY configuration of the backend that binds the unit
 * ({@code backend tradingCore { quantum tradingUnits; config orderPort = "<factory class>"; ... }}).
 * The configuration holds every {@code config} entry of that backend by name. The class named by
 * {@code orderPort} needs a public constructor without arguments; the alias {@code memory} stands for
 * {@link InMemoryQuantumOrderPort}. Choosing the port is a PHY decision: the S++ and APP sources do not change.
 */
public interface QuantumOrderPortFactory {
    QuantumOrderPort create(String unit, Map<String, String> configuration);
}
