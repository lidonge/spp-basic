package com.servpp.service.transaction;

public interface QuantumAccessAdapter {
    /** True only when the implementation enforces caller intervals as part of atomic settlement. */
    default boolean supportsInvocationBounds() { return false; }

    /**
     * True when the settlement store evaluates a balance-dependent transfer amount itself (SERVER_SIDE_AMOUNT).
     * A scenario that needs it fails before any command is sent when this is false; there is no client-side fallback.
     */
    default boolean supportsServerSideAmount() { return false; }

    /**
     * True when the quantum settlement shares the repository's JDBC transaction, so a performer's row can be
     * locked until it ends. A quantum service settles outside that transaction: the existence test of a mapped
     * performer is then a plain read, because a row lock would not outlive or order the remote command.
     */
    default boolean locksRepositoryRows() { return true; }

    default void executeInAccessScope(Runnable action) {
        action.run();
    }

    void commit(TransactionContext context, QuantumEntanglementBoundary boundary);

    default void reverse(TransactionContext context, QuantumEntanglementBoundary boundary) {
        throw new UnsupportedOperationException("Quantum reversal is not supported by this access adapter.");
    }

    default void rollback(TransactionContext context, QuantumEntanglementBoundary boundary) {
        if (boundary != null) {
            boundary.markRolledBack();
        }
    }
}
