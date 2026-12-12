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
        final java.util.Set<Object> created = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        final java.util.List<AmountTransferSpec> amounts = new java.util.ArrayList<>();
    }

    private QuantumTransferExecution() { }

    static void bind(QuantumConservationParticipant conservation) {
        Invocation invocation = CURRENT.get();
        if (invocation != null) invocation.conservation = conservation;
    }

    /** True inside a quantum settlement boundary; false on the generated direct path, whose provider settles itself. */
    public static boolean settling() {
        Invocation invocation = CURRENT.get();
        return invocation != null && invocation.conservation != null || com.servpp.service.ngr.QuantumCall.enveloping() != null;
    }

    public static void requireDistinct(Object source, String sourceField, Object destination, String destinationField) {
        var envelope = com.servpp.service.ngr.QuantumCall.enveloping();
        if (envelope != null && CURRENT.get() == null) { envelope.requireDistinct(source, sourceField, destination, destinationField); return; }
        if (!distinct(source, sourceField, destination, destinationField))
            throw rejection("QUANTUM_SELF_TRANSFER: both endpoints resolve to the same quantum position");
    }

    public static boolean distinct(Object source, String sourceField, Object destination, String destinationField) {
        Invocation invocation = CURRENT.get();
        if (invocation == null || invocation.conservation == null) throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        return !invocation.conservation.samePosition(source, sourceField, destination, destinationField);
    }

    public static String traceEndpoint(Object participant, String field) {
        Invocation invocation = CURRENT.get();
        if (invocation == null || invocation.conservation == null) return field;
        return invocation.conservation.traceEndpoint(participant, field);
    }

    private static final java.util.Map<String, com.servpp.amount.AmountExpr> PARSED = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The amount of a transfer that reads balances, lowered by the compiler to its wire expression. The body runs the
     * same expression, with the shared evaluator, on the balances its participants held when the transfer began, so
     * it can go on; that value is provisional. The store that holds the positions evaluates the expression itself, in
     * its locked step, and its result is what is applied: a LOCAL journal in the participant's after-execute (rows
     * already locked), QService in its command. A balance that cannot be evaluated (negative amount, division by zero)
     * leaves a provisional zero here and is rejected by the store with its stable code.
     *
     * @param operands {@code name, participant, field} triples for the {@code $name}s of the expression
     * @param params   {@code name, BigDecimal} pairs for its {@code @name}s
     */
    public static java.math.BigDecimal amount(String expr, Object source, String sourceField, Object destination,
                                              String destinationField, Object[] operands, Object[] params) {
        Invocation invocation = CURRENT.get();
        if (invocation == null || invocation.conservation == null) throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        if (invocation.adapter != null && !invocation.adapter.supportsServerSideAmount())
            throw rejection("QUANTUM_SERVER_SIDE_AMOUNT_UNSUPPORTED");
        com.servpp.amount.AmountExpr parsed = PARSED.computeIfAbsent(expr, com.servpp.amount.AmountExpr::parse);
        var conservation = invocation.conservation;
        var from = conservation.positionOf(source, sourceField);
        var to = conservation.positionOf(destination, destinationField);
        java.util.Map<String, AmountTransferSpec.Position> bound = new java.util.LinkedHashMap<>();
        java.util.Map<String, java.math.BigDecimal> start = new java.util.LinkedHashMap<>();
        for (int i = 0; i < operands.length; i += 3) {
            String name = (String) operands[i];
            bound.put(name, conservation.positionOf(operands[i + 1], (String) operands[i + 2]));
            start.put(name, conservation.startValue(operands[i + 1], (String) operands[i + 2]));
        }
        java.util.Map<String, java.math.BigDecimal> values = new java.util.LinkedHashMap<>();
        for (int i = 0; i < params.length; i += 2) {
            if (params[i + 1] == null) throw new QuantumAmountRejection(com.servpp.amount.AmountException.INVALID_AMOUNT,
                    "parameter " + params[i] + " is null");
            values.put((String) params[i], (java.math.BigDecimal) params[i + 1]);
        }
        boolean self = conservation.aggregatesTransfers() && from.equals(to);
        java.math.BigDecimal provisional;
        try {
            provisional = com.servpp.amount.AmountResolver.resolve(java.util.List.of(new com.servpp.amount.AmountResolver.Transfer(
                    "from", "to", parsed, java.util.Map.copyOf(names(bound)), values)), key -> start.get(key.substring(1)), QuantumPrefabs.local(), -1)
                    .amounts().get(0);
        } catch (com.servpp.amount.AmountException unevaluable) {
            if (self) throw QuantumAmountRejection.of(unevaluable);
            provisional = java.math.BigDecimal.ZERO;
        }
        if (!self) invocation.amounts.add(new AmountTransferSpec(from, to, parsed.canonical(), bound, values, provisional));
        return provisional;
    }

    private static java.util.Map<String, String> names(java.util.Map<String, AmountTransferSpec.Position> bound) {
        java.util.Map<String, String> result = new java.util.LinkedHashMap<>();
        bound.keySet().forEach(name -> result.put(name, "$" + name));
        return result;
    }

    /** The transfers of the running invocation whose amounts the store has yet to evaluate; consumed once. */
    static java.util.List<AmountTransferSpec> takeAmounts() {
        Invocation invocation = CURRENT.get();
        if (invocation == null || invocation.amounts.isEmpty()) return java.util.List.of();
        var taken = java.util.List.copyOf(invocation.amounts);
        invocation.amounts.clear();
        return taken;
    }

    /** True when the settlement store evaluates the amounts after the body (QService); LOCAL evaluates them in the participant. */
    static boolean storeEvaluatesAmounts() {
        Invocation invocation = CURRENT.get();
        return invocation != null && invocation.adapter instanceof SettlementQuantumAccessAdapter settlement
                && settlement.getService().evaluatesAmountsInStore();
    }

    static boolean usesLocalJournal(QuantumJournalStore store) {
        var invocation = CURRENT.get();
        return invocation != null && invocation.adapter instanceof SettlementQuantumAccessAdapter settlement
                && settlement.getService() instanceof JournalQuantumSettlement journal && journal.getJournalStore() == store;
    }

    public static void beforeGraphWrite(Object owner, String field) {
        var invocation = CURRENT.get();
        if (invocation != null && invocation.conservation != null)
            invocation.conservation.beforeGraphWrite(owner, field);
    }

    public static <T> void recordGraphRemoval(java.util.List<T> values, int index, T removed) {
        var invocation = CURRENT.get();
        if (invocation != null && invocation.conservation != null)
            invocation.conservation.recordGraphRemoval(values, index, removed);
        else com.servpp.service.ngr.QuantumGraph.removed(values, index, removed);
    }

    public static java.util.Collection<Object> graphParents(Object member) {
        var invocation = CURRENT.get();
        return invocation == null || invocation.conservation == null ? com.servpp.service.ngr.QuantumGraph.parents(member)
                : invocation.conservation.graphParents(member);
    }

    public static boolean checkpointRing(spp.lib.SppCollection<?> ring) {
        var invocation = CURRENT.get();
        if (invocation == null || invocation.conservation == null) return com.servpp.service.ngr.QuantumGraph.checkpoint(ring);
        return invocation.conservation.checkpointRing(ring);
    }

    public static <T> T created(T owner) {
        Invocation invocation = CURRENT.get();
        if (invocation == null || invocation.conservation == null) throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        invocation.created.add(owner);
        invocation.conservation.initializeGraphMember(owner);
        return owner;
    }

    public static boolean isCreated(Object owner) {
        Invocation invocation = CURRENT.get();
        return invocation != null && invocation.created.contains(owner) || com.servpp.service.ngr.QuantumCall.isCreated(owner);
    }

    public static void openCreated(Object owner, String property, String type, String group) {
        Invocation invocation = CURRENT.get();
        if (invocation == null || invocation.conservation == null) throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        if (!isCreated(owner)) throw rejection("QUANTUM_TRANSFER_CREATED_OWNER_REQUIRED");
        if (DeclaredTransactionContext.currentMode() != TransactionMode.LOCAL
                || !(invocation.adapter instanceof SettlementQuantumAccessAdapter settlement)
                || !(settlement.getService() instanceof JournalQuantumSettlement))
            throw rejection("QUANTUM_TRANSFER_CREATED_REQUIRES_LOCAL_JDBC");
        invocation.conservation.openCreated(owner, type, property, group);
    }

    /** Stages fixed amounts from one checked calculate against the locked start snapshot. */
    public static final class CheckedTransfers {
        private record Endpoint(Object owner, String field, int precision, int scale) { }
        private record Delta(Endpoint endpoint, java.math.BigDecimal amount) { }
        private final java.util.Map<AmountTransferSpec.Position, Delta> deltas = new java.util.LinkedHashMap<>();

        public void stage(com.servpp.calc.CalcBudget budget, java.math.BigDecimal amount,
                          Object source, String sourceField, int sourcePrecision, int sourceScale,
                          Object destination, String destinationField, int destinationPrecision, int destinationScale) {
            QuantumConstraintProvider.check(amount != null && amount.signum() >= 0, "QUANTUM_TRANSFER_INVALID_AMOUNT");
            if (amount.signum() == 0) return;
            var conservation = conservation();
            var debit = conservation.positionOf(source, sourceField);
            var credit = conservation.positionOf(destination, destinationField);
            if (debit.equals(credit)) return;
            budget.transfer();
            com.servpp.calc.CalcNumbers.storage(amount, sourcePrecision, sourceScale, true);
            com.servpp.calc.CalcNumbers.storage(amount, destinationPrecision, destinationScale, true);
            add(debit, new Endpoint(source, sourceField, sourcePrecision, sourceScale), amount.negate());
            add(credit, new Endpoint(destination, destinationField, destinationPrecision, destinationScale), amount);
        }

        private void add(AmountTransferSpec.Position position, Endpoint endpoint, java.math.BigDecimal amount) {
            deltas.merge(position, new Delta(endpoint, amount),
                    (previous, next) -> new Delta(previous.endpoint(), previous.amount().add(next.amount())));
        }

        public void apply() {
            if (deltas.isEmpty()) return;
            var conservation = conservation();
            var values = new java.util.LinkedHashMap<AmountTransferSpec.Position, java.math.BigDecimal>();
            for (var entry : deltas.entrySet()) {
                var delta = entry.getValue();
                if (delta.amount().signum() == 0) continue;
                var endpoint = delta.endpoint();
                var value = conservation.startValue(endpoint.owner(), endpoint.field()).add(delta.amount());
                values.put(entry.getKey(), com.servpp.calc.CalcNumbers.storage(value, endpoint.precision(), endpoint.scale(), false));
            }
            values.forEach((position, value) -> {
                var endpoint = deltas.get(position).endpoint();
                conservation.applyCheckedValue(endpoint.owner(), endpoint.field(), value);
            });
            if (!values.isEmpty()) applied();
        }

        private static QuantumConservationParticipant conservation() {
            Invocation invocation = CURRENT.get();
            if (invocation == null || invocation.conservation == null) throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
            return invocation.conservation;
        }
    }

    public static void applied() {
        var envelope = com.servpp.service.ngr.QuantumCall.enveloping();
        if (envelope != null && CURRENT.get() == null) { envelope.applied(); return; }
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
            if ((invocation.conservation == null || !invocation.conservation.aggregatesTransfers())
                    && (!invocation.applied || boundary.recordCount() == previousRecords))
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
