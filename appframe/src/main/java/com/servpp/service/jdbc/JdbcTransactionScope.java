package com.servpp.service.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;

import javax.sql.DataSource;

import com.servpp.service.ngr.LocalTx;

public final class JdbcTransactionScope {
    private static final ThreadLocal<Map<Connection, java.util.List<Runnable>>> AFTER_COMMIT =
            ThreadLocal.withInitial(IdentityHashMap::new);

    /** Technical follow-up work runs only after the owning JDBC scope has committed and unbound. */
    public static void afterCommit(DataSource source, Runnable action) {
        Connection connection = currentConnection(source).orElseThrow(
                () -> new IllegalStateException("AFTER_COMMIT_REQUIRES_JDBC_SCOPE"));
        AFTER_COMMIT.get().computeIfAbsent(connection, ignored -> new java.util.ArrayList<>()).add(action);
    }

    private static final ThreadLocal<Map<DataSource, Connection>> CURRENT = new ThreadLocal<>();
    /** The owning {@link LocalTx} of each bound connection it published (joined boundaries hand restores to it). */
    private static final ThreadLocal<Map<DataSource, LocalTx>> OWNERS = new ThreadLocal<>();
    private static final ThreadLocal<java.util.Set<Connection>> NESTED_RESOURCES = new ThreadLocal<>();
    private static void requireNestedResource(Connection connection) {
        var resources = NESTED_RESOURCES.get();
        if (resources != null && !resources.contains(connection))
            throw new IllegalStateException("TRANSACTION_NESTED_NEW_RESOURCE_UNSUPPORTED");
    }

    /** A borrowed connection is never committed by a worker; JDBC access shares one owner lock. */
    public static Runnable bindWorker(Runnable action) {
        var shared = CURRENT.get();
        var owners = OWNERS.get();
        var nested = NESTED_RESOURCES.get();
        var followups = AFTER_COMMIT.get();
        return () -> {
            Runnable bound = () -> {
                var previous = CURRENT.get(); var previousNested = NESTED_RESOURCES.get();
                var previousFollowups = AFTER_COMMIT.get(); var previousOwners = OWNERS.get();
                if (shared == null) CURRENT.remove(); else CURRENT.set(shared);
                if (owners == null) OWNERS.remove(); else OWNERS.set(owners);
                if (nested == null) NESTED_RESOURCES.remove(); else NESTED_RESOURCES.set(nested);
                AFTER_COMMIT.set(followups);
                try { action.run(); }
                finally {
                    if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
                    if (previousOwners == null) OWNERS.remove(); else OWNERS.set(previousOwners);
                    if (previousNested == null) NESTED_RESOURCES.remove(); else NESTED_RESOURCES.set(previousNested);
                    AFTER_COMMIT.set(previousFollowups);
                }
            };
            if (shared == null) bound.run(); else synchronized (shared) { bound.run(); }
        };
    }

    private JdbcTransactionScope() {
    }

    public static Optional<Connection> currentConnection(DataSource dataSource) {
        Map<DataSource, Connection> scope = CURRENT.get();
        if (scope == null || !scope.containsKey(dataSource)) {
            return Optional.empty();
        }
        return Optional.of(scope.get(dataSource));
    }
    public static java.util.List<Connection> currentConnections() {
        Map<DataSource, Connection> scope = CURRENT.get();
        if (scope == null) return java.util.List.of();
        var unique = java.util.Collections.newSetFromMap(new IdentityHashMap<Connection, Boolean>());
        unique.addAll(scope.values());
        return java.util.List.copyOf(unique);
    }

    public static void suspend(Runnable action) {
        Map<DataSource, Connection> previous = CURRENT.get();
        var owners = OWNERS.get();
        var resources = NESTED_RESOURCES.get();
        CURRENT.remove(); OWNERS.remove(); NESTED_RESOURCES.remove();
        try { action.run(); }
        finally {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
            if (owners == null) OWNERS.remove(); else OWNERS.set(owners);
            if (resources == null) NESTED_RESOURCES.remove(); else NESTED_RESOURCES.set(resources);
        }
    }

