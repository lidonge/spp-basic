package com.servpp.service.transaction;

import java.util.ArrayDeque;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public final class BusinessTraceContext {
    /**
     * One request attempt: the root {@link #execute} of a serial, or an entry with another serial nested in it
     * ({@code outer}, entered at {@code outerPath} of it). Nested entries of the same serial and bound branches share it,
     * and so do later entries of the same other serial from the same outer position ({@code inner}), which count on.
     * The prefix carries the incoming service path. Each outerPath stores one serial's local branch path.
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
     * A stable marker for this identity, or null outside a scope. Bind order determines the branch path.
     * Dots separate binds within a serial, "~" separates the levels of enclosing serials and ">" marks a return to
     * an ancestor. A level entered from an intermediate serial (neither the outermost scope nor the current one)
     * names that serial in parentheses, e.g. "(MIDDLE)0". The incoming path precedes the local path and occurrence
     * number, e.g. "shop.pay/#0@1~0.0#2". Calls, hosted pushes and settlements all use this one marker.
     */
    public static String nextOccurrence(String identity) {
        Position position = CURRENT.get();
        if (position == null) return null;
        int n = position.scope().counters().computeIfAbsent(position.path() + "#" + identity, key -> new AtomicInteger()).getAndIncrement();
        Scope scope = position.scope();
        return scope.prefix() + ancestors(scope) + position.path() + "#" + n;
    }

    /** The invocation wrapper outside an inbound entry contributes no local level. */
    // Key uniqueness relies on inbound entry strings being unique per attempt (they are real caller markers).
    private static boolean entersOverWrapper(Scope scope) {
        return !scope.prefix().equals(scope.outer().prefix()) && scope.outerPath().isEmpty() && scope.outer().outer() == null;
    }

    private static String ancestors(Scope scope) {
        if (scope.outer() == null) return "";
        var levels = new ArrayDeque<String>();
        boolean qualified = false;
        for (Scope s = scope; s.outer() != null && !entersOverWrapper(s); s = s.outer()) {
            Scope outer = s.outer();
            String level = s.outerPath();
            // Each intermediate scope has its own counters, even when entered at its root: name it, so that entries
            // through different serials never number alike. Escaping keeps a serial from standing for structure.
            if (outer.outer() != null && !entersOverWrapper(outer)) {
                String name = escape(outer.serial());
                if (!outer.prefix().equals(s.prefix())) name += "@" + escape(outer.prefix());
                level = "(" + name + ")" + level;
            }
            levels.addFirst(level);
            qualified |= !level.isEmpty();
        }
        // Preserve empty levels between branches and the current serial, e.g. "1~~#0".
        return qualified ? String.join("~", levels) + "~" : "";
    }

    /** Percent-escape the characters with a meaning in markers and request serials. */
    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ("%()~#@/\\>:".indexOf(c) >= 0) out.append('%').append(String.format("%02X", (int) c));
            else out.append(c);
        }
        return out.toString();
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
     * A qualified entry such as "shop.pay/#0" prefixes occurrences with "shop.pay/#0@" even on
     * the first call. A missing, blank or bare "#0" entry inherits the current prefix. An enclosing
     * scope of the same serial is always reused.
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
