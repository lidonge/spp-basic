package com.servpp.service.quantum.order;

import com.servpp.service.numeric.ExactNumbers;
import com.servpp.service.numeric.NumericAdapters;
import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.QuantumInvocationBounds;
import com.servpp.service.transaction.SourceTransactionBoundary;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Called by generated {@code quantum order} services. Sends the command to the unit's port and tracks it to the end of the transaction. */
public final class QuantumOrderExecution {
    private record Pending(QuantumOrderPort port, String key) { }
    private static final ThreadLocal<Map<String, Pending>> PENDING = ThreadLocal.withInitial(HashMap::new);
    private QuantumOrderExecution() { }

    public static OrderResult limit(String unit, OrderCommand.Space space, OrderCommand.Position pay, OrderCommand.Position receive,
                                    OrderCommand.Bounds bound, BigDecimal qty, BigDecimal price, String tif,
                                    BigDecimal makerRate, BigDecimal takerRate) {
        String key = key(unit);
        return submit(unit, key, new OrderCommand.Limit(unit, key, space, pay, receive, bound, qty, price, tif, makerRate, takerRate));
    }

    public static OrderResult market(String unit, OrderCommand.Space space, OrderCommand.Position pay, OrderCommand.Position receive,
                                     OrderCommand.Bounds bound, BigDecimal budget, BigDecimal qty, BigDecimal takerRate) {
        String key = key(unit);
        return submit(unit, key, new OrderCommand.Market(unit, key, space, pay, receive, bound, budget, qty, takerRate));
    }

    public static OrderResult cancel(String unit, OrderCommand.Space space, String orderId, String principal) {
        String key = key(unit);
        return submit(unit, key, new OrderCommand.Cancel(unit, key, space, orderId, principal));
    }

    /** The call-site bound of {@code participant.property}, as the engine takes it. */
    public static OrderCommand.Bounds payBound(Object participant, String property) {
        var bound = QuantumInvocationBounds.find(participant, property);
        if (bound == null) throw new IllegalStateException("ORDER_BOUNDS_MISSING: " + property);
        return new OrderCommand.Bounds(decimal(bound.minimum(), bound.adapter()), decimal(bound.maximum(), bound.adapter()));
    }

    public static String text(Object value) { return value == null ? null : value.toString(); }

    public static BigDecimal decimal(Number value) { return value == null ? null : ExactNumbers.decimal(value); }

    public static String enumName(Object value) { return value instanceof Enum<?> member ? member.name() : text(value); }

    private static BigDecimal decimal(Object value, com.servpp.service.numeric.NumericAdapter<?> adapter) {
        if (value == null) return null;
        if (adapter != null) return NumericAdapters.toDecimal(value, adapter);
        return value instanceof BigDecimal decimal ? decimal : ExactNumbers.decimal((Number) value);
    }

    private static String transaction() {
        var context = DefaultTransactionManager.getLastContext();
        return context == null ? UUID.randomUUID().toString() : context.getId();
    }
    private static String key(String unit) { return transaction() + ":" + unit; }

    private static OrderResult submit(String unit, String key, OrderCommand command) {
        String transaction = transaction();
        var pending = PENDING.get();
        if (pending.containsKey(transaction)) {
            SourceTransactionBoundary.rejectCurrent("ORDER_SINGLE_PER_TRANSACTION");
        }
        var port = QuantumOrderPorts.require(unit);
        try {
            var result = port.submit(command);
            pending.put(transaction, new Pending(port, key));
            return result;
        } catch (OrderRejectedException rejected) {
            SourceTransactionBoundary.rejectCurrent(rejected.code());
            throw rejected;
        }
    }

    /** Ends the order of the transaction on its port; a no-op for a transaction that placed none. */
    static void complete(String transaction, boolean commit) {
        var pending = PENDING.get().remove(transaction);
        if (pending == null) return;
        if (commit) pending.port().commit(pending.key()); else pending.port().rollback(pending.key());
    }
}
