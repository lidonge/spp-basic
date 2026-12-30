package com.servpp.service.runtime;

import com.servpp.amount.AmountException;
import com.servpp.calc.CalcRejection;
import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.QuantumAmountRejection;
import com.servpp.service.transaction.TransactionOutcomes;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Classifies a failed web request. Only a known rejection carries a public business code. Unknown outcomes and
 * unavailable infrastructure retain their retry semantics. Other failures are internal, including JSON processing
 * inside the service and a remote result that cannot be used locally after the peer executed the call.
 */
public final class FailureClassification {
    public enum Kind { OUTCOME_UNKNOWN, INFRA_UNAVAILABLE, REQUEST_FAILED, INTERNAL_FAILURE }

    record Verdict(Kind kind, String rejectionCode) { }

    public static final String OUTCOME_UNKNOWN = "SPP_OUTCOME_UNKNOWN";
    public static final String INFRA_UNAVAILABLE = "SPP_INFRA_UNAVAILABLE";

    /**
     * Codes the runtime raises when a store, peer or coordinator cannot be reached or did not complete the call: retry
     * the same request (COORDINATOR_RETIRED: not completed here, retry only with the same key).
     */
    private static final String[] INFRA_CODES = {
            "DTM_UNREACHABLE", "DTM_STORE_UNAVAILABLE", "DTM_NEW_GID_FAILED", "DTM_SUBMIT_FAILED",
            "REMOTE_DOMAIN_NOT_READY", "REMOTE_DOMAIN_READINESS_UNAVAILABLE", "REMOTE_DOMAIN_CONTRACT_UNAVAILABLE",
            "APP_DEPLOYMENT_NOT_READY", "COORDINATOR_RETIRED", "QUANTUM_SETTLEMENT_NOT_RECEIVED"};

    /** Codes raised when a remote domain executed the call but its result cannot be used locally. */
    private static final String[] INTERNAL_CODES = {"REMOTE_DOMAIN_RESULT_UNUSABLE"};

    private FailureClassification() { }

    public static Kind classify(Throwable failure) {
        return verdict(failure).kind();
    }

    static Verdict verdict(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean infra = false, json = false, unusable = false;
        String rejection = null;
        for (Throwable current = failure; current != null && seen.add(current); current = current.getCause()) {
            var outcome = TransactionOutcomes.outcome(current);
            if (outcome == TransactionOutcomes.Outcome.UNKNOWN || outcome == TransactionOutcomes.Outcome.COMMITTED)
                return new Verdict(Kind.OUTCOME_UNKNOWN, null);
            infra |= infrastructure(current);
            unusable |= startsWithAny(current.getMessage(), INTERNAL_CODES);
            json |= current instanceof com.fasterxml.jackson.core.JsonProcessingException;
            if (rejection == null) rejection = rejectionCode(current);
        }
        if (unusable) return new Verdict(Kind.INTERNAL_FAILURE, null);
        if (infra) return new Verdict(Kind.INFRA_UNAVAILABLE, null);
        if (!json && rejection != null) return new Verdict(Kind.REQUEST_FAILED, rejection);
        return new Verdict(Kind.INTERNAL_FAILURE, null);
    }

    private static String rejectionCode(Throwable failure) {
        if (failure instanceof QuantumAmountRejection amount) return amount.code();
        if (failure instanceof AmountException amount) return amount.code();
        if (failure instanceof com.servpp.service.repository.MemberRejection member) return member.getFailureCode();
        if (failure instanceof BusinessTransactionRejection || failure instanceof CalcRejection) return failure.getMessage();
        // Older adapters throw a plain exception with a code, optionally followed by a colon and private detail.
        if (!(failure instanceof RuntimeException) || failure.getMessage() == null) return null;
        String message = failure.getMessage();
        int colon = message.indexOf(':');
        String code = colon < 0 ? message : message.substring(0, colon);
        return switch (code) {
            case "SPP_REQUEST_ALREADY_COMPLETED", "PERSISTENCE_VERSION_CONFLICT", "PERSISTENCE_NOT_FOUND",
                 "PERSISTENCE_ALREADY_EXISTS", "PERSISTENCE_NOT_UNIQUE", "PERSISTENCE_QUERY_IDENTITY_AMBIGUOUS",
                 "PERSISTENCE_UPDATE_NATIVE_NOT_FOUND", "PERSISTENCE_DELETE_NATIVE_NOT_FOUND",
                 "MEMBER_KEY_REQUIRED", "MEMBER_KEY_NOT_UNIQUE", "QUANTUM_REMOVE_NONZERO", "STORED_COLLECTION_OWNER_REQUIRED",
                 "LOCAL_COLLECTION_IDENTITY_DUPLICATE", "MEMBER_KEY_CHANGED", "MEMBER_OWNER_TOO_LONG",
                 "PARTICIPANT_APPEND_REQUIRES_VALUES", "PERSISTENCE_MISSING_KEY", "PERSISTENCE_MISSING_TARGET",
                 "PERSISTENCE_VERSION_REQUIRED", "QUERY_PARTICIPANT_INSTANCE_REQUIRED", "QUERY_PARTICIPANT_OWNER_REQUIRED",
                 "REPOSITORY_SCALAR_QUERY_AMBIGUOUS", "REQUEST_SERIAL_NUMBER_REQUIRED",
                 "PARTICIPANT_NOT_IDENTIFIED", "PARTICIPANT_MISSING", "PARTICIPANT_ASSOCIATION_NOT_FOUND",
                 "QUANTUM_PLAY_AMBIGUOUS", "QUANTUM_PLAY_POSITION_NOT_FOUND", "QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED",
                 "PICK_MATCH_MISSING", "PICK_MATCH_AMBIGUOUS", "QUANTUM_MATCH_MISSING", "QUANTUM_MATCH_AMBIGUOUS",
                 "QUANTUM_BOUND_REJECTED", "QUANTUM_CONSTRAINT_REJECTED",
                 AmountException.INVALID_AMOUNT, AmountException.ARITHMETIC, AmountException.SCALE,
                 AmountException.EXPRESSION, AmountException.OPERAND_MISSING, AmountException.SELF_TRANSFER -> code;
            default -> null;
        };
    }

    private static boolean infrastructure(Throwable failure) {
        // Jackson's exceptions extend IOException but are data errors; their own cause is still examined in the chain.
        if (failure instanceof com.fasterxml.jackson.core.JsonProcessingException) return false;
        if (failure instanceof java.io.IOException || failure instanceof java.util.concurrent.TimeoutException
                || failure instanceof java.sql.SQLTransientException || failure instanceof java.sql.SQLRecoverableException
                || failure instanceof java.sql.SQLNonTransientConnectionException) return true;
        if (failure instanceof java.sql.SQLException sql && sql.getSQLState() != null) {
            String state = sql.getSQLState();
            // 08 connection, 53 insufficient resources, 57 operator intervention (shutdown, starting up), 40 rollback
            if (state.startsWith("08") || state.startsWith("53") || state.startsWith("57") || state.startsWith("40")) return true;
        }
        return startsWithAny(failure.getMessage(), INFRA_CODES);
    }

    private static boolean startsWithAny(String message, String[] codes) {
        if (message != null) for (String code : codes) if (message.startsWith(code)) return true;
        return false;
    }
}
