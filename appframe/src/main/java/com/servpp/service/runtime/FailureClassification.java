package com.servpp.service.runtime;

import com.servpp.service.transaction.TransactionOutcomes;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Sorts a failed web request into what the client should do next. A business rejection is answered by the scenario
 * (4xx with its code) and never reaches this class. An infrastructure failure where nothing took effect may be retried
 * ({@code 503 SPP_INFRA_UNAVAILABLE}); a failure whose outcome is not known must be retried with the same request key
 * ({@code 503 SPP_OUTCOME_UNKNOWN}), so that the retry meets the earlier attempt instead of acting twice. A JSON
 * processing failure inside the service (stored data that cannot be read, a reply that cannot be written) is a data or
 * programming error on the server: {@code 500 INTERNAL_ERROR}, which the same request cannot fix by being retried.
 * So is a remote domain result that was executed there but cannot be used here: the peer has acted, so the failure is
 * neither a plain request error nor an infrastructure failure where nothing took effect.
 */
public final class FailureClassification {
    public enum Kind {
        OUTCOME_UNKNOWN, INFRA_UNAVAILABLE, REQUEST_FAILED,
        /**
         * A server-side data or programming error, answered 500. Two things fall here: a failure whose chain holds an
         * unusable remote result (the peer executed the call but its result cannot be used locally; this wins over an
         * infrastructure failure in the same chain), and a JSON processing failure (a Jackson
         * {@code JsonProcessingException} in the chain, with no unknown outcome and no infrastructure failure). Every
         * other failure inside the service stays {@link #REQUEST_FAILED}.
         */
        INTERNAL_FAILURE
    }

    public static final String OUTCOME_UNKNOWN = "SPP_OUTCOME_UNKNOWN";
    public static final String INFRA_UNAVAILABLE = "SPP_INFRA_UNAVAILABLE";

    /** Codes the runtime raises when a store, peer or coordinator cannot be reached; nothing was applied. */
    private static final String[] INFRA_CODES = {
            "DTM_UNREACHABLE", "DTM_STORE_UNAVAILABLE", "DTM_NEW_GID_FAILED", "DTM_SUBMIT_FAILED",
            "REMOTE_DOMAIN_NOT_READY", "REMOTE_DOMAIN_READINESS_UNAVAILABLE", "REMOTE_DOMAIN_CONTRACT_UNAVAILABLE",
            "APP_DEPLOYMENT_NOT_READY", "COORDINATOR_RETIRED", "QUANTUM_SETTLEMENT_NOT_RECEIVED"};

    /** Codes raised when a remote domain executed the call but its result cannot be used locally. */
    private static final String[] INTERNAL_CODES = {"REMOTE_DOMAIN_RESULT_UNUSABLE"};

    private FailureClassification() { }

    public static Kind classify(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean infra = false, json = false, unusable = false;
        for (Throwable current = failure; current != null && seen.add(current); current = current.getCause()) {
            if (TransactionOutcomes.outcome(current) == TransactionOutcomes.Outcome.UNKNOWN) return Kind.OUTCOME_UNKNOWN;
            infra |= infrastructure(current);
            unusable |= startsWithAny(current.getMessage(), INTERNAL_CODES);
            json |= current instanceof com.fasterxml.jackson.core.JsonProcessingException;
        }
        if (unusable) return Kind.INTERNAL_FAILURE;
        if (infra) return Kind.INFRA_UNAVAILABLE;
        return json ? Kind.INTERNAL_FAILURE : Kind.REQUEST_FAILED;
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
