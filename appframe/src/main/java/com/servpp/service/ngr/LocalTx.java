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
 * <p>Closing without commit rolls back, restores the repository read baselines and runs the registered restores in
 * reverse order; the outcome is recorded on the data source (and on the failure passed to {@link #fail}). Follow-ups
 * registered with {@link JdbcTransactionScope#afterCommit} run after a commit, once the connection is released.
 */
public final class LocalTx implements AutoCloseable {
    private final DataSource dataSource;
    private final Connection connection;
    private final boolean owner;
    private final java.util.Map<Object, Object> baselines;
    private boolean autoCommit = true, ready, bound, commitAttempted, committed, closed;
    private Outcome outcome = Outcome.UNREPORTED;
    private Throwable failure;
    private String id;
    private List<Runnable> restores;

    private LocalTx(DataSource dataSource, Connection connection, boolean owner, java.util.Map<Object, Object> baselines) {
        this.dataSource = dataSource; this.connection = connection; this.owner = owner; this.baselines = baselines;
    }

    /** Opens a boundary on {@code dataSource}, or joins the one this thread already holds on it. */
    public static LocalTx begin(DataSource dataSource) throws SQLException {
        var open = JdbcTransactionScope.currentConnection(dataSource);
        if (open.isPresent()) return new LocalTx(dataSource, open.get(), false, null);
        JdbcTransactionScope.requireNewResourceAllowed();
        var baselines = RepositoryParticipantSnapshots.checkpoint();
        LocalTx tx = new LocalTx(dataSource, dataSource.getConnection(), true, baselines);
        try {
            tx.autoCommit = tx.connection.getAutoCommit();
            tx.connection.setAutoCommit(false);
            tx.ready = true;
            JdbcTransactionScope.bind(dataSource, tx.connection);
            tx.bound = true;
        } catch (SQLException | RuntimeException | Error failure) {
            tx.fail(failure);
            tx.close();
            throw failure;
        }
        return tx;
    }

    public Connection connection() { return connection; }

    public DataSource dataSource() { return dataSource; }

    /** The transaction id (quantum journal key), drawn when first needed. */
    public String id() {
        if (id == null) id = UUID.randomUUID().toString();
        return id;
    }

    /** Per-request data restore run if the boundary does not commit (e.g. request write-backs of booked values). */
    public void onRollback(Runnable restore) {
        if (restores == null) restores = new ArrayList<>(4);
        restores.add(restore);
    }

    /** Commits the boundary (a joined boundary leaves the commit to its owner). */
    public void commit() throws SQLException {
        if (!owner) { committed = true; return; }
        ExampleJdbcFaults.beforeCommit(connection);
        commitAttempted = true;
        ExampleJdbcFaults.commit(connection);
        outcome = Outcome.COMMITTED;
        committed = true;
        // Repository reads and technical request bookkeeping also use JDBC boundaries.
        // Only commits inside a declared business transaction are request-stage evidence.
        if (DeclaredTransactionContext.currentMode() != null) ScenarioCommitEvidence.committed();
        ExampleJdbcFaults.afterCommit(connection);
    }

    public boolean committed() { return committed; }

    /**
     * The boundary failed with {@code cause}: roll back now and record the outcome on the failure. {@link #close} then
     * adds its own cleanup failures to {@code cause} instead of throwing them.
     */
    public void fail(Throwable cause) {
        if (failure != null) return;
        failure = cause;
        rollback();
        if (owner) TransactionOutcomes.record(cause, outcome);
    }

    private void rollback() {
        if (committed && outcome == Outcome.COMMITTED) return;
        if (owner && ready) {
            outcome = Outcome.UNKNOWN;
            try {
                connection.rollback();
                if (!commitAttempted) outcome = Outcome.ROLLED_BACK;
            } catch (SQLException | RuntimeException | Error rollbackFailure) {
                if (failure != null && rollbackFailure != failure) failure.addSuppressed(rollbackFailure);
            }
        }
        if (owner) RepositoryParticipantSnapshots.restore(baselines);
        if (restores != null)
            for (int i = restores.size() - 1; i >= 0; i--) {
                try { restores.get(i).run(); }
                catch (RuntimeException | Error restoreFailure) {
                    if (failure != null) { if (restoreFailure != failure) failure.addSuppressed(restoreFailure); }
                    else throw restoreFailure;
                }
            }
        restores = null;
    }

    @Override
    public void close() throws SQLException {
        if (closed) return;
        closed = true;
        if (!owner) {
            if (!committed) rollback();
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
