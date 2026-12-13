package com.servpp.service.transaction;

import com.servpp.service.ngr.ArgumentRestore;

/**
 * The argument snapshot of a hand-written or non-writing atomic call inside a scenario block: copies the call arguments
 * before the call and restores them in place on rollback ({@link ArgumentRestore}). Generated writing updates register
 * the same restore on their LocalTx instead and use a no-op participant.
 */
public class ObjectSnapshotTransactionParticipant implements ArgumentAwareTransactionParticipant {
    private final String resourceId;
    private Object[] arguments = new Object[0];
    private Runnable restore;

    public ObjectSnapshotTransactionParticipant(String resourceId) {
        this.resourceId = resourceId;
    }

    @Override
    public String getResourceId() {
        return resourceId;
    }

    @Override
    public void setArguments(Object[] arguments) {
        this.arguments = arguments == null ? new Object[0] : arguments;
    }

    protected Object[] getArguments() {
        return arguments;
    }

    @Override
    public void beforeExecute(TransactionContext context) {
        restore = ArgumentRestore.capture(arguments);
    }

    @Override
    public void rollback(TransactionContext context, Throwable cause) {
        if (restore != null) restore.run();
    }
}
