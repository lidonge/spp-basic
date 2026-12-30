package com.servpp.service.quantum.settlement;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

/** One of four outcomes, never collapsed; the caller verifies that the identity echoes the request. */
public record SettlementResponse(SettlementKey key, Optional<String> originalRequestKey,
                                 Operation operation, Outcome outcome,
                                 Optional<String> receipt,
                                 Optional<FailureReason> failureReason,
                                 Map<LogicalQuantumKey, BigDecimal> balances,
                                 Map<LogicalQuantumKey, BigDecimal> appliedDeltas) {
    public enum Operation { SETTLE, REVERSE, RESERVE, CONFIRM, CANCEL, QUERY }

    /**
     * SUCCESS: applied now, or already applied under this key.
     * BUSINESS_FAILED: a bound check failed and nothing changed.
     * NOT_RECEIVED: not completed here; a retry under the same key is allowed. Usually nothing was applied. With the
     * reason COORDINATOR_RETIRED a superseded coordinator may already have applied it: retry only with the same key.
     * UNKNOWN: query or wait for recovery; never resend under a new key.
     */
    public enum Outcome { SUCCESS, BUSINESS_FAILED, NOT_RECEIVED, UNKNOWN }

    /**
     * Why a BUSINESS_FAILED (or an unresolved UNKNOWN) happened. Branch on {@code code}, never on
     * {@code message}. {@code quantum} names the logical quantum when the service identified one.
     */
    public record FailureReason(String code, Optional<LogicalQuantumKey> quantum, String message) {
        public FailureReason {
            code = Values.text(code, "code");
            quantum = Values.required(quantum, "quantum");
            message = message == null ? "" : message;
        }

        public static FailureReason of(String code, String message) {
            return new FailureReason(code, Optional.empty(), message);
        }
    }

    /**
     * No balances: the service returns none (no capability, a query, or a failed command). {@code appliedDeltas} is
     * the net delta the service applied to each touched position, present only for a command that carried transfers.
     */
    public SettlementResponse(SettlementKey key, Optional<String> originalRequestKey,
                              Operation operation, Outcome outcome, Optional<String> receipt,
                              Optional<FailureReason> failureReason) {
        this(key, originalRequestKey, operation, outcome, receipt, failureReason, Map.of(), Map.of());
    }

    public SettlementResponse(SettlementKey key, Optional<String> originalRequestKey,
                              Operation operation, Outcome outcome, Optional<String> receipt,
                              Optional<FailureReason> failureReason, Map<LogicalQuantumKey, BigDecimal> balances) {
        this(key, originalRequestKey, operation, outcome, receipt, failureReason, balances, Map.of());
    }

    public SettlementResponse {
        balances = balances == null ? Map.of() : Map.copyOf(balances);
        appliedDeltas = appliedDeltas == null ? Map.of() : Map.copyOf(appliedDeltas);
        key = Values.required(key, "key");
        originalRequestKey = Values.required(originalRequestKey, "originalRequestKey");
        operation = Values.required(operation, "operation");
        outcome = Values.required(outcome, "outcome");
        receipt = Values.required(receipt, "receipt");
        failureReason = Values.required(failureReason, "failureReason");
    }

    /** Verifies the echo of the request identity and operation. */
    public void requireIdentity(SettlementCommand command, Operation expected) {
        if (!key.equals(command.key())
                || !originalRequestKey.equals(command.originalRequestKey())
                || operation != expected) {
            throw new IllegalStateException("Settlement response identity mismatch");
        }
    }
}
