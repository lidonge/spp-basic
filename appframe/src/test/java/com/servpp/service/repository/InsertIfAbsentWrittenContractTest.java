package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * The contract of {@link ObjectRepository#insertIfAbsentWritten}: an implementation that does not
 * offer it must say so (never a silent true or false), and the two implementations that do report true for the call that
 * inserted the row and false, writing nothing, for every later call.
 */
public class InsertIfAbsentWrittenContractTest {
    private final JdbcDataSource source = new JdbcDataSource();
    private final ObjectMapper mapper = new ObjectMapper();
    private final JdbcObjectSnapshotStore store;

    public InsertIfAbsentWrittenContractTest() {
        source.setURL("jdbc:h2:mem:insert_if_absent_written_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        store = new JdbcObjectSnapshotStore(source, value -> {
            try { return mapper.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException(e); }
        });
    }

    private void transaction(Runnable action) {
        DeclaredTransactionContext.execute(TransactionMode.AT, () -> {
            try { JdbcTransactionScope.execute(source, c -> { action.run(); return null; }); }
            catch (SQLException e) { throw new IllegalStateException(e); }
        });
    }

    /** First call true, second false, and the first value is still the stored one, in the same transaction and in a later one. */
    private void firstTrueThenFalseWritingNothing(ObjectRepository repository, String type) {
        var first = new RepositoryDeleteDdlTest.Stored("a", "east", 10);
        var second = new RepositoryDeleteDdlTest.Stored("a", "east", 99);
        var third = new RepositoryDeleteDdlTest.Stored("a", "east", 77);
        transaction(() -> {
            assertTrue(repository.insertIfAbsentWritten(type, "a", first));
            assertFalse(repository.insertIfAbsentWritten(type, "a", second));
        });
        assertEquals(10L, amount(repository, type));
        transaction(() -> assertFalse(repository.insertIfAbsentWritten(type, "a", third)));
        assertEquals(10L, amount(repository, type));
    }

    private static long amount(ObjectRepository repository, String type) {
        return repository.require(type, "a", RepositoryDeleteDdlTest.Stored.class).amount();
    }

    // contract (pin): the default of the interface refuses
    @Test public void anImplementationWithoutItIsRefusedNotAnswered() {
        ObjectRepository bare = new ObjectRepository() {
            public void save(String type, String id, Object value) { }
            public Optional<?> find(String type, String id) { return Optional.empty(); }
            public <T> T hydrate(String type, String id, T value) { return value; }
            public <T> boolean hydrateIfPresent(String type, String id, T value) { return false; }
        };
        assertThrows(UnsupportedOperationException.class, () -> bare.insertIfAbsentWritten("Stored", "a", new Object()));
    }

    // pin: JdbcObjectRepository
    @Test public void jdbcRepositoryReportsTheInsertAndWritesNothingOnAHit() {
        firstTrueThenFalseWritingNothing(new JdbcObjectRepository(store, mapper), "Stored");
    }

    // pin: JsonObjectSnapshotRepository
    @Test public void jsonRepositoryReportsTheInsertAndWritesNothingOnAHit() {
        firstTrueThenFalseWritingNothing(new JsonObjectSnapshotRepository(store, mapper), "Stored");
    }

    /** The same contract on a type with an APP table mapping: the mapped insert path (not the snapshot store) answers. */
    @Test public void jdbcRepositoryOnAMappedTableReportsTheInsertAndWritesNothingOnAHit() throws Exception {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE mapped_record(id VARCHAR(64), region VARCHAR(64), amount BIGINT, PRIMARY KEY(id))");
        }
        String properties = "tables=MAPPED_RECORD\ntable.MAPPED_RECORD.businessType=Mapped\n"
                + "table.MAPPED_RECORD.category=roles\ntable.MAPPED_RECORD.concurrency=snapshot\ntable.MAPPED_RECORD.columns=id,region,amount\n"
                + "table.MAPPED_RECORD.primaryKeys=id\n"
                + "table.MAPPED_RECORD.column.id.type=VARCHAR\ntable.MAPPED_RECORD.column.id.objectBacked=true\n"
                + "table.MAPPED_RECORD.column.region.type=VARCHAR\ntable.MAPPED_RECORD.column.region.objectBacked=true\n"
                + "table.MAPPED_RECORD.column.amount.type=BIGINT\ntable.MAPPED_RECORD.column.amount.objectBacked=true\n";
        var repository = new TestRepository(store, mapper).useAppDdlCatalog(com.servpp.service.runtime.AppDdlCatalog.fromProperties(
                new java.io.ByteArrayInputStream(properties.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        assertTrue(repository.mapped("Mapped"));
        firstTrueThenFalseWritingNothing(repository, "Mapped");
        try (var connection = source.getConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM mapped_record")) {
            rows.next();
            assertEquals(1, rows.getInt(1));
        }
    }
}
