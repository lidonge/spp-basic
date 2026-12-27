package com.servpp.service.transaction;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public final class BusinessTraceContext {
    /**
     * One request attempt: the root {@link #execute} of a serial, or an entry with another serial nested in it
     * ({@code outer}, entered at {@code outerPath} of it). Nested entries of the same serial and bound branches share it,
     * and so do later entries of the same other serial from the same outer position ({@code inner}), which count on.
     * {@code prefix} qualifies every marker of the scope: empty, or an entry marker and "@" (see
     * {@link #execute(String, String, Supplier)}).
     */
    private record Scope(String serial, Scope outer, String outerPath, String prefix,
                         ConcurrentHashMap<String, AtomicInteger> counters, ConcurrentHashMap<String, Scope> inner) {
        Scope(String serial, Scope outer, String outerPath, String prefix) {
            this(serial, outer, outerPath, prefix, new ConcurrentHashMap<>(), new ConcurrentHashMap<>());
        }
    }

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
     * numbered in bind order, so the markers of a repeated attempt are the same whatever the scheduling. A scope
     * entered under an entry marker other than "#0" prefixes it and "@" ("#1@#0"); the local part never holds "@".
     * Null without a scope.
     */
    public static String nextOccurrence(String identity) {
        Position position = CURRENT.get();
        if (position == null) return null;
        int n = position.scope().counters().computeIfAbsent(position.path() + "#" + identity, key -> new AtomicInteger()).getAndIncrement();
        return position.scope().prefix() + position.path() + "#" + n;
    }

    /** A nested settlement also belongs to the branch that entered its serial. Keep call markers unchanged. */
    static String nextSettlementOccurrence(String namespace) {
        String marker = nextOccurrence("settle:" + namespace);
        if (marker == null) return null;
        for (Scope scope = CURRENT.get().scope(); scope.outer() != null; scope = scope.outer()) {
            if (!scope.outerPath().isEmpty()) marker = scope.outerPath() + ">" + marker;
            // Each intermediate scope has its own counters, even when entered at the root.
            // Lengths distinguish a serial containing separators from a longer chain of entries.
            Scope outer = scope.outer();
            if (outer.outer() != null) {
                String serial = outer.serial();
                marker = serial.length() + ":" + serial + ">" + marker;
                if (!outer.prefix().equals(scope.prefix())) {
                    String prefix = outer.prefix();
                    marker = "@" + prefix.length() + ":" + prefix + ">" + marker;
                }
            }
        }
        return marker;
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
        return execute(globalSerialNumber, null, action);
    }

    /**
     * As {@link #execute(String, Supplier)}, for a scope entered on behalf of a caller elsewhere (an inbound domain
     * call): {@code entry} is the caller's occurrence marker of this entry. A new scope entered under a marker other
     * than "#0" prefixes its markers with it, so two entries of one request never number alike; without a marker, or
     * under "#0", the scope numbers exactly as before. An enclosing scope of the same serial ignores it.
     */
    public static <T> T execute(String globalSerialNumber, String entry, Supplier<T> action) {
        Position previous = CURRENT.get();
        Position next = globalSerialNumber == null || globalSerialNumber.isBlank() ? null : enter(previous, globalSerialNumber, entry);
        set(next);
        try {
            return action.get();
        } finally {
            set(previous);
        }
    }

    /**
     * The nearest enclosing scope of {@code serial} (at the position it was left at), else the scope of {@code serial}
     * entered before from the same position (its count goes on), else a new one.
     */
    private static Position enter(Position previous, String serial, String entry) {
        String prefix = entry == null || entry.isBlank() || entry.equals("#0") ? null : entry + "@";
        if (previous == null) return new Position(new Scope(serial, null, "", prefix == null ? "" : prefix), "");
        String path = previous.path();
        for (Scope scope = previous.scope(); scope != null; scope = scope.outer()) {
            if (scope.serial().equals(serial)) return new Position(scope, path);
            path = path.isEmpty() ? scope.outerPath() : scope.outerPath() + ">" + path;
        }
        Scope outer = previous.scope();
        String own = prefix == null ? outer.prefix() : prefix;
        Scope inner = outer.inner().computeIfAbsent(previous.path() + ">" + own + ">" + serial,
                key -> new Scope(serial, outer, previous.path(), own));
        return new Position(inner, "");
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
