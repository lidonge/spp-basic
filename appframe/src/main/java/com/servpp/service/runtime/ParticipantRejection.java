package com.servpp.service.runtime;

import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.FailureReasonProvider;

/**
 * A path through a participant that is not there (an empty middle link of {@code a.b.c}). The scenario is rejected with
 * the stable system code; no Java exception reaches the caller.
 */
public final class ParticipantRejection extends BusinessTransactionRejection implements FailureReasonProvider {
    public static final String MISSING = "PARTICIPANT_MISSING";

    public ParticipantRejection() { super(MISSING); }

    public String code() { return MISSING; }
    @Override public String getFailureCode() { return MISSING; }
    @Override public String getFailureReason() { return MISSING; }
}
