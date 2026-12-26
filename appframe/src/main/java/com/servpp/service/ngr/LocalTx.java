package com.servpp.service.ngr;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.repository.RepositoryParticipantSnapshots;
import com.servpp.service.runtime.ExampleJdbcFaults;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.ScenarioCommitEvidence;
import com.servpp.service.transaction.TransactionOutcomes;
import com.servpp.service.transaction.TransactionOutcomes.Outcome;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Per-request handle of one emitted transaction boundary (NGR, docs/ngr/extension-points.md §2). Generated code opens
 * it with {@code try (LocalTx tx = LocalTx.begin(dataSource)) { ...; tx.commit(); }} and passes it explicitly to the
 * callee bodies inside the same S++ transaction block. It holds one JDBC connection and the per-request data of the
 * boundary (transaction id, restore actions); it decides nothing from metadata.
 *
 * <p>It is the only JDBC transaction implementation: {@link JdbcTransactionScope#execute} runs its work in one. A
 * boundary opened while the thread already holds a connection of the same data source joins it (commit and close are
 * then the owner's). Until every reader takes the connection from the handle, the owner also publishes its connection
 * as the thread's connection of the data source ({@link JdbcTransactionScope#currentConnection}).
 *
 * <p>Closing without commit rolls back, runs the registered restores in reverse order and restores the repository read
 * baselines; the outcome is recorded on the data source (and on the failure passed to {@link #fail}). Follow-ups
 * registered with {@link JdbcTransactionScope#afterCommit} run after a commit, once the connection is released.
 *
 * <p>Restores always belong to the owning boundary: a joined boundary hands them to its owner, and an owner that commits
 * inside an open scenario block hands them up to that block (its undo runs them if the block fails). An enclosing
 * nested block or savepoint undoes only the restores registered after its {@link #mark()}.
 */
public final class LocalTx implements AutoCloseable {
    private final DataSource dataSource;
    private final Connection connection;
    private final boolean owner;
    /** The owning boundary a joined one hands its restores to (null: owner, or joined to a caller-owned connection). */
    private final LocalTx up;
    private final java.util.Map<Object, Object> baselines;
    private boolean autoCommit = true, ready, bound, commitAttempted, committed, closed;
    private Outcome outcome = Outcome.UNREPORTED;
    private Throwable failure;
    private String id;
    private List<Runnable> restores;
    private com.servpp.service.transaction.TransactionContext quantum;
    /** Boundaries on the other data sources of a non-LOCAL block ({@link #alongside}); they hand their restores here. */
    private List<LocalTx> siblings;
    private LocalTx restoreTo;
    private List<Runnable> beforeCommit;
    private List<Runnable> beforeCommitLast;

    private LocalTx(DataSource dataSource, Connection connection, boolean owner, java.util.Map<Object, Object> baselines,
                    LocalTx up) {
        this.dataSource = dataSource; this.connection = connection; this.owner = owner; this.baselines = baselines;
        this.up = up;
    }

    /** Opens a boundary on {@code dataSource}, or joins the one this thread already holds on it. */
    public static LocalTx begin(DataSource dataSource) throws SQLException {
        return begin(dataSource, false);
    }

    /** Independent stages can commit while this owner is open. Its joined stages register their own read restores. */
    static LocalTx beginShared(DataSource dataSource) throws SQLException {
        return begin(dataSource, true);
    }

    private static LocalTx begin(DataSource dataSource, boolean shared) throws SQLException {
        var open = JdbcTransactionScope.currentConnection(dataSource);
        if (open.isPresent())
            return new LocalTx(dataSource, open.get(), false, null, JdbcTransactionScope.currentOwner(dataSource));
        JdbcTransactionScope.requireNewResourceAllowed();
        var baselines = shared ? null : RepositoryParticipantSnapshots.checkpoint();
        LocalTx tx = new LocalTx(dataSource, dataSource.getConnection(), true, baselines, null);
        try {
            tx.autoCommit = tx.connection.getAutoCommit();
            tx.connection.setAutoCommit(false);
            tx.ready = true;
            JdbcTransactionScope.bind(dataSource, tx);
            tx.bound = true;
        } catch (SQLException | RuntimeException | Error failure) {
            tx.fail(failure);
            tx.close();
            throw failure;
        }
        return tx;
    }

    /**
     * The boundary of a generated writing update's repository (emitted plain LOCAL blocks): on its JDBC data source, or
     * {@link #detached()} when the repository is not JDBC-backed.
     */
    public static LocalTx forService(Object service) throws SQLException {
        Object resource = service instanceof com.servpp.service.Service generated
                ? com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(generated) // delegates: the provider's
                : service instanceof com.servpp.service.repository.RepositoryWriteRuleProvider writer ? writer.getRepositoryTransactionResource() : null;
        return resource instanceof DataSource dataSource ? begin(dataSource) : detached();
    }

    /**
     * A boundary of a repository that is not JDBC-backed (test repositories): no connection, only the restores of the
     * request data written in it.
     */
    public static LocalTx detached() {
        return new LocalTx(null, null, true, null, null);
    }

    /**
     * Runs the body of an update that writes no repository (a quantum update called outside a LocalTx block) on a
     * detached boundary: its restores run if it fails, else join the open block's undo.
     */
    public static void detached(java.util.function.Consumer<LocalTx> body) {
        try (LocalTx tx = detached()) {
            body.accept(tx);
            tx.commit();
        } catch (SQLException failure) {
            throw new IllegalStateException("PERSISTENCE_TRANSACTION_FAILED", failure);
        }
    }

    /**
     * This boundary, for an update of the block that names another transaction resource: its repository must be on the
     * same JDBC data source (a detached boundary takes no JDBC repository), else the LOCAL block fails as when its
     * calls need a second connection.
     */
    public LocalTx shared(Object service) {
        Object resource = service instanceof com.servpp.service.Service generated
                ? com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(generated) : null;
        if (resource instanceof DataSource other && other != dataSource) {
            var failure = new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
            com.servpp.service.transaction.SourceTransactionBoundary.markRollbackOnly(failure);
            throw failure;
        }
        return this;
    }

    /**
     * This boundary, or for an update of an AT / XA / QUANTUM block whose repository is on another JDBC data source a
     * boundary on that data source (opened, or joined when the thread holds one, once per data source). It commits
     * just before this one, rolls back and closes with it; its restores belong to this boundary. No two-phase commit:
     * as before, each data source commits on its own connection.
     */
    public LocalTx alongside(Object service) {
        Object resource = service instanceof com.servpp.service.Service generated
                ? com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(generated) : null;
        if (!(resource instanceof DataSource other) || other == dataSource) return this;
        synchronized (this) {
            if (siblings != null) for (LocalTx sibling : siblings) if (sibling.dataSource == other) return sibling;
        }
        try {
            LocalTx sibling = begin(other);
            sibling.restoreTo = this;
            synchronized (this) {
                if (siblings == null) siblings = new ArrayList<>(2);
                siblings.add(sibling);
            }
            return sibling;
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot execute repository transaction", failure);
        }
    }

    /**
     * As {@link #alongside(Object)} for a block of {@code mode}. The Community build has no two-phase commit, so an XA
     * or AT block whose update sits on another data source than this boundary fails (SPP_XA_MULTI_DATASOURCE) instead
     * of committing the data sources one after the other.
     */
    public LocalTx alongside(Object service, String mode) {
        if (("XA".equals(mode) || "AT".equals(mode)) && service instanceof com.servpp.service.Service generated
                && com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(generated) instanceof DataSource other
                && other != dataSource)
            throw new IllegalStateException("SPP_XA_MULTI_DATASOURCE: " + generated.getName() + " in a " + mode
                    + " block updates a second data source. The Community build runs " + mode
                    + " as one local transaction and has no two-phase commit across databases: use the Enterprise"
                    + " transaction coordinator (Seata/DTM), or merge the resources into a single data source.");
        return alongside(service);
    }

    private synchronized List<LocalTx> siblingsNewestFirst() {
        if (siblings == null) return List.of();
        List<LocalTx> result = new ArrayList<>(siblings);
        java.util.Collections.reverse(result);
        return result;
    }

    /** The JDBC connection, or null for a {@link #detached()} boundary. */
    public Connection connection() { return connection; }

    public DataSource dataSource() { return dataSource; }

    /** The transaction id (quantum journal key), drawn when first needed. */
    public String id() {
        if (id == null) id = UUID.randomUUID().toString();
        return id;
    }

    /**
     * The quantum transaction context of the block this boundary (or the boundary it joined) runs: quantum updates book
     * their positions into it and their journal rows go on this connection. Null outside a quantum LOCAL block.
     */
    public com.servpp.service.transaction.TransactionContext quantumContext() {
        if (quantum != null) return quantum;
        return !owner && up != null ? up.quantumContext() : null;
    }

    /** Attaches the quantum context of the block (set by the block's quantum frame when it opens). */
    public void attachQuantum(com.servpp.service.transaction.TransactionContext context) { this.quantum = context; }

    /** Per-request data restore run if the boundary does not commit (e.g. request write-backs of booked values). */
    public void onRollback(Runnable restore) {
        if (restoreTo != null) { restoreTo.onRollback(restore); return; }
        if (!owner && up != null) { up.onRollback(restore); return; }
        synchronized (this) {
            if (restores == null) restores = new ArrayList<>(4);
            restores.add(restore);
        }
    }

    /**
     * Work that must run on this transaction just before it commits (generated commit-time snapshot writes): a joined
     * boundary hands it to its owner; a joined boundary without an owner runs it when it commits.
     */
    public void beforeCommit(Runnable action) {
        if (restoreTo != null) { restoreTo.beforeCommit(action); return; }
        if (!owner && up != null) { up.beforeCommit(action); return; }
        synchronized (this) {
            if (beforeCommit == null) beforeCommit = new ArrayList<>(2);
            beforeCommit.add(action);
        }
    }

    /**
     * Work that must see the transaction exactly as it commits: runs after every {@link #beforeCommit} action (the row
     * images a SAGA stage reads just before it commits, {@link SagaStageImages}). Handed to the owner as those are.
     */
    public void beforeCommitLast(Runnable action) {
        if (restoreTo != null) { restoreTo.beforeCommitLast(action); return; }
        if (!owner && up != null) { up.beforeCommitLast(action); return; }
        synchronized (this) {
            if (beforeCommitLast == null) beforeCommitLast = new ArrayList<>(1);
            beforeCommitLast.add(action);
        }
    }

    private void runBeforeCommit() {
        List<Runnable> pending;
        synchronized (this) { pending = beforeCommit; beforeCommit = null; }
        if (pending != null) for (Runnable action : pending) action.run();
        synchronized (this) { pending = beforeCommitLast; beforeCommitLast = null; }
        if (pending != null) for (Runnable action : pending) action.run();
    }

    /** The restores registered so far on the owning boundaries this thread holds; {@link Mark#rewind} undoes later ones. */
    public static Mark mark() {
        List<LocalTx> owners = JdbcTransactionScope.currentOwners();
        if (owners.isEmpty()) return Mark.NONE;
        int[] sizes = new int[owners.size()];
        for (int i = 0; i < sizes.length; i++) sizes[i] = owners.get(i).restoreCount();
        return new Mark(owners.toArray(LocalTx[]::new), sizes);
    }

    private synchronized int restoreCount() { return restores == null ? 0 : restores.size(); }

    /** A position in the restores of the open owning boundaries (a nested block or savepoint undoes back to it). */
    public record Mark(LocalTx[] owners, int[] sizes) {
        static final Mark NONE = new Mark(new LocalTx[0], new int[0]);

        /** Runs (newest first) and drops the restores registered after this mark; failures are added to {@code cause}. */
        public void rewind(Throwable cause) {
            for (int i = owners.length - 1; i >= 0; i--) {
                List<Runnable> later;
                synchronized (owners[i]) {
                    List<Runnable> all = owners[i].restores;
                    if (all == null || all.size() <= sizes[i]) continue;
                    later = new ArrayList<>(all.subList(sizes[i], all.size()));
                    all.subList(sizes[i], all.size()).clear();
                }
                runRestores(later, cause);
            }
        }
    }

    private static void runRestores(List<Runnable> restores, Throwable cause) {
        for (int i = restores.size() - 1; i >= 0; i--) {
            try { restores.get(i).run(); }
            catch (RuntimeException | Error restoreFailure) {
                if (cause == null) throw restoreFailure;
                // Request objects may now hold values the database never committed: the outcome is not a clean rollback.
                TransactionOutcomes.record(cause, Outcome.UNKNOWN);
                if (restoreFailure != cause) cause.addSuppressed(restoreFailure);
            }
        }
    }

    /** Commits the boundary (a joined boundary leaves the commit to its owner). */
    public void commit() throws SQLException {
        runBeforeCommit();
        for (LocalTx sibling : siblingsNewestFirst()) sibling.commit();
        if (!owner) { committed = true; handUp(); return; }
        if (connection == null) { outcome = Outcome.COMMITTED; committed = true; handUp(); return; }
        ExampleJdbcFaults.beforeCommit(connection);
        commitAttempted = true;
        ExampleJdbcFaults.commit(connection);
        com.servpp.service.repository.ReadIdentityCache.forgetInserted(connection);
        outcome = Outcome.COMMITTED;
        committed = true;
        // Repository reads and technical request bookkeeping also use JDBC boundaries.
        // Only commits inside a declared business transaction are request-stage evidence.
        if (DeclaredTransactionContext.currentMode() != null) ScenarioCommitEvidence.committed();
        ExampleJdbcFaults.afterCommit(connection);
        com.servpp.service.repository.SharedReadCaches.committed(connection);   // APP key readCache: shared caches of the written tables
        handUp();
    }

    /** A committed owner inside an open scenario block hands its restores to that block's undo. */
    private void handUp() {
        List<Runnable> pending;
        synchronized (this) { pending = restores; restores = null; }
        if (pending != null && !pending.isEmpty())
            LocalBlocks.onRollback(cause -> runRestores(pending, cause));
    }

    public boolean committed() { return committed; }

    /**
     * The boundary failed with {@code cause}: roll back now and record the outcome on the failure. {@link #close} then
     * adds its own cleanup failures to {@code cause} instead of throwing them.
     */
    public void fail(Throwable cause) {
        if (failure != null) return;
        failure = cause;
        for (LocalTx sibling : siblingsNewestFirst()) sibling.fail(cause);
        rollback();
        if (owner && connection != null) TransactionOutcomes.record(cause, outcome);
    }

    private void rollback() {
        if (committed && outcome == Outcome.COMMITTED) return;
        if (owner && ready) {
            outcome = Outcome.UNKNOWN;
            try {
                com.servpp.service.repository.ReadIdentityCache.invalidateAll();
                com.servpp.service.repository.SharedReadCaches.discard(connection);
                connection.rollback();
                if (!commitAttempted) outcome = Outcome.ROLLED_BACK;
            } catch (SQLException | RuntimeException | Error rollbackFailure) {
                if (failure != null && rollbackFailure != failure) failure.addSuppressed(rollbackFailure);
            }
        }
        List<Runnable> pending;
        synchronized (this) { pending = restores; restores = null; }
        try { if (pending != null) runRestores(pending, failure); }
        finally { if (owner && baselines != null) RepositoryParticipantSnapshots.restore(baselines); }
    }

    @Override
    public void close() throws SQLException {
        if (closed) return;
        closed = true;
        Throwable siblingCleanup = null;
        for (LocalTx sibling : siblingsNewestFirst()) {
            try { sibling.close(); }
            catch (SQLException | RuntimeException | Error closeFailure) {
                if (failure != null) { if (failure != closeFailure) failure.addSuppressed(closeFailure); }
                else siblingCleanup = merge(siblingCleanup, closeFailure);
            }
        }
        try { closeOwn(); }
        catch (SQLException | RuntimeException | Error own) {
            if (siblingCleanup != null && siblingCleanup != own) own.addSuppressed(siblingCleanup);
            throw own;
        }
        if (siblingCleanup instanceof SQLException sql) throw sql;
        if (siblingCleanup instanceof RuntimeException runtime) throw runtime;
        if (siblingCleanup != null) throw (Error) siblingCleanup;
    }

    private void closeOwn() throws SQLException {
        if (!owner) {
            if (!committed) rollback();
            return;
        }
        if (connection == null) {
            if (failure == null && !committed) rollback();
            return;
        }
        Throwable cleanup = null;
        if (failure == null && !committed) {
            try { rollback(); } catch (RuntimeException | Error restoreFailure) { cleanup = restoreFailure; }
        }
        java.util.List<Runnable> followUps = bound ? JdbcTransactionScope.unbind(dataSource, connection) : null;
        if (ready) {
            try { connection.setAutoCommit(autoCommit); }
            catch (SQLException | RuntimeException | Error resetFailure) { cleanup = merge(cleanup, resetFailure); }
        }
        try { connection.close(); }
        catch (SQLException | RuntimeException | Error closeFailure) { cleanup = merge(cleanup, closeFailure); }
        TransactionOutcomes.recordResource(dataSource, outcome);
        if (outcome == Outcome.COMMITTED && followUps != null)
            for (Runnable followUp : followUps) {
                try { followUp.run(); }
                catch (RuntimeException | Error followUpFailure) { cleanup = merge(cleanup, followUpFailure); }
            }
        if (cleanup == null) return;
        if (failure != null) { if (failure != cleanup) failure.addSuppressed(cleanup); return; }
        TransactionOutcomes.record(cleanup, outcome);
        if (cleanup instanceof SQLException sql) throw sql;
        if (cleanup instanceof RuntimeException runtime) throw runtime;
        throw (Error) cleanup;
    }

    private static Throwable merge(Throwable first, Throwable next) {
        if (first == null) return next;
        if (first != next) first.addSuppressed(next);
        return first;
    }
}