    /**
     * Runs {@code action} with only {@code owners} bound as this thread's connections (the others suspended): boundaries
     * opened in it on those data sources join them. The bindings are dropped again afterwards; the owners stay open.
     */
    public static void resume(java.util.Collection<LocalTx> owners, Runnable action) {
        suspend(() -> {
            for (LocalTx owner : owners) bind(owner.dataSource(), owner);
            action.run();
        });
    }

    /** All resources must already belong to the enclosing JDBC boundary. */
    public static void withSavepoints(Runnable action) {
        var baselines = com.servpp.service.repository.RepositoryParticipantSnapshots.checkpoint();
        var restores = LocalTx.mark();
        Map<Connection, java.sql.Savepoint> points = new IdentityHashMap<>();
        Map<Connection, Runnable> cacheSavepoints = new IdentityHashMap<>();
        Map<Connection,Integer> callbacks = new IdentityHashMap<>();
        for (var entry : AFTER_COMMIT.get().entrySet()) callbacks.put(entry.getKey(),entry.getValue().size());
        Throwable primary = null;
        var previousResources = NESTED_RESOURCES.get();
        try {
            for (Connection connection : currentConnections()) {
                points.put(connection, connection.setSavepoint());
                cacheSavepoints.put(connection, com.servpp.service.repository.SharedReadCaches.agreedSavepoint(connection));
            }
            if (points.isEmpty()) throw new IllegalStateException("TRANSACTION_NESTED_REQUIRES_JDBC_SCOPE");
            NESTED_RESOURCES.set(points.keySet());
            action.run();
        } catch (SQLException | RuntimeException | Error failure) {
            primary = failure;
            restores.rewind(failure);
            com.servpp.service.repository.RepositoryParticipantSnapshots.restore(baselines);
            AFTER_COMMIT.get().forEach((connection,actions) -> {
                int retained = callbacks.getOrDefault(connection,0);
                if (actions.size()>retained) actions.subList(retained,actions.size()).clear();
            });
            for (var entry : points.entrySet()) {
                com.servpp.service.repository.ReadIdentityCache.invalidateAll();
                try {
                    entry.getKey().rollback(entry.getValue());
                    cacheSavepoints.get(entry.getKey()).run();
                }
                catch (SQLException | RuntimeException | Error undo) {
                    if (undo != failure) failure.addSuppressed(undo);
                    com.servpp.service.transaction.TransactionOutcomes.record(failure,
                        com.servpp.service.transaction.TransactionOutcomes.Outcome.UNKNOWN);
                }
            }
            if (failure instanceof SQLException sql) throw new IllegalStateException("TRANSACTION_SAVEPOINT_FAILED", sql);
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw (Error) failure;
        } finally {
            if (previousResources == null) NESTED_RESOURCES.remove(); else NESTED_RESOURCES.set(previousResources);
            for (var entry : points.entrySet()) {
                try { entry.getKey().releaseSavepoint(entry.getValue()); }
                catch (SQLException | RuntimeException | Error cleanup) {
                    if (primary != null) { if (cleanup != primary) primary.addSuppressed(cleanup); }
                    else throw new IllegalStateException("TRANSACTION_SAVEPOINT_RELEASE_FAILED", cleanup);
                }
            }
        }
    }

    /**
     * A caller that owns the transaction passed to {@link #withConnection} calls this right after its own commit: the
     * tables the S++ work wrote are invalidated in their shared read caches. Agreed caches start their agreement only
     * here, after the commit. Harmless when called twice or when nothing was written.
     */
    public static void afterCallerCommit(Connection connection) {
        com.servpp.service.repository.ReadIdentityCache.forgetInserted(connection);
        com.servpp.service.repository.SharedReadCaches.callerCommitted(connection);
    }

    /** The caller rolled back its own transaction: forgets what the S++ work wrote in it. */
    public static void afterCallerRollback(Connection connection) {
        com.servpp.service.repository.ReadIdentityCache.forgetInserted(connection);
        com.servpp.service.repository.SharedReadCaches.callerRolledBack(connection);
    }

