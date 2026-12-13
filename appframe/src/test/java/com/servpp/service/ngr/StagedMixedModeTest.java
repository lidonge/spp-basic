package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.repository.RepositoryWriteRuleProvider;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionOutcomes;
import com.servpp.service.transaction.TransactionPropagation;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.Before;
import org.junit.Test;

/**
 * Mixed-mode staged blocks ({@link LocalBlocks#staged}, ngr-staged-mixed): LOCAL and XA stages promise atomicity, so
 * they share one LocalTx per data source that commits after every other stage (an AT stage on that data source joins
 * it); a committed AT stage on its own data source is compensated by row images like a SAGA stage (Seata AT before /
 * after images with a dirty-write check: a row changed after the stage committed gives AT_COMPENSATION_CONFLICT and an
 * UNKNOWN outcome). LOCAL / XA on two data sources fail before anything runs (A-452).
 */
public class StagedMixedModeTest {
    /** A generated update (LocalTx body) whose repository is on {@code source} (null: not resolved up front). */
    private static final class Update implements Service, LocalTxBody, RepositoryWriteRuleProvider {
        private final String name;
        private final DataSource source;
        Update(String name, DataSource source) { this.name = name; this.source = source; }
        public String getName() { return name; }
        public Object execute(Object... arguments) { return null; }
        public void $bodyOf(LocalTx tx, Object[] arguments) { }
        public Set<String> repositoryFootprint(Object[] arguments) { return Set.of(); }
        public void configureRepositoryWrites(Supplier<ObjectRepository> repository) { }
        public Object getRepositoryTransactionResource() { return source; }
    }

    private record Db(DataSource source, JdbcObjectRepository repository) { }

    private Db one, two;
    private final List<Connection> connections = new ArrayList<>();

    private static Db database(String name) {
        var h2 = new org.h2.jdbcx.JdbcDataSource();
        h2.setURL("jdbc:h2:mem:staged-mixed-" + name + "-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=2000");
        var json = new ObjectMapper();
        var repository = new JdbcObjectRepository(new JdbcObjectSnapshotStore(h2, value -> {
            try { return json.writeValueAsString(value); } catch (Exception failure) { throw new IllegalStateException(failure); }
        }), json);
        return new Db(h2, repository);
    }

    @Before
    public void databases() {
        one = database("one");
        two = database("two");
        // Seed row A on both data sources (a committed SAGA stage of its own).
        for (Db db : new Db[]{one, two})
            staged(stage(TransactionMode.SAGA, new Update("seed", db.source()), db, (tx, r, u) -> write(tx, r, u, "insert", "A", 1)));
        connections.clear();
    }

    interface Writes { void run(LocalTx tx, ObjectRepository repository, Update update); }

