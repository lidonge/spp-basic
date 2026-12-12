package com.servpp.service.runtime;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Memo of a pure reflective lookup keyed by (class, name), including the "absent" answer. Reflection results such as
 * {@code Class.getMethod} (which copies method arrays and throws for a miss) never change for a loaded class, so the
 * lookup is done once per class and name; entries die with the class.
 */
public final class ClassMemo<V> {
    private final ClassValue<ConcurrentHashMap<String, Optional<V>>> memo = new ClassValue<>() {
        @Override protected ConcurrentHashMap<String, Optional<V>> computeValue(Class<?> type) { return new ConcurrentHashMap<>(); }
    };

    public V get(Class<?> type, String name, Function<String, V> lookup) {
        var byName = memo.get(type);
        var found = byName.get(name);
        if (found == null) {
            found = Optional.ofNullable(lookup.apply(name));
            var previous = byName.putIfAbsent(name, found);
            if (previous != null) found = previous;
        }
        return found.orElse(null);
    }
}
