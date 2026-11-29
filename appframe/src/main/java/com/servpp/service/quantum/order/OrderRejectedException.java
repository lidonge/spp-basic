package com.servpp.service.quantum.order;

/**
 * A runtime rejection by the order engine, one of the fixed diagnostics of design OPEX2SPP V0.8 section 14.7:
 * {@code ORDER_ASSET_MISMATCH}, {@code ORDER_ENDPOINT_MISSING}, {@code ORDER_TICK_REJECTED},
 * {@code ORDER_SIZE_EXCLUSIVE}, {@code ORDER_TIF_UNSUPPORTED}, {@code ORDER_RATE_INVALID},
 * {@code ORDER_BUDGET_REQUIRES_BUY}, {@code ORDER_NOT_FOUND}, {@code ORDER_NOT_OPEN} or
 * {@code QUANTUM_BOUND_REJECTED}. The enclosing transaction rolls back and no result is produced.
 */
public final class OrderRejectedException extends RuntimeException {
    private final String code;
    public OrderRejectedException(String code) { super(code); this.code = code; }
    public String code() { return code; }
}
