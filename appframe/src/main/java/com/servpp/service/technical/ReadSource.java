package com.servpp.service.technical;

import com.servpp.service.repository.ObjectRepository;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.function.Supplier;
import javax.sql.DataSource;

/** A choice, never a borrowed connection. Generated queries acquire only when the body runs. */
public final class ReadSource {
    private static final ReadSource PRIMARY = new ReadSource(null, false);
    private final DataSource pool;
    private final boolean fallback;

    private ReadSource(DataSource pool, boolean fallback) {
        this.pool = pool;
        this.fallback = fallback;
    }

    public static ReadSource primary() { return PRIMARY; }
    public static ReadSource of(DataSource source) { return new ReadSource(Objects.requireNonNull(source), false); }
    /** Return to the original resource only on borrow failure, never after SQL has started. */
    public static ReadSource orPrimary(DataSource source) { return new ReadSource(Objects.requireNonNull(source), true); }

    public static Lease open(ReadSource source, Supplier<ObjectRepository> original) {
        if (source == null) return new Lease(original, null);
        var repository = Objects.requireNonNull(original, "QUERY_REPOSITORY_REQUIRED").get();
        if (source.pool == null) return new Lease(repository.readView(null), null);
        if (repository.transactionConnection().isPresent())
            throw new IllegalStateException("QUERY_SOURCE_TRANSACTION_CONFLICT");
        Connection connection;
        try { connection = source.pool.getConnection(); }
        catch (SQLException unavailable) {
            if (source.fallback) return new Lease(repository.readView(null), null);
            throw new IllegalStateException("QUERY_SOURCE_UNAVAILABLE", unavailable);
        }
        try { return new Lease(repository.readView(connection), connection); }
        catch (RuntimeException | Error failure) {
            try { connection.close(); } catch (SQLException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    public record Lease(Supplier<ObjectRepository> repository, Connection borrowed) implements AutoCloseable {
        private Lease(ObjectRepository view, Connection borrowed) { this(() -> view, borrowed); }
        @Override public void close() {
            if (borrowed != null) try { borrowed.close(); }
            catch (SQLException failure) { throw new IllegalStateException("QUERY_SOURCE_CLOSE_FAILED", failure); }
        }
    }
}
