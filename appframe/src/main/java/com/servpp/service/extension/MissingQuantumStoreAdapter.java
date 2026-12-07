package com.servpp.service.extension;

import com.servpp.service.transaction.QuantumAccessAdapter;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.TransactionContext;

/**
 * The quantum access adapter of a PHY quantum store whose implementation is in a closed module that is not on the
 * classpath (for example {@code quantumService}). Loading the catalog succeeds so that readiness can be inspected;
 * every quantum operation fails with the "requires spp-distributed" error.
 */
public final class MissingQuantumStoreAdapter implements QuantumAccessAdapter {
    private final String feature;

    public MissingQuantumStoreAdapter(String feature) { this.feature = feature; }

    public UnsupportedOperationException failure() { return DistributedExtensions.required(feature); }

    @Override public boolean locksRepositoryRows() { return false; }

    @Override public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { throw failure(); }

    @Override public void reverse(TransactionContext context, QuantumEntanglementBoundary boundary) { throw failure(); }
}
