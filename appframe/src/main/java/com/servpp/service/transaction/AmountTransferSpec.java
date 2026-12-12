package com.servpp.service.transaction;

import java.math.BigDecimal;
import java.util.Map;

/**
 * A transfer whose amount depends on balances, in its lowered form: positions, canonical expression text, the
 * positions its {@code $names} read and its {@code @name} decimals. {@code provisional} is the amount the body
 * saw when it ran the same expression on the balances it held (zero when that evaluation was rejected); the store's
 * evaluation is authoritative.
 */
public record AmountTransferSpec(Position from, Position to, String expr, Map<String, Position> operands,
                                 Map<String, BigDecimal> params, BigDecimal provisional) {
    public record Position(String attributeId, String objectId) {
        String key() { return attributeId + "\u0000" + objectId; }
    }

    public AmountTransferSpec {
        operands = Map.copyOf(operands);
        params = Map.copyOf(params);
    }
}
