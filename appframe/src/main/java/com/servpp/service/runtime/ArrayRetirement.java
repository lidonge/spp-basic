package com.servpp.service.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** Traverses the declared participant arrays bottom-up before testing a role's retirement condition. */
public final class ArrayRetirement {
    private final Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Consumer<Object>> children = new ArrayList<>();
    private final List<Predicate<Object>> conditions = new ArrayList<>();

    public <T, E> ArrayRetirement array(Class<T> owner, Function<T, List<E>> getter, BiConsumer<T, List<E>> setter) {
        children.add(value -> {
            if (owner.isInstance(value)) {
                var participant = owner.cast(value);
                var elements = getter.apply(participant);
                var retained = retain(elements);
                if (retained != elements) setter.accept(participant, retained);
            }
        });
        return this;
    }

    public <T, E> ArrayRetirement child(Class<T> owner, Function<T, E> getter) {
        children.add(value -> {
            if (owner.isInstance(value)) visit(getter.apply(owner.cast(value)));
        });
        return this;
    }

    public <T> ArrayRetirement condition(Class<T> type, Predicate<T> condition, Predicate<T> canRemove) {
        conditions.add(value -> {
            if (!type.isInstance(value) || !condition.test(type.cast(value))) return false;
            ParticipantCollections.requireRemovable(type.cast(value), canRemove);
            return true;
        });
        return this;
    }

    public void visit(Object participant) {
        if (participant != null && visited.add(participant))
            children.forEach(child -> child.accept(participant));
    }

    public <T> void visitArray(List<T> values) {
        var retained = retain(values);
        if (retained != values) {
            values.clear();
            values.addAll(retained);
        }
    }

    private <T> List<T> retain(List<T> values) {
        if (values == null) return null;
        List<T> retained = new ArrayList<>(values.size());
        for (T value : values) {
            visit(value);
            if (conditions.stream().noneMatch(condition -> condition.test(value))) retained.add(value);
        }
        return values.size() == retained.size() ? values : retained;
    }
}
