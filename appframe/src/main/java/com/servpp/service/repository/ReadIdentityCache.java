package com.servpp.service.repository;

import java.sql.Connection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-invocation read identity cache (APP key {@code readCache: invocation}, default off).
 *
 * <p>Scope: one scenario invocation, the thread that runs it ({@code ParticipantIdentity.execute} opens the scope).
 * A row read by primary key without a lock is kept for the rest of the invocation, so a repeated read of the same row
 * skips the database round trip. Only the invocation's own thread reads and fills the cache; worker threads of a
 * parallel group share the scope only to invalidate it. A table without the key is never looked up or stored, so with
 * the key off the scope stays empty and every call returns at once.
 *
 * <p>Invalidation: every write the repository makes to a table through {@link TableOps} drops that table's rows; a
 * locked read refreshes its row; a rollback of a boundary or savepoint, and a SAGA restore, drop everything. Another
 * invocation has its own scope and never sees these rows. The repository hydrates quantum positions from the
 * ledger after the ordinary row lookup.
 */
public final class ReadIdentityCache {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private static volatile long hits, misses;

    private static final class Scope {
        final Thread owner = Thread.currentThread();
        Map<String, Map<List<?>, TableOps.Row>> tables;
        Map<Connection, Map<String, Map<List<?>, TableOps.Row>>> inserted;
        Map<List<?>, Object> members;
        Map<Object, Boolean> readMembers;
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

    /** Records a member object this invocation read from storage; a rollback does not forget it (the row was read before). */
    static void memberRead(Object member) {
        var scope = CURRENT.get();
        if (scope == null) return;
        synchronized (scope) {
            if (scope.readMembers == null) scope.readMembers = new IdentityHashMap<>();
            scope.readMembers.put(member, Boolean.TRUE);
        }
    }

    /** Forgets that {@code member} was read from storage: its row was deleted, so it is no longer the stored member. */
    static void forgetMemberRead(Object member) {
        var scope = CURRENT.get();
        if (scope == null) return;
        synchronized (scope) { if (scope.readMembers != null) scope.readMembers.remove(member); }
    }

    /** Whether {@code member} was read from storage in this invocation (false outside an invocation scope). */
    static boolean wasMemberRead(Object member) {
        var scope = CURRENT.get();
        if (scope == null) return false;
        synchronized (scope) { return scope.readMembers != null && scope.readMembers.containsKey(member); }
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

    /** Insert images live on the connection that wrote them, even when the APP read cache is off. */
    static boolean tracksInserts() {
        var scope = CURRENT.get();
        return scope != null && scope.owner == Thread.currentThread();
    }

    static boolean hasInsertImages() {
        var scope = CURRENT.get();
        return scope != null && scope.owner == Thread.currentThread() && scope.inserted != null;
    }

    static TableOps.Row inserted(Connection connection, String table, List<?> key) {
        var scope = CURRENT.get();
        if (scope == null || scope.owner != Thread.currentThread()) return null;
        synchronized (scope) {
            if (scope.inserted == null) return null;
            var tables = scope.inserted.get(connection);
            var rows = tables == null ? null : tables.get(table);
            return rows == null ? null : rows.get(key);
        }
    }

    static void inserted(Connection connection, String table, List<?> key, TableOps.Row row) {
        var scope = CURRENT.get();
        if (scope == null || scope.owner != Thread.currentThread()) return;
        synchronized (scope) {
            if (scope.inserted == null) scope.inserted = new IdentityHashMap<>();
            scope.inserted.computeIfAbsent(connection, unused -> new HashMap<>())
                    .computeIfAbsent(table, unused -> new HashMap<>()).put(key, row);
        }
    }

    /** Release rows when the transaction unbinds or hands its connection back to its caller. */
    public static void forgetInserted(Connection connection) {
        var scope = CURRENT.get();
        if (scope == null) return;
        synchronized (scope) {
            if (scope.inserted != null) scope.inserted.remove(connection);
        }
    }

    /** A write to {@code table}: its cached rows are stale. */
    public static void invalidate(String table) {
        var scope = CURRENT.get();
        if (scope == null || scope.tables == null && scope.inserted == null) return;
        synchronized (scope) {
            if (scope.tables != null) scope.tables.remove(table);
            if (scope.inserted != null) scope.inserted.values().forEach(tables -> tables.remove(table));
        }
    }

    /** An insert can change the invocation read cache while leaving earlier successful inserts intact. */
    static void invalidateReads(String table) {
        var scope = CURRENT.get();
        if (scope == null) return;
        synchronized (scope) {
            if (scope.tables != null) scope.tables.remove(table);
        }
    }

    /** Anything may have changed (rollback, rollback to a savepoint, restore). */
    public static void invalidateAll() {
        var scope = CURRENT.get();
        if (scope == null) return;
        synchronized (scope) {
            if (scope.tables != null) scope.tables.clear();
            if (scope.inserted != null) scope.inserted.clear();
        }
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
