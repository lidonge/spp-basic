package com.servpp.service.ngr;

import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.QuantumConservationRecord;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.QuantumInvocationBounds;
import com.servpp.service.transaction.QuantumParticipantResults;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionContext;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/**
 * NGR S1: the per-call state of one generated quantum update (ledger entries only). Everything that used to be decided
 * from metadata (which attributes, which endpoints, which identity, which order, which bounds) is emitted into the
 * service as constants and straight-line code; this class only holds the arguments' before-values, books the movements
 * into the transaction's ledger and checks conservation. Interim (until S2 passes the open transaction explicitly):
 * the transaction context and the journal store are the ones of the running managed transaction.
 */
public final class QuantumCall {
    private static final String LEDGER = QuantumCall.class.getName() + ".ledger";
    private static volatile BiPredicate<String, String> performerLookup;

    private final TransactionContext context;
    private final QuantumEntanglementBoundary boundary;
    private final JdbcQuantumJournalStore store;

    private QuantumCall(TransactionContext context, JdbcQuantumJournalStore store) {
        this.context = context; this.boundary = context.getQuantumEntanglementBoundary(); this.store = store;
    }

    /** Interim bridge: the runtime's existence test (row lock) of a played performer, installed with the runtime. */
    public static void bindPerformerLookup(BiPredicate<String, String> lookup) { performerLookup = lookup; }

    public static QuantumCall open() {
        TransactionContext context = DefaultTransactionManager.getLastContext();
        if (context == null || context.getQuantumEntanglementBoundary() == null)
            throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        var manager = DefaultTransactionManager.getInstance();
        JdbcQuantumJournalStore jdbc = context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore s
                && manager.getQuantumAccessAdapter().locksRepositoryRows() ? s : null;
        return new QuantumCall(context, jdbc);
    }

    public boolean syncs() { return store != null; }

    /** The existence test of a played position: it locks the performer row. */
    public boolean exists(String type, String id) {
        var lookup = performerLookup;
        if (lookup == null) throw new IllegalStateException("QUANTUM_PLAY_LOOKUP_UNAVAILABLE");
        return lookup.test(type, id);
    }

    /**
     * The value the position holds now (this transaction's pending value, else the locked store value; an absent
     * position is opened at {@code held}), or null when the store has none or settles elsewhere.
     */
    public BigDecimal current(String attributeId, String objectId, BigDecimal held) {
        if (store == null) return null;
        Optional<BigDecimal> value = pendingValue(context, attributeId, objectId);
        if (value.isEmpty()) value = store.findOrOpenForUpdate(attributeId, objectId, held);
        return value.orElse(null);
    }

    /** Books the movement of one position (before, after, the bounds of the call site) into the transaction ledger. */
    public void book(String group, String attributeId, String objectId, Object participant, String property, BigDecimal before,
                     BigDecimal after, boolean openedHere, Consumer<BigDecimal> writer) {
        var bound = QuantumInvocationBounds.find(participant, property);
        var record = new QuantumConservationRecord(group, attributeId, objectId, before, after.subtract(before), after,
                bound == null ? null : decimalOrNull(bound.minimum()), bound == null ? null : decimalOrNull(bound.maximum()));
        ledger(context).add(record);
        QuantumParticipantResults.register(context, participant, property, attributeId, objectId, writer);
        if (openedHere) boundary.addOpening(attributeId, objectId);
        boundary.addRecord(record);
    }

    /** The commit-time conservation check of the groups this call moved. */
    public void conserve() {
        java.util.Map<String, BigDecimal> deltas = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (QuantumConservationRecord record : ledger(context)) {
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
    }

    /** Undo for the request objects: the quantum properties return to what they held before the call, on rollback. */
    public void restoreOnRollback(Runnable restore) {
        DefaultTransactionManager.getInstance().onRollback(cause -> restore.run());
    }

    public static void requireDistinct(String attributeA, String idA, String attributeB, String idB) {
        if (attributeA.equals(attributeB) && idA.equals(idB))
            throw rejection("QUANTUM_SELF_TRANSFER: both endpoints resolve to the same quantum position");
    }

    public static void check(boolean condition, String code) {
        if (!condition) throw rejection(code);
    }

    /** A pending (uncommitted) value of this transaction for a position: the last booked after-value. */
    public static Optional<BigDecimal> pendingValue(TransactionContext context, String attributeId, String objectId) {
        if (context == null) return Optional.empty();
        List<QuantumConservationRecord> records = ledger(context);
        for (int i = records.size() - 1; i >= 0; i--) {
            var record = records.get(i);
            if (record.getAttributeId().equals(attributeId) && record.getObjectId().equals(objectId))
                return Optional.of(record.getAfterValue());
        }
        return Optional.empty();
    }

    /** The key text of a position: the value, or the global position when null or blank. */
    public static String key(Object value) {
        if (value == null) return null;
        String text = value.toString();
        return text.isBlank() ? null : text;
    }

    public static String keyOr(Object value, String fallback) {
        String key = key(value);
        return key == null ? fallback : key;
    }

    public static String composite(Object... values) {
        List<String> parts = new ArrayList<>(values.length);
        for (Object value : values) {
            if (value == null || value.toString().isBlank()) return null;
            parts.add(value.toString());
        }
        return parts.size() == 1 ? parts.get(0) : com.servpp.service.repository.CompositeObjectId.encode(parts);
    }

    /** A quantum property as a decimal; unset counts as zero. */
    public static BigDecimal decimal(Object value) {
        if (value == null) return BigDecimal.ZERO;
        if (value instanceof BigDecimal decimal) return decimal;
        if (value instanceof BigInteger integer) return new BigDecimal(integer);
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
            return BigDecimal.valueOf(((Number) value).longValue());
        if (value instanceof Number number) return BigDecimal.valueOf(number.doubleValue());
        throw new IllegalStateException("Quantum property is not a number");
    }

    private static BigDecimal decimalOrNull(Object bound) { return bound == null ? null : QuantumInvocationBounds.decimal(bound); }

    @SuppressWarnings("unchecked")
    private static List<QuantumConservationRecord> ledger(TransactionContext context) {
        return context.getOrCreateAttribute(LEDGER, ArrayList::new);
    }

    private static IllegalStateException rejection(String code) {
        var failure = new IllegalStateException(code);
        SourceTransactionBoundary.markRollbackOnly(failure);
        return failure;
    }
}
