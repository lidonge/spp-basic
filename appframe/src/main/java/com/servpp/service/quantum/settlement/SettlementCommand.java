package com.servpp.service.quantum.settlement;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Netted, conserved mutations under one idempotent key. {@code requestTimeMicros} is the time (epoch microseconds) the ORIGINAL request was
 * first issued (minted with the key, never refreshed by a retry); the service rejects a request older than its
 * idempotency validity period. Empty = unknown, the service then does not check.
 */
public record SettlementCommand(SettlementKey key, Optional<String> originalRequestKey,
                                String resourceName, AtomicGroupShape shape,
                                List<QuantumMutation> mutations, List<AmountTransfer> transfers,
                                OptionalLong requestTimeMicros) {
    public enum AtomicGroupShape { NONE, ONE_TO_MANY, MANY_TO_ONE, NETTED }

    /** A command of fixed legs only. */
    public SettlementCommand(SettlementKey key, Optional<String> originalRequestKey, String resourceName,
                             AtomicGroupShape shape, List<QuantumMutation> mutations) {
        this(key, originalRequestKey, resourceName, shape, mutations, List.of(), OptionalLong.empty());
    }

    /** A command without a request time. */
    public SettlementCommand(SettlementKey key, Optional<String> originalRequestKey, String resourceName,
                             AtomicGroupShape shape, List<QuantumMutation> mutations, List<AmountTransfer> transfers) {
        this(key, originalRequestKey, resourceName, shape, mutations, transfers, OptionalLong.empty());
    }

    public SettlementCommand {
        transfers = transfers == null ? List.of() : List.copyOf(transfers);
        requestTimeMicros = requestTimeMicros == null ? OptionalLong.empty() : requestTimeMicros;
        key = Values.required(key, "key");
        originalRequestKey = Values.required(originalRequestKey, "originalRequestKey");
        if (originalRequestKey.isPresent()) {
            String original = Values.text(originalRequestKey.get(), "originalRequestKey");
            if (original.equals(key.requestKey())) {
                throw new IllegalArgumentException("reversal requestKey must differ from originalRequestKey");
            }
            originalRequestKey = Optional.of(original);
        }
        resourceName = Values.text(resourceName, "resourceName");
        shape = Values.required(shape, "shape");
        if (mutations == null || mutations.size() < 2) {
            throw new IllegalArgumentException("settlement command requires at least two mutations");
        }
        mutations = List.copyOf(mutations);
        Set<LogicalQuantumKey> seen = new HashSet<>();
        BigDecimal net = BigDecimal.ZERO;
        for (QuantumMutation mutation : mutations) {
            if (!seen.add(mutation.key())) {
                throw new IllegalArgumentException("mutations must be netted per logical key: " + mutation.key());
            }
            net = net.add(mutation.deltaValue());
        }
        Set<LogicalQuantumKey> referenced = new HashSet<>();
        for (AmountTransfer transfer : transfers) {
            if (originalRequestKey.isPresent()) throw new IllegalArgumentException("a reversal carries the applied deltas, not transfers");
            referenced.add(transfer.from());
            referenced.add(transfer.to());
            referenced.addAll(transfer.operands().values());
        }
        for (LogicalQuantumKey named : referenced)
            if (!seen.contains(named)) throw new IllegalArgumentException("a transfer names a position without a mutation: " + named);
        for (QuantumMutation mutation : mutations)
            if (mutation.deltaValue().signum() == 0 && !referenced.contains(mutation.key()))
                throw new IllegalArgumentException("delta must not be zero; zero-net quantities drop out");
        if (net.signum() != 0) {
            throw new IllegalArgumentException("mutations are not conserved: " + net.stripTrailingZeros().toPlainString());
        }
        AtomicGroupShape derived = deriveShape(mutations);
        // With transfers the netted shape is only known after evaluation, so the declared one is a placeholder.
        if (transfers.isEmpty() && shape != derived) {
            throw new IllegalArgumentException("shape " + shape + " does not match netted shape " + derived);
        }
    }

    public boolean isReversal() {
        return originalRequestKey.isPresent();
    }

    /** The shape implied by the netted mutations. */
    public static AtomicGroupShape deriveShape(List<QuantumMutation> mutations) {
        if (mutations.size() == 2) {
            return AtomicGroupShape.NONE;
        }
        long contributors = mutations.stream().filter(mutation -> mutation.deltaValue().signum() < 0).count();
        long recipients = mutations.size() - contributors;
        if (contributors == 1 && recipients > 1) {
            return AtomicGroupShape.ONE_TO_MANY;
        }
        if (contributors > 1 && recipients == 1) {
            return AtomicGroupShape.MANY_TO_ONE;
        }
        return AtomicGroupShape.NETTED;
    }

    /** Guard for {@code settle}: a forward command declares no original. */
    public SettlementCommand requireForward() {
        if (isReversal()) {
            throw new IllegalArgumentException("settle must not declare originalRequestKey");
        }
        return this;
    }

    /** Guard for {@code reverse}: a reversal requires the original key. */
    public SettlementCommand requireReversal() {
        if (!isReversal()) {
            throw new IllegalArgumentException("reversal requires originalRequestKey");
        }
        return this;
    }
}
