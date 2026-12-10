package com.servpp.service.straight;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.transaction.TransactionFailureHandling;
import com.servpp.service.transaction.TransactionOutcomes;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * One JDBC transaction of a generated straight-line LOCAL scenario (APP {@code scenarioPath: straight}). The generated
 * code reads rows with typed mappers, writes versioned updates and commits here: no per-call role binding, saga plan
 * or snapshot copies. Commit and failure bookkeeping follow {@link JdbcTransactionScope#execute} (fault hooks, commit
 * evidence, transaction outcome), so failure handling above the transaction cannot tell the two paths apart.
 */
public final class StraightTx implements AutoCloseable {
    private static final boolean DEBUG = Boolean.getBoolean("spp.straight.debug");
    private static volatile boolean announced;
    private static final String ROLLED_BACK_PHASE = "EXECUTION";

    private final DataSource dataSource;
    private final Connection connection;
    private final boolean autoCommit;
    private Object[] tables = new Object[4];
    private Object[] keys = new Object[4];
    private long[] versions = new long[4];
    private int count;
    private boolean commitAttempted, committed;

    private StraightTx(DataSource dataSource, Connection connection, boolean autoCommit) {
        this.dataSource = dataSource; this.connection = connection; this.autoCommit = autoCommit;
    }

    /**
     * Opens the transaction, or returns null when the straight path cannot run here (no data source, or a JDBC scope
     * of an enclosing transaction is already active): the caller then runs the generic body.
     */
    public static StraightTx begin(DataSource dataSource) throws SQLException {
        if (dataSource == null || !JdbcTransactionScope.currentConnections().isEmpty()
                || com.servpp.service.transaction.DeclaredTransactionContext.currentMode() != null) {
            if (DEBUG) System.err.println("straight: not taken, ds=" + dataSource + " scopes=" + JdbcTransactionScope.currentConnections().size()
                    + " mode=" + com.servpp.service.transaction.DeclaredTransactionContext.currentMode());
            return null;
        }
        if (DEBUG && !announced) { announced = true; System.err.println("straight: transaction opened on " + dataSource); }
        Connection connection = dataSource.getConnection();
        boolean auto = true;
        try {
            auto = connection.getAutoCommit();
            connection.setAutoCommit(false);
        } catch (SQLException | RuntimeException failure) {
            try { connection.close(); } catch (SQLException | RuntimeException ignored) { failure.addSuppressed(ignored); }
            throw failure;
        }
        return new StraightTx(dataSource, connection, auto);
    }

    /** Handlers of wrappers that change nothing the straight path replaces: hydration of the locked rows (done directly). */
    private static final java.util.Set<String> TRANSPARENT_WRAPPERS = java.util.Set.of("RepositoryHydratingInvocationHandler", "ParticipantDecoratingInvocationHandler");

    /**
     * The generated service behind the hydration wrapper the runtime puts around it, or null when the service is
     * wrapped by anything else (fault injection, remote or query-binding proxies) and the generic path must run.
     */
    public static Object plain(Object service) {
        Object current = service;
        while (current instanceof com.servpp.service.DelegatingService wrapper) {
            if (!java.lang.reflect.Proxy.isProxyClass(current.getClass())) return null;
            var invocation = java.lang.reflect.Proxy.getInvocationHandler(current);
            String handler = invocation.getClass().getSimpleName();
            if (DEBUG) System.err.println("straight: wrapper " + handler + " around " + wrapper.getDelegateService().getClass().getSimpleName());
            if (!TRANSPARENT_WRAPPERS.contains(handler) && !com.servpp.service.technical.ServiceInterceptors.forwardsOnly(invocation)) return null;
            current = wrapper.getDelegateService();
        }
        return current;
    }

    public Connection connection() { return connection; }

    /**
     * Version a row object was read at in this transaction, or -1 when it was not read here. Versions belong to the
     * object instance that was read, exactly as in the generic path: another object with the same key is written
     * without a version check (the row lock taken by the read protects it).
     */
    public long version(String table, Object key) {
        for (int i = 0; i < count; i++) if (tables[i] == table && keys[i] == key) return versions[i];
        return -1;
    }

    public boolean known(String table, Object key) {
        for (int i = 0; i < count; i++) if (tables[i] == table && keys[i] == key) return true;
        return false;
    }

    /** Records the version of a row read (or written) in this transaction; {@code table} must be an interned constant. */
    public void remember(String table, Object key, long version) {
        for (int i = 0; i < count; i++) if (tables[i] == table && keys[i] == key) { versions[i] = version; return; }
        if (count == tables.length) {
            tables = java.util.Arrays.copyOf(tables, count * 2); keys = java.util.Arrays.copyOf(keys, count * 2);
            versions = java.util.Arrays.copyOf(versions, count * 2);
        }
        tables[count] = table; keys[count] = key; versions[count++] = version;
    }

    public void commit() throws SQLException {
        com.servpp.service.runtime.ExampleJdbcFaults.beforeCommit(connection);
        commitAttempted = true;
        com.servpp.service.runtime.ExampleJdbcFaults.commit(connection);
        committed = true;
        com.servpp.service.transaction.ScenarioCommitEvidence.committed();
        com.servpp.service.runtime.ExampleJdbcFaults.afterCommit(connection);
    }

    /** Rolls back, records the outcome and the failure origin; the caller rethrows {@code failure}. */
    public void failed(Throwable failure, String service, String resource) {
        var outcome = committed ? TransactionOutcomes.Outcome.COMMITTED : TransactionOutcomes.Outcome.UNKNOWN;
        if (!committed) {
            try {
                connection.rollback();
                if (!commitAttempted) outcome = TransactionOutcomes.Outcome.ROLLED_BACK;
            } catch (SQLException | RuntimeException | Error rollbackFailure) {
                if (rollbackFailure != failure) failure.addSuppressed(rollbackFailure);
            }
        }
        TransactionFailureHandling.recordOrigin(failure, service, resource, ROLLED_BACK_PHASE);
        TransactionOutcomes.record(failure, outcome);
        outcomeRecorded = outcome;
    }

    private TransactionOutcomes.Outcome outcomeRecorded;

    @Override public void close() {
        Throwable cleanup = null;
        try { connection.setAutoCommit(autoCommit); } catch (SQLException | RuntimeException failure) { cleanup = failure; }
        try { connection.close(); } catch (SQLException | RuntimeException failure) { if (cleanup == null) cleanup = failure; }
        TransactionOutcomes.recordResource(dataSource, committed ? TransactionOutcomes.Outcome.COMMITTED
                : outcomeRecorded == null ? TransactionOutcomes.Outcome.UNREPORTED : outcomeRecorded);
        if (cleanup instanceof RuntimeException runtime) throw runtime;
        if (cleanup != null) throw new IllegalStateException(cleanup);
    }
}
