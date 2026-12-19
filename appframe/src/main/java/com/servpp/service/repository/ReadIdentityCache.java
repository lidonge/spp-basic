package com.servpp.service.repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-invocation read identity cache (APP key {@code readCache: invocation}, A-450, default off).
 *
 * <p>Scope: one scenario invocation, the thread that runs it ({@code ParticipantIdentity.execute} opens the scope).
 * A row read by primary key without a lock is kept for the rest of the invocation, so a repeated read of the same row
 * skips the database round trip. Only the invocation's own thread reads and fills the cache; worker threads of a
 * parallel group share the scope only to invalidate it. A table without the key is never looked up or stored, so with
 * the key off the scope stays empty and every call returns at once.
 *
 * <p>Invalidation: every write the repository makes to a table through {@link TableOps} drops that table's rows; a
 * locked read refreshes its row; a rollback of a boundary or savepoint, and a SAGA restore, drop everything. Another
 * invocation has its own scope and never sees these rows. Quantum positions are not cached (the repository never
 * selects a table that holds quantum facts).
 */
public final class ReadIdentityCache {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private static volatile long hits, misses;

    private static final class Scope {
        final Thread owner = Thread.currentThread();
        Map<String, Map<List<?>, TableOps.Row>> tables;
        Map<List<?>, Object> members;
    }

    /** All paths to a member in the same participant graph must refer to one instance. */
    static Map<List<?>, Object> memberIdentities() {
        var scope = CURRENT.get();
        if (scope == null) return new HashMap<>();
        synchronized (scope) {
            if (scope.members == null) scope.members = new java.util.concurrent.ConcurrentHashMap<>();
            return scope.members;
        }
    }

    private ReadIdentityCache() { }

    /** Runs one scenario invocation: reads cached inside are dropped when it ends. A nested call joins the open scope. */
    public static void execute(Runnable action) {
        if (CURRENT.get() != null) { action.run(); return; }
        CURRENT.set(new Scope());
        try { action.run(); } finally { CURRENT.remove(); }
    }

    /** A worker of the invocation (parallel group): shares the scope so that its writes invalidate; it never reads the cache. */
    public static Runnable bind(Runnable action) {
        var shared = CURRENT.get();
        if (shared == null) return action;
        return () -> {
            var previous = CURRENT.get(); CURRENT.set(shared);
            try { action.run(); } finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
        };
    }

    public static TableOps.Row get(String table, List<?> key) {
        var scope = CURRENT.get();
        if (scope == null || scope.owner != Thread.currentThread()) return null;
        synchronized (scope) {
            var rows = scope.tables == null ? null : scope.tables.get(table);
            var row = rows == null ? null : rows.get(key);
            if (row != null) hits++; else misses++;
            return row;
        }
    }

    public static void put(String table, List<?> key, TableOps.Row row) {
        var scope = CURRENT.get();
        if (scope == null || scope.owner != Thread.currentThread()) return;
        synchronized (scope) {
            if (scope.tables == null) scope.tables = new HashMap<>();
            scope.tables.computeIfAbsent(table, t -> new HashMap<>()).put(List.copyOf(key), row);
        }
    }

    /** A write to {@code table}: its cached rows are stale. */
    public static void invalidate(String table) {
        var scope = CURRENT.get();
        if (scope == null || scope.tables == null) return;
        synchronized (scope) { scope.tables.remove(table); }
    }

    /** Anything may have changed (rollback, rollback to a savepoint, restore). */
    public static void invalidateAll() {
        var scope = CURRENT.get();
        if (scope == null || scope.tables == null) return;
        synchronized (scope) { scope.tables.clear(); }
    }

    /** Rows held by the open scope of this thread (tests). */
    public static int rows() {
        var scope = CURRENT.get();
        if (scope == null) return 0;
        synchronized (scope) { return scope.tables == null ? 0 : scope.tables.values().stream().mapToInt(Map::size).sum(); }
    }

    /** Cache lookups answered / sent to the database since start (diagnostics and tests). */
    public static long hits() { return hits; }
    public static long misses() { return misses; }
    public static void resetCounters() { hits = 0; misses = 0; }
}