    /** Join a caller-owned transaction without committing, rolling back or closing its connection. */
    public static <T> T withConnection(DataSource dataSource, Connection connection, JdbcWork<T> work) throws SQLException {
        requireNestedResource(connection);
        if (connection.getAutoCommit()) throw new IllegalArgumentException("Caller-owned JDBC connection must be transactional");
        Optional<Connection> current = currentConnection(dataSource);
        if (current.isPresent()) {
            if (current.get() != connection) throw new IllegalStateException("A different JDBC connection is already bound");
            return work.execute(connection);
        }
        Map<DataSource, Connection> scope = CURRENT.get();
        if (scope == null) { scope = new IdentityHashMap<>(); CURRENT.set(scope); }
        scope.put(dataSource, connection);
        try { return work.execute(connection); }
        finally {
            com.servpp.service.repository.ReadIdentityCache.forgetInserted(connection);
            scope.remove(dataSource);
            if (scope.isEmpty()) CURRENT.remove();
            // The external owner will decide commit. Record the write set for the caller's outcome hook.
            com.servpp.service.repository.SharedReadCaches.endOfCallerWork(connection);
            AFTER_COMMIT.get().remove(connection);
            if (AFTER_COMMIT.get().isEmpty()) AFTER_COMMIT.remove();
        }
    }

    /** Runs {@code work} on the thread's connection of {@code dataSource}, else in a {@link LocalTx} of its own. */
    public static <T> T execute(DataSource dataSource, JdbcWork<T> work) throws SQLException {
        Optional<Connection> current = currentConnection(dataSource);
        if (current.isPresent()) {
            return work.execute(current.get());
        }
        LocalTx tx = LocalTx.begin(dataSource);
        T result;
        try {
            result = work.execute(tx.connection());
            tx.commit();
        } catch (SQLException | RuntimeException | Error failure) {
            tx.fail(failure);
            tx.close();
            throw failure;
        }
        tx.close();
        return result;
    }

    /** A new connection may join the thread only outside a savepoint scope (nested blocks reuse the open ones). */
    public static void requireNewResourceAllowed() {
        if (NESTED_RESOURCES.get() != null)
            throw new IllegalStateException("TRANSACTION_NESTED_NEW_RESOURCE_UNSUPPORTED");
    }

    /** Publishes the connection a {@link LocalTx} owns as this thread's connection of {@code dataSource}. */
    public static void bind(DataSource dataSource, LocalTx owner) {
        Map<DataSource, Connection> scope = CURRENT.get();
        if (scope == null) { scope = new IdentityHashMap<>(); CURRENT.set(scope); }
        scope.put(dataSource, owner.connection());
        Map<DataSource, LocalTx> owners = OWNERS.get();
        if (owners == null) { owners = new IdentityHashMap<>(); OWNERS.set(owners); }
        owners.put(dataSource, owner);
    }

    /** The {@link LocalTx} that owns this thread's connection of {@code dataSource} (null: none, or caller-owned). */
    public static LocalTx currentOwner(DataSource dataSource) {
        Map<DataSource, LocalTx> owners = OWNERS.get();
        return owners == null ? null : owners.get(dataSource);
    }

    /** The distinct owning boundaries this thread holds. */
    public static java.util.List<LocalTx> currentOwners() {
        Map<DataSource, LocalTx> owners = OWNERS.get();
        if (owners == null) return java.util.List.of();
        var unique = java.util.Collections.newSetFromMap(new IdentityHashMap<LocalTx, Boolean>());
        unique.addAll(owners.values());
        return java.util.List.copyOf(unique);
    }

    /** Withdraws it again; returns the follow-ups registered on it (run by the owner only after a commit). */
    public static java.util.List<Runnable> unbind(DataSource dataSource, Connection connection) {
        com.servpp.service.repository.ReadIdentityCache.forgetInserted(connection);
        Map<DataSource, Connection> scope = CURRENT.get();
        if (scope != null) { scope.remove(dataSource); if (scope.isEmpty()) CURRENT.remove(); }
        Map<DataSource, LocalTx> owners = OWNERS.get();
        if (owners != null) { owners.remove(dataSource); if (owners.isEmpty()) OWNERS.remove(); }
        var followUps = AFTER_COMMIT.get().remove(connection);
        if (AFTER_COMMIT.get().isEmpty()) AFTER_COMMIT.remove();
        return followUps;
    }

    @FunctionalInterface
    public interface JdbcWork<T> {
        T execute(Connection connection) throws SQLException;
    }
}
