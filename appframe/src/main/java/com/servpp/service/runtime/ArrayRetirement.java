package com.servpp.service.runtime;

import com.servpp.calc.RingList;
import com.servpp.service.transaction.QuantumTransferExecution;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** Tracks changes during an atomic service and retires affected members bottom-up. */
public final class ArrayRetirement implements AutoCloseable {
    private static final ThreadLocal<ArrayRetirement> CURRENT = new ThreadLocal<>();
    private final ArrayRetirement previous;
    private final Set<Object> touched;
    private final List<Object> changes;
    private final Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Consumer<Object>> children = new ArrayList<>();
    private final List<Predicate<Object>> conditions = new ArrayList<>();

    private ArrayRetirement() {
        previous = CURRENT.get();
        touched = previous == null ? Collections.newSetFromMap(new IdentityHashMap<>()) : previous.touched;
        changes = previous == null ? new ArrayList<>() : previous.changes;
        CURRENT.set(this);
    }

    public static ArrayRetirement open() { return new ArrayRetirement(); }

    @Override public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }

    public static void beforeWrite(Object owner, String property) {
        QuantumTransferExecution.beforeGraphWrite(owner, property);
        touch(owner);
    }

    public static void touch(Object value) {
        var scope = CURRENT.get();
        if (scope != null) scope.mark(value);
    }

    private void mark(Object value) {
        if (value != null && touched.add(value)) {
            changes.add(value);
            QuantumTransferExecution.graphParents(value).forEach(this::mark);
        }
    }

    public <T, E> void array(Class<T> owner, String property, Function<T, List<E>> getter,
                             BiConsumer<T, List<E>> setter) {
        children.add(value -> {
            if (!owner.isInstance(value)) return;
            var participant = owner.cast(value);
            var elements = getter.apply(participant);
            var retained = retain(elements);
            if (retained != elements) {
                com.servpp.service.ngr.QuantumGraph.undo(participant, property, () -> setter.accept(participant, elements));
                beforeWrite(participant, property);
                setter.accept(participant, retained);
            }
        });
    }

    public <T, E> void child(Class<T> owner, Function<T, E> getter) {
        children.add(value -> {
            if (owner.isInstance(value)) visit(getter.apply(owner.cast(value)));
        });
    }

    public <T> void condition(Class<T> type, Predicate<T> condition, Predicate<T> canRemove) {
        conditions.add(value -> {
            if (!type.isInstance(value) || !condition.test(type.cast(value))) return false;
            ParticipantCollections.requireRemovable(type.cast(value), canRemove);
            return true;
        });
    }

    public void visit(Object participant) {
        if (participant != null && visited.add(participant))
            children.forEach(child -> child.accept(participant));
    }

    public <T> void visitArray(List<T> values) {
        if (values == null || values.isEmpty()) return;
        for (int change = 0; change < changes.size(); change++) {
            Object candidate = changes.get(change);
            if (!shouldRetire(values, candidate)) continue;
            if (values instanceof spp.lib.SppCollection<T> ring) {
                QuantumTransferExecution.checkpointRing(ring);
                ring.removeIdentity(candidate);
            } else {
                for (int index = 0; index < values.size(); index++) {
                    if (values.get(index) != candidate) continue;
                    T removed = values.remove(index);
                    QuantumTransferExecution.recordGraphRemoval(values, index, removed);
                    break;
                }
            }
        }
    }

    private <T> List<T> retain(List<T> values) {
        if (values == null || values.isEmpty()) return values;
        List<T> retained = values;
        for (int index = 0; index < changes.size(); index++) {
            Object candidate = changes.get(index);
            if (shouldRetire(retained, candidate)) retained = ParticipantCollections.retire(retained, candidate);
        }
        return retained;
    }

    private boolean shouldRetire(List<?> values, Object candidate) {
        if (!ParticipantCollections.containsIdentity(values, candidate)) return false;
        visit(candidate);
        return conditions.stream().anyMatch(condition -> condition.test(candidate));
    }
}
