package com.servpp.service.repository;

import com.servpp.service.runtime.WireMappedEnum;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.QuantumFactLedger;
import java.math.BigDecimal;
import java.util.*;

/** Ordinary snapshots exclude quantum facts; reads hydrate those facts from the chosen ledger. */
final class QuantumRepositoryFacts {
    private final ObjectMapper mapper;
    private final QuantumFactLedger ledger;
    private final java.util.function.Function<String, TableOps> tables;
    private final JdbcQuantumOpeningTasks openingTasks;
    private final Map<String, Set<String>> attributes = new HashMap<>();

    QuantumRepositoryFacts(ObjectMapper mapper, QuantumFactLedger ledger,
                           java.util.function.Function<String, TableOps> tables, Collection<String> attributeIds, JdbcObjectSnapshotStore store) {
        this.mapper = mapper; this.ledger = ledger; this.tables = tables;
        openingTasks = ledger.getDataSource() != null && ledger.getDataSource() == store.getDataSource() ? null
                : new JdbcQuantumOpeningTasks(store, ledger, tables);
        recoverOpenings();
        for (String id : attributeIds) {
            int separator = id.lastIndexOf('.');
            if (separator <= 0) throw new IllegalArgumentException("QUANTUM_ATTRIBUTE_PATH_REQUIRED");
            attributes.computeIfAbsent(id.substring(0, separator), ignored -> new HashSet<>())
                    .add(id.substring(separator + 1));
        }
    }

    /** The quantum facts by business type, which ordinary stored images leave to the ledger. */
    Map<String, Set<String>> attributes() { return attributes; }

    /** The committed value of one quantum fact from the ledger reads use; empty when the type has no such fact or it was never opened. */
    Optional<BigDecimal> current(String type, String id, String property) {
        if (!attributes.getOrDefault(type, Set.of()).contains(property)) return Optional.empty();
        return ledger.findCurrentValue(type + "." + property, id);
    }

    void initialize(String type, String id, Object value) {
        for (String property : attributes.getOrDefault(type, Set.of())) {
            if (com.servpp.service.transaction.CreatedQuantumPositions.initialize(ledger, type + "." + property, id, value))
                continue;
            Object number = ObjectPropertyAccess.read(value, property);
            // Ordinary insert establishes a zero ledger fact when the entrance omits it.
            if (number == null) number = BigDecimal.ZERO;
            if (!(number instanceof Number)) throw new IllegalStateException("QUANTUM_INITIAL_VALUE_REQUIRED");
            if (com.servpp.service.runtime.TestFixtureContext.isActive()) {
                ledger.replaceFixtureValue(type + "." + property, id, new BigDecimal(number.toString()));
                continue;
            }
            if (new BigDecimal(number.toString()).signum() == 0) {
                if (openingTasks == null) ledger.initializeZeroValueIfAbsent(type + "." + property, id);
                else openingTasks.enqueue(type, id, type + "." + property);
            } else if (com.servpp.service.runtime.DatabaseInitializationContext.isActive())
                ledger.initializeValueIfAbsent(type + "." + property, id, new BigDecimal(number.toString()));
            else ledger.insertInitialValue(type + "." + property, id, new BigDecimal(number.toString()));
        }
    }

    void recoverOpenings() { if (openingTasks != null) openingTasks.recover(); }

    void hydrate(String type, String id, Object value) {
        hydrate(type, id, value, false);
    }

    void hydrate(String type, String id, Object value, boolean allowAbsentLedgerFact) {
        recoverOpenings();
        hydrate(type, id, value, Collections.newSetFromMap(new IdentityHashMap<>()), allowAbsentLedgerFact);
    }

    private void hydrate(String type, String id, Object value, Set<Object> seen, boolean allowAbsentLedgerFact) {
        if (value == null || simple(value) || !seen.add(value)) return;
        {
            if (value instanceof Iterable<?> values) { values.forEach(item -> hydrate(null, null, item, seen, allowAbsentLedgerFact)); return; }
            if (value.getClass().isArray()) {
                for (int i = 0; i < java.lang.reflect.Array.getLength(value); i++) hydrate(null, null, java.lang.reflect.Array.get(value, i), seen, allowAbsentLedgerFact);
                return;
            }
            String actualType = type == null ? value.getClass().getSimpleName() : type;
            Set<String> quantum = attributes.getOrDefault(actualType, Set.of());
            Set<String> snapshots = snapshotProperties(actualType);
            String identity = quantum.isEmpty() ? id : id == null ? identity(actualType, value) : id;
            String[] properties = com.servpp.service.ngr.ModelFacts.properties(value);
            // All quantum facts of this object are read together (one statement on a JDBC ledger).
            java.util.Map<String, BigDecimal> ledgerValues = Map.of();
            if (!quantum.isEmpty()) {
                List<String> ids = new ArrayList<>();
                for (String property : properties)
                    if (quantum.contains(property) && !snapshots.contains(property)) ids.add(actualType + "." + property);
                if (!ids.isEmpty()) ledgerValues = ledger.findCurrentValues(ids, identity);
            }
            for (String property : properties) {
                if (snapshots.contains(property)) continue;
                if (quantum.contains(property)) {
                    var model = (com.servpp.service.ngr.SppModel) value;
                    Class<?> target = model.sppType(property);
                    BigDecimal number = Optional.ofNullable(ledgerValues.get(actualType + "." + property))
                            .orElseGet(() -> {
                                if (openingTasks != null && openingTasks.pending(actualType, identity,
                                        actualType + "." + property)) return BigDecimal.ZERO;
                                if (allowAbsentLedgerFact && !target.isPrimitive()) return null;
                                throw new IllegalStateException("QUANTUM_FACT_NOT_PROVISIONED");
                            });
                    Object converted = number == null ? null : target == java.math.BigInteger.class ? number.toBigIntegerExact()
                            : target == BigDecimal.class ? number : mapper.convertValue(number, target);
                    model.sppSet(property, converted);
                } else hydrate(null, null, com.servpp.service.ngr.ModelFacts.get(value, property), seen, allowAbsentLedgerFact);
            }
        }
    }

    private Set<String> snapshotProperties(String type) {
        TableOps table = tables.apply(type);
        return table == null ? Set.of() : new HashSet<>(List.of(table.snapshotFacts()));
    }

    private String identity(String type, Object value) {
        TableOps table = tables.apply(type);
        if (table == null) throw new IllegalStateException("QUANTUM_IDENTITY_MAPPING_REQUIRED");
        if (!table.objectKeyed() && table.platformKeyed()) return "singleton";
        List<String> keys = new ArrayList<>();
        for (Object key : table.keyFacts(value)) {
            if (key == null || key.toString().isBlank()) throw new IllegalStateException("QUANTUM_FACT_IDENTITY_REQUIRED");
            keys.add(key.toString());
        }
        if (keys.isEmpty()) throw new IllegalStateException("QUANTUM_FACT_IDENTITY_REQUIRED");
        return keys.size() == 1 ? keys.get(0) : CompositeObjectId.encode(keys);
    }

    private boolean simple(Object value) {
        return value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof Character || value instanceof Enum<?> || value instanceof WireMappedEnum || value.getClass().getName().startsWith("java.time.");
    }
}
