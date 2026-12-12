package com.servpp.service.transaction;

import com.servpp.amount.PrefabArtifact;
import com.servpp.amount.PrefabRegistry;

/**
 * The prefab functions a LOCAL application evaluates itself: the process-wide registry the generated application
 * fills at startup from its compiled {@code prefab} declarations. QService keeps its own registry, filled by
 * {@code spp-basic prefab deploy}; both evaluate the same artifact by name and content hash.
 */
public final class QuantumPrefabs {
    private static final PrefabRegistry LOCAL = new PrefabRegistry();

    private QuantumPrefabs() { }

    public static PrefabRegistry local() { return LOCAL; }

    public static java.math.BigDecimal evaluate(String name, String hash, java.math.BigDecimal... arguments) {
        return LOCAL.find(name, hash).apply(java.util.Arrays.asList(arguments));
    }

    public static java.math.BigDecimal evaluateChecked(String name, String hash, java.math.BigDecimal... arguments) {
        try {
            return com.servpp.calc.CalcNumbers.bounded(evaluate(name, hash, arguments));
        } catch (com.servpp.amount.AmountException failure) {
            if (failure.numericBudget()) throw new ArithmeticException(com.servpp.calc.CalcNumbers.OVERFLOW);
            throw failure;
        }
    }

    /** Registers a compiled artifact; the declared hash must be the hash of the text (idempotent per hash). */
    public static PrefabArtifact register(String canonicalText, String declaredHash) {
        PrefabArtifact artifact = PrefabArtifact.parse(canonicalText);
        if (declaredHash != null && !declaredHash.equals(artifact.hash()))
            throw new IllegalStateException("PREFAB_HASH_MISMATCH: " + artifact.name() + " declares " + declaredHash
                    + " but its text hashes to " + artifact.hash());
        LOCAL.register(artifact);
        return artifact;
    }
}
