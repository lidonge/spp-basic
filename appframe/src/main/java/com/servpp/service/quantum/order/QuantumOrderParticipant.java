package com.servpp.service.quantum.order;

import com.servpp.service.transaction.TransactionContext;
import com.servpp.service.transaction.TransactionParticipant;

/** Completes the order of a source transaction on the port: commit with the transaction, rollback with its failure. */
public final class QuantumOrderParticipant implements TransactionParticipant {
    private final String resourceId;
    public QuantumOrderParticipant(String resourceId) { this.resourceId = resourceId; }
    @Override public String getResourceId() { return resourceId; }
    @Override public void commit(TransactionContext context) { QuantumOrderExecution.complete(context.getId(), true); }
    @Override public void rollback(TransactionContext context, Throwable cause) { QuantumOrderExecution.complete(context.getId(), false); }
}
