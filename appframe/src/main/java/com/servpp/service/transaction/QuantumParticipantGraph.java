package com.servpp.service.transaction;

import com.servpp.service.repository.ObjectPropertyAccess;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** The declared participant graph of a LOCAL quantum update. */
final class QuantumParticipantGraph {
    private static final String LOCKED = QuantumParticipantGraph.class.getName() + ".locked";
    private static final java.util.concurrent.locks.ReentrantLock LOCK = new java.util.concurrent.locks.ReentrantLock();

    static void acquire(TransactionContext context) {
        context.getOrCreateAttribute(LOCKED, () -> {
            LOCK.lock();
            return true;
        });
    }

    static void release(TransactionContext context) {
        if (Boolean.TRUE.equals(context.getAttribute(LOCKED))) LOCK.unlock();
    }

    private record Type(String name, List<String> quantum, List<String> children, List<String> keys) { }
    private final Map<Class<?>, Type> types = new LinkedHashMap<>();
    private final List<Runnable> undo = new ArrayList<>();
    private final Map<Object, Set<String>> positions = new IdentityHashMap<>();
    private final Set<Object> arrayMembers = Collections.newSetFromMap(new IdentityHashMap<>());

    void define(Class<?> type, List<String> quantum, List<String> children, List<String> keys) {
        types.put(type, new Type(type.getSimpleName(), quantum, children, keys));
    }

    String objectId(Object owner) {
        var type = types.get(owner.getClass());
        if (type == null || type.keys().isEmpty()) throw new IllegalStateException(
                "STRUCTURED_QUANTUM_REQUIRES_APP_PRIMARY_KEY: " + owner.getClass().getSimpleName());
        var key = new ArrayList<String>();
        for (String property : type.keys()) {
            Object part = ObjectPropertyAccess.read(owner, property);
            if (part == null || part.toString().isBlank())
                throw new IllegalStateException("STRUCTURED_QUANTUM_REQUIRES_KEY_VALUE: " + type.name() + "." + property);
            key.add(part.toString());
        }
        return key.size() == 1 ? key.getFirst() : com.servpp.service.repository.CompositeObjectId.encode(key);
    }

    List<String> quantumProperties(Object owner) {
        var type = types.get(owner.getClass());
        return type == null ? List.of() : type.quantum();
    }

    void snapshot(Object[] arguments, BiConsumer<Object, String> register) {
        undo.clear();
        positions.clear();
        scan(arguments, true, register);
    }

    void includeNewMembers(Object[] arguments, BiConsumer<Object, String> register) {
        var discovered = new ArrayList<Map.Entry<Object, String>>();
        scan(arguments, false, (object, attribute) -> discovered.add(Map.entry(object, attribute)));
        for (var entry : discovered) {
            Object object = entry.getKey();
            if (arrayMembers.contains(object) && QuantumTransferExecution.isCreated(object))
                register.accept(object, entry.getValue());
            else {
                String attribute = entry.getValue();
                positions.get(object).remove(attribute.substring(attribute.indexOf('.') + 1));
            }
        }
    }

    void rollback() {
        for (int i = undo.size() - 1; i >= 0; i--) undo.get(i).run();
    }

    private void scan(Object[] arguments, boolean capture, BiConsumer<Object, String> register) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        arrayMembers.clear();
        for (Object argument : arguments) visit(argument, capture, register, seen);
    }

    private void visit(Object value, boolean capture, BiConsumer<Object, String> register, Set<Object> seen) {
        if (value == null || !seen.add(value)) return;
        if (value instanceof List<?> items) {
            if (capture) snapshotList(items);
            arrayMembers.addAll(items);
            items.forEach(item -> visit(item, capture, register, seen));
            return;
        }
        Type type = types.get(value.getClass());
        if (type == null) return;
        if (capture) snapshotFields(value);
        var properties = positions.computeIfAbsent(value, ignored -> new java.util.HashSet<>());
        for (String property : type.quantum()) {
            if (properties.add(property)) register.accept(value, type.name() + "." + property);
        }
        for (String child : type.children()) visit(ObjectPropertyAccess.read(value, child), capture, register, seen);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void snapshotList(List<?> values) {
        var before = new ArrayList<>(values);
        undo.add(() -> {
            if (before.size() == values.size()
                    && java.util.stream.IntStream.range(0, before.size()).allMatch(i -> before.get(i) == values.get(i))) return;
            List target = values;
            target.clear();
            target.addAll(before);
        });
    }

    private void snapshotFields(Object participant) {
        for (Class<?> type = participant.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())
                        || Modifier.isTransient(field.getModifiers())) continue;
                field.setAccessible(true);
                try {
                    Object before = field.get(participant);
                    undo.add(() -> {
                        try { field.set(participant, before); }
                        catch (IllegalAccessException failure) { throw new IllegalStateException(failure); }
                    });
                } catch (IllegalAccessException failure) {
                    throw new IllegalStateException(failure);
                }
            }
        }
    }
}
