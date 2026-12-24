package com.servpp.service.transaction;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public final class BusinessTraceContext {
    /**
     * One request attempt: the root {@link #execute} of a serial, or an entry with another serial nested in it
     * ({@code outer}, entered at {@code outerPath} of it). Nested entries of the same serial and bound branches share it.
     */
    private record Scope(String serial, Scope outer, String outerPath, ConcurrentHashMap<String, AtomicInteger> counters) { }

    /** Where a thread runs in a scope: {@code path} names the bound branch ("" the root, "1", "1.0", ...). */
    private record Position(Scope scope, String path) { }

    private static final ThreadLocal<Position> CURRENT = new ThreadLocal<>();

    private BusinessTraceContext() {
    }

    public static Optional<String> currentGlobalSerialNumber() {
        Position position = CURRENT.get();
        return position == null ? Optional.empty() : Optional.of(position.scope().serial());
    }

    /**
     * A deterministic occurrence marker of {@code identity} in the current root scope: the bound-branch path plus the
     * number of earlier occurrences of {@code identity} on that path ("#0", "#1", "1#0", "1.0#2", ...). Branches are
     * numbered in bind order, so the markers of a repeated attempt are the same whatever the scheduling. Null without
     * a scope.
     */
    public static String nextOccurrence(String identity) {
        Position position = CURRENT.get();
        if (position == null) return null;
        int n = position.scope().counters().computeIfAbsent(position.path() + "#" + identity, key -> new AtomicInteger()).getAndIncrement();
        return position.path() + "#" + n;
    }

    /**
     * Copy the business request identity to a worker without copying database transaction state. The branch is
     * numbered here, on the calling thread, in bind order.
     */
    public static Runnable bind(Runnable action) {
        Position current = CURRENT.get();
        if (current == null) return () -> run(null, action);
        int index = current.scope().counters().computeIfAbsent(current.path() + "/bind", key -> new AtomicInteger()).getAndIncrement();
        Position branch = new Position(current.scope(), current.path().isEmpty() ? Integer.toString(index) : current.path() + "." + index);
        return () -> run(branch, action);
    }

    public static <T> T execute(String globalSerialNumber, Supplier<T> action) {
        Position previous = CURRENT.get();
        Position next = globalSerialNumber == null || globalSerialNumber.isBlank() ? null : enter(previous, globalSerialNumber);
        set(next);
        try {
            return action.get();
        } finally {
            set(previous);
        }
    }

    /** The nearest enclosing scope of {@code serial} (at the position it was left at), else a new one. */
    private static Position enter(Position previous, String serial) {
        if (previous == null) return new Position(new Scope(serial, null, "", new ConcurrentHashMap<>()), "");
        String path = previous.path();
        for (Scope scope = previous.scope(); scope != null; scope = scope.outer()) {
            if (scope.serial().equals(serial)) return new Position(scope, path);
            path = path.isEmpty() ? scope.outerPath() : scope.outerPath() + ">" + path;
        }
        return new Position(new Scope(serial, previous.scope(), previous.path(), new ConcurrentHashMap<>()), "");
    }

    private static void run(Position position, Runnable action) {
        Position previous = CURRENT.get();
        set(position);
        try {
            action.run();
        } finally {
            set(previous);
        }
    }

    private static void set(Position position) {
        if (position == null) CURRENT.remove();
        else CURRENT.set(position);
    }
}
