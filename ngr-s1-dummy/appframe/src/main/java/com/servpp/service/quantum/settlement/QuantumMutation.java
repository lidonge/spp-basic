package com.servpp.service.quantum.settlement;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * A signed business delta; the optional caller interval is checked atomically (INVOCATION_BOUNDS).
 * {@code accountNo} is the technical account number of the position (0-based, -1 when unknown): the store addresses
 * the quantum by it and uses the key text only as the fallback. See docs/quantum-account-numbers.md.
 */
public record QuantumMutation(LogicalQuantumKey key, QuantumDefinition definition, String delta,
                              Optional<Interval> invocationBounds, long accountNo) {
    /** Either bound may be absent, not both. */
    public record Interval(String min, String max) {
        public Interval {
            if (min == null && max == null) {
                throw new IllegalArgumentException("interval requires a minimum or a maximum");
            }
            BigDecimal low = min == null ? null : Values.number(min, "interval min");
            BigDecimal high = max == null ? null : Values.number(max, "interval max");
            if (low != null && high != null && low.compareTo(high) > 0) {
                throw new IllegalArgumentException("interval min must not be greater than max");
            }
        }
    }

    public QuantumMutation {
        key = Values.required(key, "key");
        definition = Values.required(definition, "definition");
        // Zero is a position that only takes part in an amount transfer; SettlementCommand rejects it elsewhere.
        Values.number(delta, "delta");
        delta = delta.trim();
        invocationBounds = Values.required(invocationBounds, "invocationBounds");
        if (accountNo < -1) throw new IllegalArgumentException("accountNo must be -1 (unknown) or a 0-based number");
    }

    public QuantumMutation(LogicalQuantumKey key, QuantumDefinition definition, String delta,
                           Optional<Interval> invocationBounds) {
        this(key, definition, delta, invocationBounds, -1L);
    }

    public QuantumMutation(LogicalQuantumKey key, QuantumDefinition definition, String delta) {
        this(key, definition, delta, Optional.empty());
    }

    public BigDecimal deltaValue() {
        return new BigDecimal(delta);
    }
}
