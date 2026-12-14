package com.servpp.service.quantum.settlement;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;

/**
 * Unified quantum settlement interface, modelled on QService's external contract.
 * Design: sdk-quantum-settlement-interface-v1.
 */
public interface QuantumSettlementService {
    /** The PHY quantumStore name. */
    String name();

    Set<Capability> capabilities();

    /** One phase: apply now. */
    SettlementResponse settle(SettlementCommand command);

    /** New key plus originalRequestKey, carrying the forward deltas (never pre-negated). */
    SettlementResponse reverse(SettlementCommand reversal);

    /** Durable result of any operation under {@code key}. */
    SettlementResponse query(SettlementKey key);

    /** Explicit creation or import of a quantum. */
    ProvisionResponse provision(ProvisionCommand command);

    /** Two phase (TCC). Present only when {@link #capabilities()} contains TWO_PHASE. */
    default SettlementResponse reserve(SettlementCommand command) { throw unsupported("reserve"); }

    default SettlementResponse confirm(SettlementKey reservation) { throw unsupported("confirm"); }

    default SettlementResponse cancel(SettlementKey reservation) { throw unsupported("cancel"); }

    /**
     * The committed value of one quantum, with the version it reflects; empty when it is not provisioned.
     * Present only when {@link #capabilities()} contains COMMITTED_READ.
     */
    default Optional<CommittedValue> read(LogicalQuantumKey key) { throw unsupported("read"); }

    /** Positive committed existence for idempotent opening. A settlement service may already know the position. */
    default boolean isProvisioned(LogicalQuantumKey key) { return read(key).isPresent(); }

    /** A committed value and what it reflects (spaces agreeing / replicas for QService). */
    record CommittedValue(LogicalQuantumKey key, BigDecimal value, String reflects) { }

    /**
     * Whether the application locks repository rows for the quantum part of a command; false for a store that runs
     * in its own process (QService) instead of the application's repository transaction.
     */
    default boolean locksRepositoryRows() { return true; }

    /** Whether the store evaluates amount expressions after the body (QService) instead of the local participant. */
    default boolean evaluatesAmountsInStore() { return false; }

    /**
     * The technical account number (0-based, auto-increment, never reused) the store gave the position when it was
     * provisioned or imported, or -1 when the store does not address positions by number. The application's
     * technical layer asks once per position and carries the number alongside the business key; commands then
     * carry it in {@link QuantumMutation#accountNo()}.
     */
    default long accountNumber(LogicalQuantumKey key, QuantumDefinition definition) { return -1; }

    /** Same-resource atomicity for LOCAL and the central store's own side. */
    default void executeInAccessScope(Runnable action) { action.run(); }

    private UnsupportedOperationException unsupported(String operation) {
        return new UnsupportedOperationException(
                "Quantum settlement service " + name() + " does not support " + operation + ".");
    }

    enum Capability { ONE_PHASE, TWO_PHASE, INVOCATION_BOUNDS, PROVISIONING, SHARED_LOCAL_TRANSACTION, COMMITTED_READ,
        /** The settle reply carries the post-settlement balance of every position the command touched. */
        SETTLE_RETURNS_BALANCES,
        /** A command may carry amount transfers whose expression the store evaluates in its locked step. */
        SERVER_SIDE_AMOUNT }
}
