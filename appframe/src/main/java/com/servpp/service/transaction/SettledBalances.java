package com.servpp.service.transaction;

import com.servpp.service.quantum.settlement.LogicalQuantumKey;
import com.servpp.service.quantum.settlement.QuantumMutation;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The balances a transaction's settlement commands produced, taken from the settle replies: the
 * post-settlement balance of each touched position, and the pre-settlement balance derived as
 * post minus the net delta of the command on that position. Several commands of one transaction on
 * the same position keep the first pre and the last post. No read is involved.
 */
public final class SettledBalances {
    static final String ATTRIBUTE = SettledBalances.class.getName();

    private record Entry(BigDecimal before, BigDecimal after) { }

    private final Map<LogicalQuantumKey, Entry> entries = new LinkedHashMap<>();
    private volatile boolean closed;

    /**
     * The transaction is over: later reads on this thread belong to another request and go to the
     * service, so a stale reply value is never served after the transaction that produced it.
     */
    void close() {
        closed = true;
    }

    /**
     * Records one command's reply, where {@code sign} is +1 for a settlement and -1 for a reversal
     * (which carries the forward deltas and applies their negation); a position the reply does not carry is left to the committed read.
     */
    synchronized void record(List<QuantumMutation> mutations, Map<LogicalQuantumKey, BigDecimal> post, int sign) {
        record(mutations, post, Map.of(), sign);
    }

    /** {@code applied} is the net delta the service reports per position when it evaluated amounts; it replaces the fixed one. */
    synchronized void record(List<QuantumMutation> mutations, Map<LogicalQuantumKey, BigDecimal> post,
                             Map<LogicalQuantumKey, BigDecimal> applied, int sign) {
        for (QuantumMutation mutation : mutations) {
            BigDecimal after = post.get(mutation.key());
            if (after == null) {
                entries.remove(mutation.key());
                continue;
            }
            BigDecimal delta = applied.containsKey(mutation.key()) ? applied.get(mutation.key())
                    : applied.isEmpty() ? new BigDecimal(mutation.delta()) : BigDecimal.ZERO;
            BigDecimal before = after.subtract(delta.multiply(BigDecimal.valueOf(sign)));
            Entry earlier = entries.get(mutation.key());
            entries.put(mutation.key(), new Entry(earlier == null ? before : earlier.before(), after));
        }
    }

    public synchronized Optional<BigDecimal> after(LogicalQuantumKey key) {
        Entry entry = closed ? null : entries.get(key);
        return entry == null ? Optional.empty() : Optional.of(entry.after());
    }

    public synchronized Optional<BigDecimal> before(LogicalQuantumKey key) {
        Entry entry = closed ? null : entries.get(key);
        return entry == null ? Optional.empty() : Optional.of(entry.before());
    }

    /** The settled balances of the transaction this thread ran last, or null. */
    static SettledBalances ofLastTransaction() {
        TransactionContext context = com.servpp.service.ngr.QuantumStores.lastContext();
        return context == null ? null : context.getAttribute(ATTRIBUTE);
    }
}
