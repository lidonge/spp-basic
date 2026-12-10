package com.servpp.service.runtime;

import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.FailureReasonProvider;

/**
 * A date operator that has no defined result (a null date operand, a day or month count that is not a whole number,
 * a result outside the supported calendar range, division by a zero quantity). The scenario is rejected with the
 * stable system code; no Java exception reaches the caller.
 */
public final class DateRejection extends BusinessTransactionRejection implements FailureReasonProvider {
    public static final String NULL = "SPP_DATE_NULL";
    public static final String AMOUNT = "SPP_DATE_AMOUNT";
    public static final String RANGE = "SPP_DATE_RANGE";
    public static final String INVALID = "SPP_DATE_INVALID";

    private final String code;
    private final String detail;

    public DateRejection(String code, String detail) {
        super(code);
        this.code = code;
        this.detail = detail == null ? "" : detail;
    }

    public String code() { return code; }
    @Override public String getFailureCode() { return code; }
    @Override public String getFailureReason() { return detail.isEmpty() ? code : detail; }
}
