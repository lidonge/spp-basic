package com.servpp.service.transaction;

import com.servpp.service.ngr.QuantumCall;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Test double of what the generator emits for a quantum update (NGR S1): the before-value of each declared position
 * (synchronised from the local journal when it holds the positions), the booking into the transaction ledger after
 * the body, and the conservation check at commit. Hand-written test services use it in place of generated code.
 */
final class LedgerTestParticipant extends ObjectSnapshotTransactionParticipant {
    private record Position(String group, String attribute, Supplier<? extends Number> reader, int argument, String property) { }

    private final List<Position> positions = new ArrayList<>();
    private final List<BigDecimal> before = new ArrayList<>();

    LedgerTestParticipant(String resourceId) { super(resourceId); }

    LedgerTestParticipant conserve(String group, String attribute, Supplier<? extends Number> reader) {
        positions.add(new Position(group, attribute, reader, -1, null));
        return this;
    }

    LedgerTestParticipant conserveArgument(int argument, String group, String attribute, String property) {
        positions.add(new Position(group, attribute, null, argument, property));
        return this;
    }

    static List<QuantumConservationRecord> getRecords(TransactionContext context) { return QuantumCall.records(context); }

    @Override public void beforeExecute(TransactionContext context) {
        var call = QuantumCall.open();
        before.clear();
        for (Position position : positions) {
            if (position.argument() >= 0 && call.syncs()) {
                BigDecimal current = call.current(position.attribute(), "GLOBAL", read(position));
                if (current != null) write(position, current);
            }
        }
        super.beforeExecute(context);
        for (Position position : positions) before.add(read(position));
    }

    @Override public void afterExecute(TransactionContext context) {
        super.afterExecute(context);
        var call = QuantumCall.open();
        for (int i = 0; i < positions.size(); i++) {
            Position position = positions.get(i);
            Object owner = position.argument() >= 0 ? getArguments()[position.argument()] : null;
            call.book(position.group(), position.attribute(), "GLOBAL", owner, position.property(), before.get(i), read(position),
                    false, value -> write(position, value));
        }
    }

    @Override public void commit(TransactionContext context) {
        super.commit(context);
        QuantumCall.validate(context);
    }

    private BigDecimal read(Position position) {
        Object value = position.reader() != null ? position.reader().get() : property(getArguments()[position.argument()], position.property());
        return QuantumCall.decimal(value);
    }

    private static Object property(Object owner, String property) {
        try {
            var field = owner.getClass().getDeclaredField(property);
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private void write(Position position, BigDecimal value) {
        if (position.argument() < 0) return;
        Object owner = getArguments()[position.argument()];
        try {
            var field = owner.getClass().getDeclaredField(position.property());
            field.setAccessible(true);
            Class<?> type = field.getType();
            field.set(owner, type == int.class || type == Integer.class ? (Object) value.intValueExact()
                    : type == long.class || type == Long.class ? (Object) value.longValueExact() : value);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
}
