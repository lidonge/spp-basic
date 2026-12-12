package com.servpp.service.straight;

import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.JournalQuantumSettlement;
import com.servpp.service.transaction.QuantumConservationRecord;
import com.servpp.service.transaction.SettlementQuantumAccessAdapter;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Quantum settlement of one transaction block of a generated direct scenario (APP {@code scenarioPath: direct}) on the
 * local JDBC journal store. The generated code of a fixed-amount quantum update locks the positions of a participant
 * here in one statement (in the declared order, opening an absent position), runs the transfer body on the locked
 * values and records each position. The records of the call are then settled together: the call-site bounds are
 * checked on the locked values in record order, and the positions are written in one batch. At commit the conservation
 * check runs and the journal is written. Values and rejections are those of the generic settlement; there is no
 * per-call transaction context, snapshot participant or reflective property access.
 */
public final class StraightQuantum {
    private static final String COMMITTED = "COMMITTED";

    /** A literal bound of a call site: {@code argument} is the provider parameter index of the bounded participant. */
    public record Bound(int argument, String property, BigDecimal minimum, BigDecimal maximum) { }

    private final StraightTx tx;
    private final JdbcQuantumJournalStore store;
    private final String boundaryServiceId;
    private final List<QuantumConservationRecord> records = new ArrayList<>();

    StraightQuantum(StraightTx tx, JdbcQuantumJournalStore store, String boundaryServiceId) {
        this.tx = tx; this.store = store; this.boundaryServiceId = boundaryServiceId;
    }

    JdbcQuantumJournalStore store() { return store; }
    String boundaryServiceId() { return boundaryServiceId; }

    /**
     * The local JDBC journal store that settles the quantum transfers of this deployment on {@code dataSource}, or null
     * when the direct path cannot settle here (another settlement service, or the store keeps its values elsewhere).
     */
    public static JdbcQuantumJournalStore localStore(DataSource dataSource) {
        var manager = DefaultTransactionManager.getInstance();
        if (!(manager.getQuantumJournalStore() instanceof JdbcQuantumJournalStore store) || dataSource == null
                || store.getDataSource() != dataSource) return null;
        var adapter = manager.getQuantumAccessAdapter();
        if (!(adapter instanceof SettlementQuantumAccessAdapter settlement) || !adapter.locksRepositoryRows()
                || !(settlement.getService() instanceof JournalQuantumSettlement journal) || journal.getJournalStore() != store)
            return null;
        return store;
    }

    /** The position identity of a participant keyed by one field: the key text, or the global position when blank. */
    public static String objectId(Object key) {
        if (key == null) return JdbcQuantumJournalStore.DEFAULT_OBJECT_ID;
        String text = key.toString();
        return text.isBlank() ? JdbcQuantumJournalStore.DEFAULT_OBJECT_ID : text;
    }

    /** The decimal of a quantum property; unset counts as zero (the generic conservation reader). */
    public static BigDecimal decimal(Long value) { return value == null ? BigDecimal.ZERO : BigDecimal.valueOf(value); }
    public static BigDecimal decimal(Integer value) { return value == null ? BigDecimal.ZERO : BigDecimal.valueOf(value.longValue()); }
    public static BigDecimal decimal(BigDecimal value) { return value == null ? BigDecimal.ZERO : value; }

    /** A quantum fact of a row read by a direct query step: the stored value, or null when the position is absent. */
    public static Long longValue(java.util.Optional<BigDecimal> value) {
        return value.isEmpty() ? null : value.get().longValueExact();
    }

    /** Locks the positions of one object in the given order (one statement); null entries were absent and opened. */
    public BigDecimal[] lock(String[] attributeIds, String objectId, BigDecimal[] held) {
        try {
            return store.lockOrOpen(tx.connection(), attributeIds, objectId, held);
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot lock or open quantum attribute value", failure);
        }
    }

    /** The bound of the call site for a provider parameter property, or null. */
    public static Bound bound(Bound[] bounds, int argument, String property) {
        if (bounds != null) for (Bound bound : bounds) if (bound.argument() == argument && bound.property().equals(property)) return bound;
        return null;
    }

    /** Records one position of the transfer (before and after value, the bounds of the call site). */
    public void record(String groupId, String attributeId, String objectId, BigDecimal before, BigDecimal after, Bound bound) {
        records.add(new QuantumConservationRecord(groupId, attributeId, objectId, before, after.subtract(before), after,
                bound == null ? null : bound.minimum(), bound == null ? null : bound.maximum()));
        pending++;
    }

    private int pending;

    /** Settles the positions recorded since the last settle (one invocation), in record order. */
    public void settle() {
        try {
            store.settleLocked(tx.connection(), tx.transactionId(), boundaryServiceId,
                    records.subList(records.size() - pending, records.size()));
            pending = 0;
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot settle quantum values", failure);
        }
    }

    /** Conservation check of every group and the journal batch, before the commit of the transaction. */
    void beforeCommit(Connection connection) throws SQLException {
        Map<String, BigDecimal> deltas = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (var record : records) {
            if (!QuantumConservationRecord.isConservedGroup(record.getGroupId())) continue;
            deltas.merge(record.getGroupId(), record.getDeltaValue(), BigDecimal::add);
            counts.merge(record.getGroupId(), 1, Integer::sum);
        }
        for (var entry : deltas.entrySet()) {
            if (counts.getOrDefault(entry.getKey(), 0) < 2)
                throw new IllegalStateException("quantum group " + entry.getKey() + " must contain at least two quantum attributes");
            if (entry.getValue().compareTo(BigDecimal.ZERO) != 0)
                throw new IllegalStateException("quantum group " + entry.getKey() + " is not conserved: " + entry.getValue());
        }
        store.journal(connection, tx.transactionId(), boundaryServiceId, COMMITTED, records);
    }
}
