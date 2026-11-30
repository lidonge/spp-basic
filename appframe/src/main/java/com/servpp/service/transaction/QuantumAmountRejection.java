package com.servpp.service.transaction;

import com.servpp.amount.AmountException;

/**
 * An amount expression the store rejected: the same exception and code whether the LOCAL journal or QService
 * evaluated it. {@link #getMessage()} starts with the stable code, so existing callers that match
 * {@code QUANTUM_TRANSFER_INVALID_AMOUNT} keep working.
 */
public final class QuantumAmountRejection extends IllegalStateException implements FailureReasonProvider {
    private final String code;
    private final String detail;

    public QuantumAmountRejection(String code, String detail) {
        super(detail == null || detail.isEmpty() ? code : code + ": " + detail);
        this.code = code;
        this.detail = detail == null ? "" : detail;
    }

    public static QuantumAmountRejection of(AmountException failure) {
        return new QuantumAmountRejection(failure.code(), failure.detail());
    }

    /** From a service failure message that starts with the stable code. */
    public static QuantumAmountRejection fromMessage(String message) {
        String code = AmountException.codeOf(message);
        if (code == null) return new QuantumAmountRejection(AmountException.EXPRESSION, message);
        int colon = message.indexOf(':');
        return new QuantumAmountRejection(code, colon < 0 ? "" : message.substring(colon + 1).trim());
    }

    public String code() { return code; }

    @Override public String getFailureCode() { return code; }

    @Override public String getFailureReason() { return detail.isEmpty() ? code : detail; }
}
