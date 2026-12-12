package com.servpp.service.repository;

import com.servpp.service.runtime.WireMappedEnum;

import java.lang.reflect.Array;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

public final class CurrentObjectContext {
    private static final ThreadLocal<Deque<Object[]>> CONTEXT =
            ThreadLocal.withInitial(ArrayDeque::new);

    public static Runnable bind(Runnable action) {
        var captured = new ArrayDeque<>(CONTEXT.get());
        return () -> {
            var previous = CONTEXT.get(); CONTEXT.set(new ArrayDeque<>(captured));
            try { action.run(); } finally { CONTEXT.set(previous); }
        };
    }

    private CurrentObjectContext() {
    }

    public static <T> T withObjects(Object[] objects, Supplier<T> supplier) {
        Deque<Object[]> stack = CONTEXT.get();
        stack.push(objects == null ? new Object[0] : objects);
        try {
            return supplier.get();
        } finally {
            stack.pop();
            if (stack.isEmpty()) {
                CONTEXT.remove();
            }
        }
    }

    public static Optional<Object> find(String objectType) {
        if (objectType == null || objectType.isBlank()) {
            return Optional.empty();
        }
        return findCandidate(objectType, null);
    }

    public static Optional<Object> find(String objectType, String objectIdPath) {
        if (objectType == null || objectType.isBlank()) {
            return Optional.empty();
        }
        return findCandidate(objectType, objectIdPath);
    }

    public static List<Object> findAll(String objectType) {
        if (objectType == null || objectType.isBlank()) {
            return List.of();
        }
        List<Object> matches = new ArrayList<>();
        for (Object[] objects : CONTEXT.get()) {
            Map<Object, Boolean> visited = new IdentityHashMap<>();
            for (Object object : objects) {
                find(object, objectType, null, visited, matches);
            }
        }
        return List.copyOf(matches);
    }

    private static Optional<Object> findCandidate(String objectType, String objectIdPath) {
        for (Object[] objects : CONTEXT.get()) {
            Map<Object, Boolean> visited = new IdentityHashMap<>();
            List<Object> matches = new ArrayList<>();
            for (Object object : objects) {
                find(object, objectType, objectIdPath, visited, matches);
            }
            if (matches.size() > 1) {
                throw new IllegalStateException("Current object context for " + objectType
                        + (objectIdPath == null || objectIdPath.isBlank() ? "" : "." + objectIdPath)
                        + " is ambiguous; found " + matches.size() + " candidates.");
            }
            if (matches.size() == 1) {
                return Optional.of(matches.get(0));
            }
        }
        return Optional.empty();
    }

    private static void find(Object value, String objectType, String objectIdPath, Map<Object, Boolean> visited,
                             List<Object> matches) {
        if (value == null || isLeafType(value.getClass()) || visited.put(value, Boolean.TRUE) != null) {
            return;
        }
        Class<?> type = value.getClass();
        if (type.isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                find(Array.get(value, i), objectType, objectIdPath, visited, matches);
            }
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                find(item, objectType, objectIdPath, visited, matches);
            }
            return;
        }
        if (type.getSimpleName().equals(objectType) && hasUsableObjectId(value, objectIdPath)) {
            matches.add(value);
        }
        com.servpp.service.ngr.ModelFacts.each(value, (property, fact) -> find(fact, objectType, objectIdPath, visited, matches));
    }

    private static boolean hasUsableObjectId(Object value, String objectIdPath) {
        if (objectIdPath == null || objectIdPath.isBlank()) {
            return true;
        }
        Object objectId = readPath(value, objectIdPath);
        return objectId != null && !objectId.toString().isBlank();
    }

    private static Object readPath(Object value, String path) {
        Object current = value;
        for (String property : path.split("\\.")) {
            if (current == null) {
                return null;
            }
            current = readProperty(current, property);
        }
        return current;
    }

    private static Object readProperty(Object value, String property) {
        return com.servpp.service.ngr.ModelFacts.readOrNull(value, property);
    }

    private static boolean isLeafType(Class<?> type) {
        return type.isPrimitive()
                || type.isEnum() || WireMappedEnum.class.isAssignableFrom(type)
                || CharSequence.class.isAssignableFrom(type)
                || Number.class.isAssignableFrom(type)
                || Boolean.class == type
                || Character.class == type
                || type.getName().startsWith("java.time.");
    }
}