    /** One generated write: the emitted image call, then the repository operation. */
    private static void write(LocalTx tx, ObjectRepository repository, Update update, String operation, String id, int qty) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", id);
        item.put("qty", qty);
        SagaStageImages.beforeWrite(tx, update, repository, "Item", id, item);
        if ("insert".equals(operation)) repository.insert("Item", id, item); else repository.save("Item", id, item);
    }

    /** The emitted body of a stage: a LocalTx on its update's data source, the writes on its connection. */
    private LocalBlocks.Stage stage(TransactionMode mode, Update update, Db db, Writes body) {
        return new LocalBlocks.Stage(mode, new Service[]{update}, () -> {
            try (LocalTx tx = LocalTx.begin(db.source())) {
                try {
                    connections.add(tx.connection());
                    body.run(tx, db.repository().on(tx.connection()), update);
                    SourceTransactionBoundary.assertCommittable();
                    tx.commit();
                } catch (RuntimeException | Error failure) { tx.fail(failure); throw failure; }
            } catch (SQLException sql) { throw new IllegalStateException(sql); }
        });
    }

    private static LocalBlocks.Stage failing(TransactionMode mode, String message) {
        return new LocalBlocks.Stage(mode, new Service[]{new Update("later", null)}, () -> { throw new IllegalStateException(message); });
    }

    private static void staged(LocalBlocks.Stage... stages) {
        LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0], stages);
    }

    /** The stored qty of Item {@code id} as another connection sees it (null: no row). */
    private static Integer qty(Db db, String id) throws SQLException {
        try (var connection = db.source().getConnection(); var statement = connection.prepareStatement(
                "select payload_json from spp_object_snapshot where object_type = 'Item' and object_id = ?")) {
            statement.setString(1, id);
            try (var result = statement.executeQuery()) {
                if (!result.next()) return null;
                return new ObjectMapper().readTree(result.getString(1)).get("qty").asInt();
            } catch (com.fasterxml.jackson.core.JsonProcessingException json) { throw new IllegalStateException(json); }
        }
    }

    // ---------------------------------------------------------------------------------------------- AT stages

    @Test
    public void aCommittedAtStageIsRestoredWhenALaterStageFails() throws Exception {
        var failure = assertThrows(IllegalStateException.class, () -> staged(
                stage(TransactionMode.AT, new Update("saveAt", null), one, (tx, r, u) -> {
                    write(tx, r, u, "upsert", "A", 9);
                    write(tx, r, u, "insert", "B", 2);
                }),
                failing(TransactionMode.AT, "LATER")));
        assertEquals("LATER", failure.getMessage());
        assertEquals(0, failure.getSuppressed().length);
        assertEquals("updated row put back", Integer.valueOf(1), qty(one, "A"));
        assertNull("inserted row deleted", qty(one, "B"));
        assertSame(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void anAtRowChangedAfterItsStageCommittedIsAConflictAndUnknown() throws Exception {
        var failure = assertThrows(IllegalStateException.class, () -> staged(
                stage(TransactionMode.AT, new Update("saveAt", null), one, (tx, r, u) -> write(tx, r, u, "upsert", "A", 9)),
                new LocalBlocks.Stage(TransactionMode.AT, new Service[]{new Update("other", null)}, () -> {
                    // Another request writes A after the AT stage committed (Seata's dirty write).
                    try (var connection = one.source().getConnection()) {
                        connection.createStatement().executeUpdate("update spp_object_snapshot set payload_json ="
                                + " '{\"code\":\"A\",\"qty\":42}' where object_type = 'Item' and object_id = 'A'");
                    } catch (SQLException sql) { throw new IllegalStateException(sql); }
                    throw new IllegalStateException("SECOND");
                })));
        assertEquals("SECOND", failure.getMessage());
        assertEquals(1, failure.getSuppressed().length);
        assertTrue(failure.getSuppressed()[0].getMessage(), failure.getSuppressed()[0].getMessage().startsWith("AT_COMPENSATION_CONFLICT: Item:A"));
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals("the other request's write stays", Integer.valueOf(42), qty(one, "A"));
    }

    // ---------------------------------------------------------------------------------------- LOCAL / XA stages

    @Test
    public void localAndXaStagesOnOneDataSourceRunAsOneLocalTx() throws Exception {
        List<Integer> seenOutside = new ArrayList<>();
        staged(
                stage(TransactionMode.LOCAL, new Update("saveLocal", one.source()), one, (tx, r, u) -> write(tx, r, u, "upsert", "A", 5)),
                stage(TransactionMode.XA, new Update("saveXa", one.source()), one, (tx, r, u) -> {
                    write(tx, r, u, "insert", "B", 6);
                    try { seenOutside.add(qty(one, "A")); } catch (SQLException sql) { throw new IllegalStateException(sql); }
                }));
        assertEquals(2, connections.size());
        assertSame("one LocalTx: the same connection", connections.get(0), connections.get(1));
        assertEquals("the LOCAL write was not committed on its own", List.of(1), seenOutside);
        assertEquals(Integer.valueOf(5), qty(one, "A"));
        assertEquals(Integer.valueOf(6), qty(one, "B"));
    }

    @Test
    public void aFailureOfTheSharedLocalTxRollsBackEveryLocalAndXaStage() throws Exception {
        var failure = assertThrows(IllegalStateException.class, () -> staged(
                stage(TransactionMode.LOCAL, new Update("saveLocal", one.source()), one, (tx, r, u) -> write(tx, r, u, "upsert", "A", 5)),
                stage(TransactionMode.XA, new Update("saveXa", one.source()), one, (tx, r, u) -> {
                    write(tx, r, u, "insert", "B", 6);
                    throw new IllegalStateException("XA_STAGE_FAILED");
                })));
        assertEquals("XA_STAGE_FAILED", failure.getMessage());
        assertEquals(0, failure.getSuppressed().length);
        assertEquals("the earlier LOCAL stage is rolled back too", Integer.valueOf(1), qty(one, "A"));
        assertNull(qty(one, "B"));
        assertSame(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void aLocalStageBeforeAFailingStageIsRolledBackNotLeftCommitted() throws Exception {
        // Was COMMITTED_STAGE_COMPENSATION_REQUIRED / UNKNOWN: the LOCAL stage no longer commits on its own.
        var failure = assertThrows(IllegalStateException.class, () -> staged(
                stage(TransactionMode.LOCAL, new Update("saveLocal", one.source()), one, (tx, r, u) -> write(tx, r, u, "upsert", "A", 5)),
                failing(TransactionMode.AT, "LATER")));
        assertEquals("LATER", failure.getMessage());
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(Integer.valueOf(1), qty(one, "A"));
        assertSame(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void anAtStageOnTheSharedDataSourceJoinsTheSharedLocalTx() throws Exception {
        // AT on the LOCAL stage's data source: one local JDBC transaction (no own commit, nothing to compensate, no
        // lock wait on the shared transaction's rows).
        var failure = assertThrows(IllegalStateException.class, () -> staged(
                stage(TransactionMode.LOCAL, new Update("saveLocal", one.source()), one, (tx, r, u) -> write(tx, r, u, "upsert", "A", 5)),
                stage(TransactionMode.AT, new Update("saveAt", one.source()), one, (tx, r, u) -> write(tx, r, u, "upsert", "A", 7)),
                failing(TransactionMode.AT, "LATER")));
        assertSame(connections.get(0), connections.get(1));
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(Integer.valueOf(1), qty(one, "A"));
        assertSame(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void anAtStageOnAnotherDataSourceCommitsAndIsCompensatedWhenTheSharedLocalTxFails() throws Exception {
        var failure = assertThrows(IllegalStateException.class, () -> staged(
                stage(TransactionMode.AT, new Update("saveAt", two.source()), two, (tx, r, u) -> write(tx, r, u, "upsert", "A", 7)),
                stage(TransactionMode.LOCAL, new Update("saveLocal", one.source()), one, (tx, r, u) -> {
                    write(tx, r, u, "upsert", "A", 5);
                    throw new IllegalStateException("LOCAL_STAGE_FAILED");
                })));
        assertEquals("LOCAL_STAGE_FAILED", failure.getMessage());
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(Integer.valueOf(1), qty(one, "A"));
        assertEquals("the committed AT stage is restored", Integer.valueOf(1), qty(two, "A"));
        assertSame(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void localAndXaStagesOnTwoDataSourcesFailBeforeAnythingRuns() throws Exception {
        var failure = assertThrows(IllegalStateException.class, () -> staged(
                stage(TransactionMode.LOCAL, new Update("saveLocal", one.source()), one, (tx, r, u) -> write(tx, r, u, "upsert", "A", 5)),
                stage(TransactionMode.XA, new Update("saveXa", two.source()), two, (tx, r, u) -> write(tx, r, u, "upsert", "A", 6))));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("SPP_XA_MULTI_DATASOURCE: "));
        assertTrue(connections.isEmpty());
        assertEquals(Integer.valueOf(1), qty(one, "A"));
        assertEquals(Integer.valueOf(1), qty(two, "A"));
    }
}
