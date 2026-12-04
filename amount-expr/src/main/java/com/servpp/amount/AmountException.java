package com.servpp.amount;

/** A rejection of an amount expression, with the stable code every deployment mode reports. */
public final class AmountException extends RuntimeException {
    /** The amount is null or negative. Same code the client-side body has always used. */
    public static final String INVALID_AMOUNT = "QUANTUM_TRANSFER_INVALID_AMOUNT";
    public static final String ARITHMETIC = "QUANTUM_AMOUNT_ARITHMETIC";
    public static final String SCALE = "QUANTUM_AMOUNT_SCALE";
    public static final String EXPRESSION = "QUANTUM_AMOUNT_EXPRESSION_INVALID";
    public static final String OPERAND_MISSING = "QUANTUM_AMOUNT_OPERAND_MISSING";
    public static final String FUNCTION_UNKNOWN = "QUANTUM_FUNCTION_UNKNOWN";
    public static final String FUNCTION_HASH_MISMATCH = "QUANTUM_FUNCTION_HASH_MISMATCH";
    public static final String SELF_TRANSFER = "QUANTUM_SELF_TRANSFER";

    private final String code;
    private final String detail;

    private final boolean numericBudget;

    public AmountException(String code, String detail) {
        this(code, detail, false);
    }

    AmountException(String code, String detail, boolean numericBudget) {
        super(detail == null || detail.isEmpty() ? code : code + ": " + detail, null, false, false);
        this.code = code;
        this.detail = detail == null ? "" : detail;
        this.numericBudget = numericBudget;
    }

    public String code() { return code; }

    public String detail() { return detail; }
    public boolean numericBudget() { return numericBudget; }

    /** The code at the head of a message produced by {@link #getMessage()}, or null when it carries none. */
    public static String codeOf(String message) {
        if (message == null) return null;
        int colon = message.indexOf(':');
        String head = colon < 0 ? message : message.substring(0, colon);
        return head.startsWith("QUANTUM_") ? head : null;
    }
}
