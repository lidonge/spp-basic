import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class SppScalarSettlement {
    /** {@code capacity} answers its argument, or rejects a balance beyond the declared precision or int/long range. */
    public record Bounds(BigDecimal minimum, BigDecimal maximum, java.util.function.UnaryOperator<BigDecimal> capacity) {
        // The same position is the same bounds: the capacity function is a property of the column, not of the call.
        @Override public boolean equals(Object other) {
            return other instanceof Bounds bounds && java.util.Objects.equals(minimum, bounds.minimum)
                    && java.util.Objects.equals(maximum, bounds.maximum);
        }

        @Override public int hashCode() { return java.util.Objects.hash(minimum, maximum); }
    }

    private record Key(String table, Object row, String attribute) { }

    public static final class Position {
        private final Key key;
        private final int scale;
        private final Bounds bounds;
        private final Supplier<BigDecimal> lock;
        private final BiFunction<BigDecimal, Bounds, Integer> debit;
        private final BiFunction<BigDecimal, Bounds, Integer> credit;
        private final Consumer<BigDecimal> hydrate;
        private Map<Object, Consumer<BigDecimal>> memberHydrators;
        private BigDecimal balance;
        private BigDecimal movement = BigDecimal.ZERO;
        private boolean used;
        private boolean active;
        private final boolean identified;

        private Position(Key key, int scale, Bounds bounds, Supplier<BigDecimal> lock,
                         BiFunction<BigDecimal, Bounds, Integer> debit, BiFunction<BigDecimal, Bounds, Integer> credit,
                         Consumer<BigDecimal> hydrate, boolean identified) {
            this.identified = identified;
            this.key = key;
            this.scale = scale;
            this.bounds = bounds;
            this.lock = lock;
            this.debit = debit;
            this.credit = credit;
            this.hydrate = hydrate;
        }

        private void hydrate(BigDecimal value) {
            if (memberHydrators == null) hydrate.accept(value);
            else memberHydrators.values().forEach(consumer -> consumer.accept(value));
        }
    }

    private final Map<Key, Position> positions = new LinkedHashMap<>();
    private final List<Runnable> journal = new ArrayList<>();

    public static String compositeKey(Object... values) {
        // Use the same object ID encoding as the native transfer journal.
        var encoder = Base64.getUrlEncoder().withoutPadding();
        var key = new StringJoiner(".", "spp-composite:", "");
        for (Object value : values) {
            // An incomplete key names no row; include() keeps it unidentified, so only an executing transfer rejects it.
            if (value == null) return null;
            key.add(encoder.encodeToString(value.toString().getBytes(StandardCharsets.UTF_8)));
        }
        return key.toString();
    }

    public Position include(String table, Object key, String attribute, int scale, Bounds bounds,
                            Supplier<BigDecimal> lock, BiFunction<BigDecimal, Bounds, Integer> debit,
                            BiFunction<BigDecimal, Bounds, Integer> credit, Consumer<BigDecimal> hydrate) {
        // A missing identity is an error only for a transfer that executes (see use): a skipped one needs no player.
        var identity = new Key(table, key == null ? new Object() : key, attribute);
        var position = new Position(identity, scale, bounds, lock, debit, credit, hydrate, key != null);
        if (positions.putIfAbsent(identity, position) != null)
            throw BusinessException.executionFailure("QUANTUM_DUPLICATE_POSITION");
        return position;
    }

    public Position includeMember(Object member, String table, Object key, String attribute, int scale, Bounds bounds,
                                  Supplier<BigDecimal> lock, BiFunction<BigDecimal, Bounds, Integer> debit,
                                  BiFunction<BigDecimal, Bounds, Integer> credit, Consumer<BigDecimal> hydrate) {
        if (key == null) throw BusinessException.executionFailure("QUANTUM_IDENTITY_REQUIRED");
        var identity = new Key(table, key, attribute);
        var position = positions.computeIfAbsent(identity,
                unused -> new Position(identity, scale, bounds, lock, debit, credit, hydrate, true));
        position.active = true;
        if (!position.bounds.equals(bounds))
            throw BusinessException.executionFailure("QUANTUM_DUPLICATE_POSITION");
        if (position.memberHydrators == null) position.memberHydrators = new IdentityHashMap<>();
        position.memberHydrators.putIfAbsent(member, hydrate);
        return position;
    }

    /** Marks the positions of a transfer that will execute: they need an identity, and only they are locked. */
    public void use(Position... used) {
        for (var position : used) {
            if (!position.identified) throw BusinessException.executionFailure("QUANTUM_IDENTITY_REQUIRED");
            position.active = true;
        }
    }

    /**
     * Marks the positions of a transfer whose guard reads a balance and so is decided after the lock; one without
     * an identity stays unlocked and rejects the transfer if it does execute.
     */
    public void useIfIdentified(Position... used) {
        for (var position : used) if (position.identified) position.active = true;
    }

    public void lock() {
        for (var position : ordered()) {
            position.balance = position.lock.get();
            if (position.balance == null) throw new BusinessException("PERSISTENCE_NOT_FOUND");
            position.hydrate(position.balance);
        }
    }

    public void stage(Position source, Position destination, BigDecimal amount, Consumer<BigDecimal> append) {
        if (amount == null || amount.signum() < 0) throw new BusinessException("QUANTUM_TRANSFER_INVALID_AMOUNT");
        if (!source.active || !destination.active) throw BusinessException.executionFailure("QUANTUM_IDENTITY_REQUIRED");
        if (source == destination)
            throw BusinessException.executionFailure("QUANTUM_SELF_TRANSFER");
        var exact = amount.setScale(source.scale, RoundingMode.UNNECESSARY);
        source.movement = source.movement.subtract(exact);
        destination.movement = destination.movement.add(exact);
        source.used = true;
        destination.used = true;
        if (exact.signum() != 0) journal.add(() -> append.accept(exact));
    }

    public void apply() {
        apply(null);
    }

    /**
     * Applies the net movement. {@code constraints} (the update's check(...) list) runs once, after the transfers and
     * before the bounds of the net result, on rows that hold the balances after the update.
     */
    public void apply(Runnable constraints) {
        var ordered = ordered().stream().filter(position -> position.used).toList();
        if (constraints != null) {
            ordered.forEach(position -> position.hydrate(position.balance.add(position.movement)));
            constraints.run();
        }
        for (var position : ordered) {
            var proposed = position.balance.add(position.movement);
            var min = position.bounds.minimum();
            var max = position.bounds.maximum();
            if (min != null && max != null && min.compareTo(max) > 0)
                throw new BusinessException("QUANTUM_INTERVAL_INVALID");
            if (min != null && proposed.compareTo(min) < 0 || max != null && proposed.compareTo(max) > 0)
                throw BusinessException.quantumBound(position.key.attribute(), proposed, min, max);
        }
        // After every bound of the net result: a balance beyond its declared capacity is the caller's amount rejection.
        for (var position : ordered) position.bounds.capacity().apply(position.balance.add(position.movement));
        for (var position : ordered) {
            var operation = position.movement.signum() < 0 ? position.debit : position.credit;
            if (position.movement.signum() != 0 && operation.apply(position.movement.abs(), position.bounds) != 1)
                throw BusinessException.executionFailure("QUANTUM_GUARD_MISMATCH");
        }
        journal.forEach(Runnable::run);
        ordered.forEach(position -> position.hydrate(position.balance.add(position.movement)));
    }

    private List<Position> ordered() {
        return positions.values().stream().filter(value -> value.active).sorted(Comparator.comparing((Position value) -> value.key.table())
                .thenComparing(value -> value.key.row(), SppScalarSettlement::compareKeys)
                .thenComparing(value -> value.key.attribute())).toList();
    }

    @SuppressWarnings("unchecked")
    private static int compareKeys(Object first, Object second) {
        return ((Comparable<Object>) first).compareTo(second);
    }
}
