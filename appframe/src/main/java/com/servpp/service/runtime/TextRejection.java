package com.servpp.service.runtime;

import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.FailureReasonProvider;

/**
 * A string operator that has no defined result (text that is not a number, an index outside the text, a null text
 * operand in an ordering). The scenario is rejected with the stable system code; no Java exception reaches the caller.
 */
public final class TextRejection extends BusinessTransactionRejection implements FailureReasonProvider {
    public static final String NOT_NUMBER = "SPP_TEXT_NOT_NUMBER";
    public static final String RANGE = "SPP_TEXT_RANGE";
    public static final String NULL = "SPP_TEXT_NULL";
    /** a[i] with i outside the array, or not an integer (the array twin of {@link #RANGE}). */
    public static final String ARRAY_RANGE = "SPP_ARRAY_RANGE";

    private final String code;
    private final String detail;

    public TextRejection(String code, String detail) {
        super(code);
        this.code = code;
        this.detail = detail == null ? "" : detail;
    }

    public String code() { return code; }
    @Override public String getFailureCode() { return code; }
    @Override public String getFailureReason() { return detail.isEmpty() ? code : detail; }
}
