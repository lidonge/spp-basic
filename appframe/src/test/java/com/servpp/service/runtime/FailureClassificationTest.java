package com.servpp.service.runtime;

import static org.junit.Assert.assertEquals;

import com.servpp.service.runtime.FailureClassification.Kind;
import com.servpp.service.transaction.TransactionOutcomes;
import java.sql.SQLException;
import org.junit.Test;

public class FailureClassificationTest {
    @Test public void anUnknownOutcomeAnywhereInTheChainAsksForARetryWithTheSameKey() {
        var unknown = new IllegalStateException("REMOTE_DOMAIN_OUTCOME_UNKNOWN", new java.net.SocketTimeoutException("read"));
        TransactionOutcomes.record(unknown, TransactionOutcomes.Outcome.UNKNOWN);
        assertEquals(Kind.OUTCOME_UNKNOWN, FailureClassification.classify(new RuntimeException("wrapped", unknown)));
    }

    @Test public void unreachableStoresPeersAndCoordinatorsAreInfrastructure() {
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(
                new IllegalStateException("x", new SQLException("FATAL: the database system is starting up", "57P03"))));
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(
                new RuntimeException(new SQLException("Connection refused", "08001"))));
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(new RuntimeException(new java.io.EOFException())));
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(new IllegalStateException("DTM_UNREACHABLE: http://dtm:36789")));
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(new IllegalStateException("REMOTE_DOMAIN_NOT_READY: start providers")));
    }

    /** R2-B3: a retiring QService space coordinator did not take the command (not executed): safe to retry. */
    @Test public void aRetiringSpaceCoordinatorIsInfrastructure() {
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(new IllegalStateException("COORDINATOR_RETIRED")));
    }

    @Test public void aRolledBackInfrastructureFailureIsStillSafeToRetry() {
        var failure = new IllegalStateException("x", new SQLException("terminating connection", "57P01"));
        TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK);
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(failure));
    }

    @Test public void otherFailuresKeepTheirRequestStatus() {
        assertEquals(Kind.REQUEST_FAILED, FailureClassification.classify(new IllegalArgumentException("MALFORMED")));
        assertEquals(Kind.REQUEST_FAILED, FailureClassification.classify(
                new RuntimeException(new SQLException("duplicate key", "23505"))));
    }

    /** Defect native-envelope-503: Jackson processing/mapping failures are data errors, not infrastructure. */
    @Test public void aJacksonFailureIsNotInfrastructure() {
        assertEquals("INTERNAL_FAILURE", FailureClassification.classify(new IllegalStateException(
                "Cannot read X snapshot 1", new com.fasterxml.jackson.core.JsonParseException(null, "bad stored json"))).name());
        assertEquals("INTERNAL_FAILURE", FailureClassification.classify(new com.fasterxml.jackson.databind.JsonMappingException(
                null, "Unknown X code Z", new IllegalArgumentException("Unknown X code Z"))).name());
    }

    /** Controls: an infrastructure code on the outer failure keeps a Jackson cause retryable (DTM reply, peer contract). */
    @Test public void anInfrastructureCodeWithAJacksonCauseStaysInfrastructure() {
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(new IllegalStateException("DTM_UNREACHABLE: http://dtm",
                new com.fasterxml.jackson.core.JsonParseException(null, "bad dtm reply"))));
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(new IllegalStateException("REMOTE_DOMAIN_CONTRACT_UNAVAILABLE",
                new com.fasterxml.jackson.databind.JsonMappingException(null, "bad contract"))));
    }

    /** Control: an outcome recorded UNKNOWN stays UNKNOWN even when its cause is a Jackson failure (a reply not decoded). */
    @Test public void aRecordedUnknownWithAJacksonCauseStaysOutcomeUnknown() {
        var unknown = new IllegalStateException("REMOTE_DOMAIN_OUTCOME_UNKNOWN",
                new com.fasterxml.jackson.core.JsonParseException(null, "bad peer reply"));
        TransactionOutcomes.record(unknown, TransactionOutcomes.Outcome.UNKNOWN);
        assertEquals(Kind.OUTCOME_UNKNOWN, FailureClassification.classify(new RuntimeException("wrapped", unknown)));
    }

    @Test public void aJacksonFailureCausedByRealIoStaysInfrastructure() {
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(new com.fasterxml.jackson.databind.JsonMappingException(
                null, "read failed", new java.net.SocketTimeoutException("read"))));
    }

    private static IllegalStateException unusable(Throwable cause) {
        return new IllegalStateException("REMOTE_DOMAIN_RESULT_UNUSABLE: x", cause);
    }

    /** The remote side answered and executed; its result cannot be used here. Retrying the same request cannot help. */
    @Test public void anUnusableRemoteResultIsAnInternalFailure() {
        assertEquals(Kind.INTERNAL_FAILURE, FailureClassification.classify(
                unusable(new IllegalStateException("REMOTE_DOMAIN_PARTICIPANT_ARITY_MISMATCH"))));
        assertEquals(Kind.INTERNAL_FAILURE, FailureClassification.classify(new RuntimeException("wrapped", unusable(null))));
    }

    /** The remote side did execute, so an I/O cause must not turn this into "nothing took effect" (503 infrastructure). */
    @Test public void anUnusableRemoteResultWithAnIoCauseIsNotInfrastructure() {
        assertEquals(Kind.INTERNAL_FAILURE, FailureClassification.classify(unusable(new java.io.IOException("bad reply"))));
        assertEquals(Kind.INTERNAL_FAILURE, FailureClassification.classify(
                new RuntimeException("wrapped", unusable(new java.io.UncheckedIOException(new java.io.IOException("bad reply"))))));
    }

    /** An outcome recorded UNKNOWN anywhere in the chain wins, whichever side of the unusable result it sits on. */
    @Test public void aRecordedUnknownStillWinsOverAnUnusableRemoteResult() {
        var inner = new IllegalStateException("REMOTE_DOMAIN_OUTCOME_UNKNOWN", new java.net.SocketTimeoutException("read"));
        TransactionOutcomes.record(inner, TransactionOutcomes.Outcome.UNKNOWN);
        assertEquals(Kind.OUTCOME_UNKNOWN, FailureClassification.classify(unusable(inner)));
        var outer = new IllegalStateException("REMOTE_DOMAIN_OUTCOME_UNKNOWN", unusable(new java.io.IOException("bad reply")));
        TransactionOutcomes.record(outer, TransactionOutcomes.Outcome.UNKNOWN);
        assertEquals(Kind.OUTCOME_UNKNOWN, FailureClassification.classify(new RuntimeException("wrapped", outer)));
    }

    /** Controls: other infrastructure codes with an I/O cause stay infrastructure, and a near-miss prefix is no unusable result. */
    @Test public void onlyTheUnusableCodeMovesAheadOfInfrastructure() {
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(
                new IllegalStateException("REMOTE_DOMAIN_NOT_READY: x", new java.io.IOException("down"))));
        assertEquals(Kind.INFRA_UNAVAILABLE, FailureClassification.classify(
                new IllegalStateException("a REMOTE_DOMAIN_RESULT_UNUSABLE: x", new java.io.IOException("down"))));
    }
}
