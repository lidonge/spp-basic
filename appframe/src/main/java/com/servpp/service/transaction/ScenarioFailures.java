package com.servpp.service.transaction;

import java.util.Arrays;
import java.util.List;

/**
 * Failure facts of a scenario catch; recovery and rethrow decisions remain in the source scene. The generator writes
 * the declared facts fields with typed setters (NGR S7): {@code code} always, {@code message}, {@code kind},
 * {@code transactionOutcome} and {@code suppressedCodes} when the failure model declares them.
 */
public final class ScenarioFailures {
    private ScenarioFailures() { }

    /** The failure code: the message, or the exception's simple name when there is none. */
    public static String code(Throwable failure) {
        return codeOf(failure);
    }

    public static String kind(Throwable failure) {
        return failure.getClass().getName();
    }

    public static String transactionOutcome(Throwable failure) {
        return TransactionOutcomes.outcome(failure).name();
    }

    public static List<String> suppressedCodes(Throwable failure) {
        return Arrays.stream(failure.getSuppressed()).map(ScenarioFailures::codeOf).toList();
    }

    /** The catch target must hold a participant to describe the failure into. */
    public static <T> T required(T facts) {
        if (facts == null) throw new IllegalStateException("SCENARIO_FAILURE_PARTICIPANT_REQUIRED");
        return facts;
    }

    private static String codeOf(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }
}
