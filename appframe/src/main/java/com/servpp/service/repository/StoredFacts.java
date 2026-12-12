package com.servpp.service.repository;

import com.servpp.service.runtime.WireMappedEnum;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The stored image of a participant (NGR S3): its facts as the repository writes them. The decisions come from the
 * generated tables of the participant's types ({@link TableOps#excludedFacts}, {@link TableOps#snapshotFacts},
 * {@link TableOps#queried}, the role identity and the typed {@link TableOps#referenceKeys}); quantum facts stay with
 * their ledger. The walk over the model reads typed model access ({@link com.servpp.service.ngr.ModelFacts}); JSON
 * snapshot facts are encoded with the repository codec. Nothing here reads the APP catalog.
 */
final class StoredFacts {
    private final Function<String, TableOps> tables;
    private final java.util.function.UnaryOperator<Object> snapshotCodec;
    private final java.util.function.BooleanSupplier referencing;
    private Map<String, Set<String>> quantum;

    StoredFacts(Function<String, TableOps> tables, java.util.function.UnaryOperator<Object> snapshotCodec,
                java.util.function.BooleanSupplier referencing) {
        this.tables = tables;
        this.snapshotCodec = snapshotCodec;
        this.referencing = referencing;
    }

    /** The quantum facts by business type, which the ordinary image leaves to the ledger. */
    void useQuantum(Map<String, Set<String>> attributes) { quantum = attributes; }

    Object of(Object value) {
        Object facts = quantum == null ? value : quantumFree(value, Collections.newSetFromMap(new IdentityHashMap<>()));
        return referencing.getAsBoolean() ? project(facts, value) : facts;
    }

    private Set<String> snapshots(String type) {
        TableOps table = tables.apply(type);
        return table == null ? Set.of() : Set.of(table.snapshotFacts());
    }

    private Object quantumFree(Object value, Set<Object> seen) {
        if (value == null || simple(value)) return value;
        if (!seen.add(value)) throw new IllegalStateException("PERSISTENCE_CYCLIC_FACT_GRAPH_UNSUPPORTED");
        try {
            if (value instanceof Iterable<?> values) {
                List<Object> result = new ArrayList<>(); values.forEach(item -> result.add(quantumFree(item, seen))); return result;
            }
            if (value.getClass().isArray()) {
                List<Object> result = new ArrayList<>();
                for (Object item : RepositoryWrites.members(value)) result.add(quantumFree(item, seen));
                return result;
            }
            if (value instanceof Map<?, ?> values) {
                Map<String, Object> result = new LinkedHashMap<>();
                values.forEach((key, item) -> result.put(key.toString(), quantumFree(item, seen))); return result;
            }
            Map<String, Object> result = new LinkedHashMap<>();
            String type = value.getClass().getSimpleName();
            Set<String> excluded = quantum.getOrDefault(type, Set.of());
            Set<String> snapshots = snapshots(type);
            for (String property : com.servpp.service.ngr.ModelFacts.properties(value))
                if (!excluded.contains(property)) {
                    Object fact = com.servpp.service.ngr.ModelFacts.get(value, property);
                    result.put(property, snapshots.contains(property) ? snapshotCodec.apply(fact) : quantumFree(fact, seen));
                }
            return result;
        } finally { seen.remove(value); }
    }

    /** A stored role carries its own facts and performer identity, never inherited entity facts. */
    @SuppressWarnings("unchecked")
    private Object project(Object facts, Object original) {
        if (facts == null || original == null) return facts;
        if (original instanceof Iterable<?> values) {
            List<Object> originals = new ArrayList<>(); values.forEach(originals::add);
            List<Object> stored = new ArrayList<>(); ((Iterable<?>) facts).forEach(stored::add);
            List<Object> result = new ArrayList<>();
            for (int i = 0; i < stored.size(); i++) result.add(project(stored.get(i), originals.get(i)));
            return result;
        }
        if (simple(original)) return facts;
        Map<String, Object> result;
        if (facts instanceof Map<?, ?> map) result = new LinkedHashMap<>((Map<String, Object>) map);
        else if (facts instanceof com.servpp.service.ngr.SppModel) {
            Map<String, Object> copy = new LinkedHashMap<>();
            com.servpp.service.ngr.ModelFacts.each(facts, copy::put);
            result = copy;
        } else return facts;
        TableOps table = tables.apply(original.getClass().getSimpleName());
        Set<String> snapshots = table == null ? Set.of() : Set.of(table.snapshotFacts());
        if (table != null) for (String excluded : table.excludedFacts()) result.remove(excluded);
        for (var entry : new ArrayList<>(result.entrySet())) {
            if (snapshots.contains(entry.getKey())) continue;
            Object child = ObjectPropertyAccess.read(original, entry.getKey());
            result.put(entry.getKey(), reference(entry.getValue(), child));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private Object reference(Object facts, Object original) {
        if (original == null) return facts;
        if (original instanceof Iterable<?> members && facts instanceof Iterable<?> values) {
            var inputs = members.iterator(); var stored = values.iterator(); List<Object> result = new ArrayList<>();
            while (inputs.hasNext() && stored.hasNext()) result.add(reference(stored.next(), inputs.next()));
            return result;
        }
        if (simple(original)) return facts;
        TableOps table = tables.apply(original.getClass().getSimpleName());
        var role = table == null ? null : table.role();
        if (table != null && role != null && role.independent()) {
            String id = RepositoryParticipantSnapshots.identityOrCreate(original, role.type());
            Object projected = table.queried() ? null : project(facts, original);
            Map<String, Object> retained = projected instanceof Map<?, ?> map ? new LinkedHashMap<>((Map<String, Object>) map) : new LinkedHashMap<>();
            retained.put(ParticipantStoredIdentities.MARKER, Map.of("type", role.type(), "id", id));
            return retained;
        }
        if (table != null && table.queried()) {
            if (table.platformKeyed()) {
                if (role == null || !role.independent()) throw new IllegalStateException("PERSISTENCE_NESTED_PLATFORM_IDENTITY_UNSUPPORTED");
                String id = RepositoryParticipantSnapshots.identityOrCreate(original, role.type());
                return Map.of(ParticipantStoredIdentities.MARKER, Map.of("type", role.type(), "id", id));
            }
            return table.referenceKeys(original);
        }
        return project(facts, original);
    }

    static boolean simple(Object value) {
        return value instanceof String || value instanceof Number || value instanceof Boolean || value instanceof Character
                || value instanceof Enum<?> || value instanceof WireMappedEnum || value.getClass().getName().startsWith("java.time.");
    }
}
