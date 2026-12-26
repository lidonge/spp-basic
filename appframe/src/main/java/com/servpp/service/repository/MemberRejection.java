package com.servpp.service.repository;

import com.servpp.service.transaction.FailureReasonProvider;

/**
 * A stored-collection member the store refuses. The message and the failure code are the bare stable code, as on the
 * Spring and TypeScript targets; the sentence that explains the refusal is the failure reason.
 */
public final class MemberRejection extends IllegalStateException implements FailureReasonProvider {
    private final String code;
    private final String detail;

    public MemberRejection(String code, String detail) {
        super(code);
        this.code = code;
        this.detail = detail == null ? "" : detail;
    }

    @Override public String getFailureCode() { return code; }

    @Override public String getFailureReason() { return detail.isEmpty() ? code : detail; }
}
