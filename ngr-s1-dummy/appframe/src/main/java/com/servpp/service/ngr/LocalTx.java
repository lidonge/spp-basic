package com.servpp.service.ngr;

import com.servpp.service.transaction.TransactionOutcomes;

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
 * boundary (transaction id, restore actions); it decides nothing from metadata. Closing without commit rolls back,
 * runs the registered restores in reverse order and records the outcome exactly as
 * {@link com.servpp.service.jdbc.JdbcTransactionScope#execute} does.
 */
public final class LocalTx implements AutoCloseable {
    private final DataSource dataSource;
    private final Connection connection;
    private final boolean autoCommit;
    private String id;
    private List<Runnable> restores;
    private boolean commitAttempted, committed;

    private LocalTx(DataSource dataSource, Connection connection, boolean autoCommit) {
        this.dataSource = dataSource; this.connection = connection; this.autoCommit = autoCommit;
    }

    public static LocalTx begin(DataSource dataSource) throws SQLException {
        Connection connection = dataSource.getConnection();
        boolean auto;
        try {
            auto = connection.getAutoCommit();
            if (auto) connection.setAutoCommit(false);
        } catch (SQLException | RuntimeException failure) {
            try { connection.close(); } catch (SQLException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        return new LocalTx(dataSource, connection, auto);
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

    public void commit() throws SQLException {
        commitAttempted = true;
        connection.commit();
        committed = true;
        if (com.servpp.service.transaction.DeclaredTransactionContext.currentMode() != null)
            com.servpp.service.transaction.ScenarioCommitEvidence.committed();
    }

    public boolean committed() { return committed; }

    @Override
    public void close() throws SQLException {
        Throwable primary = null;
        TransactionOutcomes.Outcome outcome = committed ? TransactionOutcomes.Outcome.COMMITTED : TransactionOutcomes.Outcome.UNKNOWN;
        if (!committed) {
            try {
                connection.rollback();
                if (!commitAttempted) outcome = TransactionOutcomes.Outcome.ROLLED_BACK;
            } catch (SQLException | RuntimeException | Error failure) { primary = failure; }
            if (restores != null)
                for (int i = restores.size() - 1; i >= 0; i--) {
                    try { restores.get(i).run(); }
                    catch (RuntimeException | Error failure) { if (primary == null) primary = failure; else primary.addSuppressed(failure); }
                }
        }
        try { if (autoCommit) connection.setAutoCommit(true); }
        catch (SQLException | RuntimeException | Error failure) { if (primary == null) primary = failure; else primary.addSuppressed(failure); }
        try { connection.close(); }
        catch (SQLException | RuntimeException | Error failure) { if (primary == null) primary = failure; else primary.addSuppressed(failure); }
        TransactionOutcomes.recordResource(dataSource, outcome);
        if (primary instanceof SQLException sql) throw sql;
        if (primary instanceof RuntimeException runtime) throw runtime;
        if (primary instanceof Error error) throw error;
    }
}
