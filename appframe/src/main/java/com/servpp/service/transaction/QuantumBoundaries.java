package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The quantum boundary operations of a LocalTx block's quantum frame ({@link com.servpp.service.ngr.LocalBlocks}): a
 * fresh LOCAL context, settlement of pending local quantum before an ordinary update, conservation check, commit,
 * reversal and release. They need the package's settlement internals, so they live here; they decide nothing from
 * metadata.
 */
public final class QuantumBoundaries {
    private QuantumBoundaries() { }

    /** The quantum store of this thread (the process one unless a hand-written caller bound its own). */
    public static com.servpp.service.ngr.QuantumStores manager() { return com.servpp.service.ngr.QuantumStores.current(); }

    /** The quantum boundary of the last block on this thread, encoded for a later reversal (staged blocks, sagas). */
    public static java.util.Optional<String> committedPayload() {
        return QuantumBoundaryPayloadCodec.encode(com.servpp.service.ngr.QuantumStores.lastContext());
    }

    /** Reverses a committed boundary from its payload; {@code original} (if any) gets the journal's after-values. */
    public static void reverseCommitted(com.servpp.service.ngr.QuantumStores stores, String payload, TransactionContext original) {
        QuantumBoundaryPayloadCodec.DecodedBoundary decoded =
                QuantumBoundaryPayloadCodec.decode(payload, stores.getQuantumJournalStore());
        var adapter = stores.getQuantumAccessAdapter();
        adapter.executeInAccessScope(() -> adapter.reverse(decoded.context(), decoded.boundary()));
        if (original != null) QuantumParticipantResults.refill(original,
                stores.getQuantumJournalStore().findByTransactionId(decoded.context().getId()));
    }

    /** The data source of the local quantum journal when it is JDBC-backed and settled locally, else null. */
    public static javax.sql.DataSource localJournalDataSource() {
        if (manager().getQuantumAccessAdapter() instanceof SettlementQuantumAccessAdapter settlement
                && settlement.getService() instanceof JournalQuantumSettlement local
                && local.getJournalStore() instanceof JdbcQuantumJournalStore jdbc)
            return jdbc.getDataSource();
        return null;
    }

    /** A LOCAL transaction context on {@code resource} with the current journal store. */
    public static TransactionContext newLocalContext(String resource) {
        Map<String, TransactionMode> resources = new LinkedHashMap<>();
        resources.put(resource, TransactionMode.LOCAL);
        return new TransactionContext(resources, manager().getQuantumJournalStore());
    }

    /** A context of a block of {@code mode} on {@code resources} with the current journal store. */
    public static TransactionContext newContext(TransactionMode mode, String[] resources) {
        Map<String, TransactionMode> map = new LinkedHashMap<>();
        for (String resource : resources) map.put(resource, mode);
        return new TransactionContext(map, manager().getQuantumJournalStore());
    }

    public static void enlist(TransactionContext context, String resource) { context.enlistResource(resource, TransactionMode.LOCAL); }

    public static void enlist(TransactionContext context, String resource, TransactionMode mode) { context.enlistResource(resource, mode); }

    public static boolean supportsInvocationBounds() { return manager().getQuantumAccessAdapter().supportsInvocationBounds(); }

    /** Created positions inserted and conservation held. */
    public static void validate(TransactionContext context) {
        CreatedQuantumPositions.requireInserted(context);
        QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
        if (boundary != null) boundary.validateConservation();
    }

    /** Settles pending local quantum on the JDBC journal before an ordinary update of a LOCAL block. */
    /**
     * Whether prepared ordinary updates of a block may be batched by the update scheduler: no quantum record settled
     * in the block and no created position pending (else they run one by one, as the old engine did).
     */
    public static boolean batchable(TransactionContext context) {
        return context.settledQuantumRecords() == 0 && !CreatedQuantumPositions.hasPending(context);
    }

    public static void settleLocal(TransactionContext context, Collection<Service> tracked) {
        if (CreatedQuantumPositions.hasPending(context)) return;
        var adapter = manager().getQuantumAccessAdapter();
        if (DeclaredTransactionContext.currentMode() != TransactionMode.LOCAL
                || !(context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore jdbc)
                || adapter.getClass() != SettlementQuantumAccessAdapter.class
                || !(((SettlementQuantumAccessAdapter) adapter).getService() instanceof JournalQuantumSettlement journal)
                || journal.getJournalStore() != jdbc) return;
        QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
        if (boundary == null || boundary.recordCount() == context.settledQuantumRecords()) return;
        SourceTransactionBoundary.assertCommittable();
        settle(boundary, tracked, () -> jdbc.settlePending(context, boundary));
    }

    /** Settles the boundary (journal rows on the block's connection when the journal is JDBC-backed). */
    public static void commit(TransactionContext context, Collection<Service> tracked) {
        QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
        if (boundary != null && boundary.recordCount() > 0 && DeclaredTransactionContext.currentMode() == TransactionMode.LOCAL
                && context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore jdbc
                && JdbcTransactionScope.currentConnection(jdbc.getDataSource()).isEmpty()) {
            var failure = new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
            SourceTransactionBoundary.markRollbackOnly(failure);
            throw failure;
        }
        var adapter = manager().getQuantumAccessAdapter();
        if (boundary != null) settle(boundary, tracked, () -> adapter.commit(context, boundary));
    }

    /** Reverses the boundary; a failure of the reversal makes the outcome unknown. */
    public static void rollback(TransactionContext context, Throwable cause) {
        try {
            QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
            if (boundary != null) manager().getQuantumAccessAdapter().rollback(context, boundary);
        } catch (RuntimeException | Error rollbackFailure) {
            TransactionOutcomes.record(cause, TransactionOutcomes.Outcome.UNKNOWN);
            if (rollbackFailure != cause) cause.addSuppressed(rollbackFailure);
        }
    }

    /** Releases the settled balances and graph state of the context. */
    public static void close(TransactionContext context) {
        SettledBalances settled = context.getAttribute(SettledBalances.ATTRIBUTE);
        if (settled != null) settled.close();
        com.servpp.service.ngr.QuantumGraph.release(context);
    }

    /** A settlement failure names the tracked update that books the rejected attribute (or the only one) as origin. */
    private static void settle(QuantumEntanglementBoundary boundary, Collection<Service> tracked, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | Error failure) {
            String rejectedAttribute = failure instanceof FailureReasonProvider details ? details.getFailureAttribute() : null;
            List<String> candidates = new ArrayList<>();
            if (tracked != null) synchronized (tracked) {
                for (Service service : tracked) {
                    if (rejectedAttribute != null && !(service instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                            && metadata.getQuantumAttributeIds().contains(rejectedAttribute))) continue;
                    if (!candidates.contains(service.getName())) candidates.add(service.getName());
                }
            }
            TransactionFailureHandling.recordOrigin(failure, candidates.size() == 1 ? candidates.get(0) : "",
                    String.join(",", boundary.getResourceIds()), "QUANTUM_SETTLEMENT");
            throw failure;
        }
    }
}
