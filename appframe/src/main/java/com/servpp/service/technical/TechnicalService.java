package com.servpp.service.technical;

import java.util.Map;

/** PHY extension protocol. Implementations must be thread-safe and purely technical. */
public interface TechnicalService {
    enum Capability { SELECT_READ_SOURCE, QUANTUM_OBSERVER }
    default java.util.Set<Capability> capabilities() { return java.util.Set.of(); }
    /** Coordination failures must reach the transaction/entry owner; observers keep their existing isolation. */
    default boolean critical() { return false; }
    default void configure(Map<String, String> configuration) { }
    void handle(TechnicalInvocation invocation);
}
