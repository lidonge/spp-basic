package com.servpp.service.transaction;

/**
 * Match-count checks of a generated {@code pick}. A pick that found no element, or more than one where exactly one
 * was required, rolls the whole transaction back; inside a quantum update the codes are the QUANTUM_MATCH_ ones.
 */
public final class PickMatch {
    private PickMatch() { }

    /** The default pick: exactly one element carries the key values. */
    public static void exactlyOne(int matches, boolean quantum, String collection, Object... keys) {
        if (matches == 1) return;
        throw rejection((quantum ? "QUANTUM_MATCH_" : "PICK_MATCH_") + (matches == 0 ? "MISSING" : "AMBIGUOUS"),
                matches, collection, keys);
    }

    /** pick first / pick last inside a quantum update: several matches are resolved, none is still a rejection. */
    public static void atLeastOne(int matches, String collection, Object... keys) {
        if (matches > 0) return;
        throw rejection("QUANTUM_MATCH_MISSING", matches, collection, keys);
    }

    private static IllegalStateException rejection(String code, int matches, String collection, Object[] keys) {
        StringBuilder detail = new StringBuilder(code).append(": ").append(matches).append(" element(s) of ")
                .append(collection).append(" match");
        for (int i = 0; i + 1 < keys.length; i += 2)
            detail.append(i == 0 ? " " : " and ").append(keys[i]).append('=').append(keys[i + 1]);
        var failure = new IllegalStateException(detail.toString());
        SourceTransactionBoundary.markRollbackOnly(failure);
        return failure;
    }
}
