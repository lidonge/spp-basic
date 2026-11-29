package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.runtime.QuantumServiceMetadataProvider;

/** Confirms that a generated transfer body ran inside a quantum settlement boundary. */
public final class QuantumTransferExecution {
    private static final ThreadLocal<Invocation> CURRENT = new ThreadLocal<>();
    private static final class Invocation {
        boolean applied;
        QuantumConservationParticipant conservation;
        String service = "";
        String resources = "";
        QuantumAccessAdapter adapter;
    }

    private QuantumTransferExecution() { }

    static void bind(QuantumConservationParticipant conservation) {
        Invocation invocation = CURRENT.get();
        if (invocation != null) invocation.conservation = conservation;
    }

    public static void requireDistinct(Object source, String sourceField, Object destination, String destinationField) {
        Invocation invocation = CURRENT.get();
        if (invocation == null || invocation.conservation == null) throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        if (invocation.conservation.samePosition(source, sourceField, destination, destinationField))
            throw rejection("QUANTUM_SELF_TRANSFER: both endpoints resolve to the same quantum position");
    }

    /** A loop leg is complete: the bounds of both of its positions hold after it. */
    public static void leg(Object source, String sourceField, Object destination, String destinationField) {
        Invocation invocation = CURRENT.get();
        if (invocation == null || invocation.conservation == null) throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        if (invocation.adapter != null && !invocation.adapter.checksLegBoundsLocally()) return;
        try { invocation.conservation.checkLegBounds(source, sourceField, destination, destinationField); }
        catch (QuantumBoundRejection rejected) {
            // The same rejection the settlement raises, found at the leg: it keeps the settlement phase and the service.
            TransactionFailureHandling.recordOrigin(rejected, invocation.service, invocation.resources, "QUANTUM_SETTLEMENT");
            SourceTransactionBoundary.markRollbackOnly(rejected);
            throw rejected;
        }
    }

    public static void applied() {
        Invocation invocation = CURRENT.get();
        if (invocation == null) throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        invocation.applied = true;
    }

    static void execute(Service service, TransactionContext context, QuantumAccessAdapter adapter, Runnable action) {
        if (!(service instanceof QuantumServiceMetadataProvider metadata) || !metadata.hasQuantumTransfers()) {
            action.run();
            return;
        }
        var boundary = context.getQuantumEntanglementBoundary();
        if (boundary == null) throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        int previousRecords = boundary.recordCount();
        Invocation previous = CURRENT.get();
        var invocation = new Invocation();
        invocation.service = service.getName();
        invocation.adapter = adapter;
        invocation.resources = String.join(",", boundary.getResourceIds());
        CURRENT.set(invocation);
        try {
            action.run();
            if (!invocation.applied || boundary.recordCount() == previousRecords)
                throw rejection("QUANTUM_TRANSFER_NOT_APPLIED");
        } finally {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }

    private static IllegalStateException rejection(String code) {
        var failure = new IllegalStateException(code);
        SourceTransactionBoundary.markRollbackOnly(failure);
        return failure;
    }
}
