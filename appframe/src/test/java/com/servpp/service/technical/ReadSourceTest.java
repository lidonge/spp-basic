package com.servpp.service.technical;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.runtime.GeneratedServiceKind;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReadSourceTest {
    static class Recording extends DriverManagerJdbcDataSource {
        int borrows;
        Connection last;
        boolean offline;
        Recording(String name) { super(null, "jdbc:h2:mem:" + name, null, null); }
        @Override public Connection getConnection() throws SQLException {
            borrows++;
            if (offline) throw new SQLException("offline");
            return last = super.getConnection();
        }
    }
    private final Recording primary = new Recording("original"), standby = new Recording("standby");
    private final JdbcObjectRepository repo = new JdbcObjectRepository(
            new JdbcObjectSnapshotStore(primary, Object::toString), new ObjectMapper());

    @Test public void oneBorrowForTheWholeQueryAndNoRetryAfterSqlFailure() throws Exception {
        primary.borrows = 0; // The snapshot store initialized its schema in the constructor.
        assertThrows(IllegalStateException.class, () -> {
            try (var lease = ReadSource.open(ReadSource.orPrimary(standby), () -> repo)) {
                var view = lease.repository().get();
                assertSame(standby.last, view.withQueryConnection(c -> c));
                view.withQueryConnection(c -> c.createStatement().execute("select * from missing"));
            }
        });
        assertTrue(standby.last.isClosed());
        assertEquals(1, standby.borrows);
        assertEquals(0, primary.borrows);
        standby.offline = true;
        try (var lease = ReadSource.open(ReadSource.orPrimary(standby), () -> repo)) {
            assertSame(lease.repository().get().withQueryConnection(c -> c), primary.last);
        }
        assertTrue(primary.last.isClosed());
        assertThrows(IllegalStateException.class, () -> ReadSource.open(ReadSource.of(standby), () -> repo));
        assertEquals(1, primary.borrows);
    }

    @Test public void enlistedConnectionCannotBeSwappedOrClosed() throws Exception {
        JdbcTransactionScope.execute(primary, c -> {
            assertThrows(IllegalStateException.class, () -> ReadSource.open(ReadSource.orPrimary(standby), () -> repo));
            try (var lease = ReadSource.open(ReadSource.primary(), () -> repo)) {
                assertSame(c, lease.repository().get().withQueryConnection(actual -> actual));
            }
            assertFalse(c.isClosed());
            assertEquals(0, standby.borrows);
            return null;
        });
    }

    @Test public void selectorIsBeforeOnlyAndCannotReplay() {
        var hook = new PrimaryRead();
        assertThrows(IllegalStateException.class, () -> TechnicalFrame.validate(hook, false, false, false));
        assertThrows(IllegalStateException.class, () -> TechnicalFrame.validate(hook, false, true, true));
        try (var frame = new TechnicalFrame("find", GeneratedServiceKind.ATOMIC_QUERY, null, null, false)) {
            assertThrows(IllegalStateException.class, () -> hook.handle(frame.before(false)));
            var before = frame.before(true);
            hook.handle(before);
            assertThrows(IllegalStateException.class, () -> hook.handle(before));
            assertThrows(IllegalStateException.class, () -> before.call().complete(null));
            assertSame(ReadSource.primary(), frame.enterBody());
            assertThrows(IllegalStateException.class, () -> hook.handle(frame.after(null)));
        }
    }

    @Test public void quantumControlOperationsAreUnavailableEvenWithOptIn() {
        assertThrows(IllegalStateException.class, () -> TechnicalFrame.validate(event -> {}, true, false, false));
        try (var frame = new TechnicalFrame("pay", GeneratedServiceKind.ATOMIC_UPDATE, null, null, true)) {
            var call = frame.before(false).call();
            assertThrows(IllegalStateException.class, () -> call.complete(null));
            assertThrows(IllegalStateException.class, () -> call.useReadSource(ReadSource.primary()));
        }
    }
}
