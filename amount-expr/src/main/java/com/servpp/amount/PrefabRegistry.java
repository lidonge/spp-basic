package com.servpp.amount;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The prefab artifacts deployed into one evaluator (the QService parallel space, or a LOCAL store). Versions of a
 * function coexist; a call names one by content hash. A name that was never deployed is
 * {@code QUANTUM_FUNCTION_UNKNOWN}, a deployed name with another hash {@code QUANTUM_FUNCTION_HASH_MISMATCH}.
 */
public final class PrefabRegistry {
    private final Map<String, Map<String, PrefabArtifact>> byName = new ConcurrentHashMap<>();

    /** Deploys the artifact; redeploying the same content is a no-op. */
    public String register(PrefabArtifact artifact) {
        byName.computeIfAbsent(artifact.name(), key -> new ConcurrentHashMap<>()).putIfAbsent(artifact.hash(), artifact);
        return artifact.hash();
    }

    public PrefabArtifact find(String name, String hash) {
        Map<String, PrefabArtifact> versions = byName.get(name);
        if (versions == null) throw new AmountException(AmountException.FUNCTION_UNKNOWN, name);
        PrefabArtifact artifact = versions.get(hash);
        if (artifact == null) throw new AmountException(AmountException.FUNCTION_HASH_MISMATCH, name + "#" + hash);
        return artifact;
    }

    public boolean isEmpty() { return byName.isEmpty(); }
}
