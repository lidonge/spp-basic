package com.servpp.service.transaction.distributed;

import com.servpp.service.transaction.TransactionMode;

/** Decides how one scenario transaction whose atomic calls span domains is executed. */
public final class DistributedTransactionPlanner {
    public enum Shape {
        /** LOCAL: quantum, the writes of all domains in one JDBC transaction. */
        ONE_LOCAL_TRANSACTION,
        /** Composed (A-042): the quantum command settles first, then the writes of all domains in one local stage; a failure reverses the quantum. */
        QUANTUM_THEN_WRITES,
        /** Distributed: quantum through the conservation service, writes as one AT global transaction, the SAGA layer between them. */
        QUANTUM_THEN_AT_WRITES,
        /** No quantum in the boundary: writes only, local JDBC or AT. */
        WRITES_ONLY_LOCAL,
        WRITES_ONLY_AT
    }

    public record Topology(TransactionMode declaredMode, boolean quantumInvolved, boolean domainsShareJdbcResource,
                           boolean engineHasAt) { }

    public record Refusal(String code) { }

    private DistributedTransactionPlanner() { }

    public static Shape plan(Topology topology) {
        TransactionMode mode = topology.declaredMode();
        if (mode == TransactionMode.LOCAL) {
            if (!topology.domainsShareJdbcResource()) throw new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
            return topology.quantumInvolved() ? Shape.ONE_LOCAL_TRANSACTION : Shape.WRITES_ONLY_LOCAL;
        }
        if (mode == TransactionMode.SAGA || mode == TransactionMode.AT) {
            if (topology.domainsShareJdbcResource()) return topology.quantumInvolved() ? Shape.QUANTUM_THEN_WRITES : Shape.WRITES_ONLY_LOCAL;
            if (!topology.engineHasAt()) throw new IllegalStateException("DISTRIBUTED_REQUIRES_AT_ENGINE");
            return topology.quantumInvolved() ? Shape.QUANTUM_THEN_AT_WRITES : Shape.WRITES_ONLY_AT;
        }
        throw new IllegalStateException("DISTRIBUTED_MODE_UNSUPPORTED: " + mode);
    }
}
