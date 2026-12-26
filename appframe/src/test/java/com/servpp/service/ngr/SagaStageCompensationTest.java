package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.repository.RepositoryParticipantSnapshots;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionOutcomes;
import com.servpp.service.transaction.TransactionPropagation;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.Before;
import org.junit.Test;

/**
 * Automatic technical compensation of committed local SAGA stages in Community ({@link SagaStageImages}): a
 * later stage's failure puts back the rows the committed stages' generated writes found (inserts deleted, updates and
 * deletes restored), newest stage first, on a LocalTx of their own; the failure is then a clean rollback. A row written
 * by someone else after the stage committed makes the compensation fail (UNKNOWN, with the reason); writes of
 * irreversible services are left to the business fail path; writes without row images still need compensation they
 * cannot get. AT stages of mixed-mode blocks use the same images: StagedMixedModeTest.
 */
public class SagaStageCompensationTest {
    /** A generated update (LocalTx body): its writes record row images. */
    private static class Update implements Service, LocalTxBody {
        private final String name;
        Update(String name) { this.name = name; }
        public String getName() { return name; }
        public Object execute(Object... arguments) { return null; }
        public void $bodyOf(LocalTx tx, Object[] arguments) { }
    }

    /** A remote atomic APP marks {@code irreversible}. */
    private static final class Irreversible implements Service, com.servpp.service.runtime.ScopeMetadataProvider {
        private final String name;
        Irreversible(String name) { this.name = name; }
        public String getName() { return name; }
        public Object execute(Object... arguments) { return null; }
        public boolean isLocalScope() { return false; }
        public String getInputHeaderName() { return null; }
        public String getOutputHeaderName() { return null; }
        public boolean isIrreversibleExternal() { return true; }
    }

    /** A stored object (facts by name). */
    private static Map<String, Object> item(String code, int qty) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", code);
        item.put("qty", qty);
        return item;
    }

    private static final Update SAVE = new Update("saveItems"), MORE = new Update("moreItems");
    private DataSource dataSource;
    private JdbcObjectRepository repository;

    @Before
    public void database() {
        var h2 = new org.h2.jdbcx.JdbcDataSource();
        h2.setURL("jdbc:h2:mem:saga-comp-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        dataSource = h2;
        var json = new ObjectMapper();
        repository = new JdbcObjectRepository(new JdbcObjectSnapshotStore(dataSource, value -> {
            try { return json.writeValueAsString(value); } catch (Exception failure) { throw new IllegalStateException(failure); }
        }), json);
        sagas(stage(SAVE, r -> { write(r, "insert", "A", 1); write(r, "insert", "B", 2); }));
    }

    /** One generated write: the emitted image call, then the repository operation. */
    private static void write(Writes writes, String operation, String id, int qty) {
        Map<String, Object> item = item(id, qty);
        SagaStageImages.beforeWrite(writes.tx, writes.service, writes.repository, "Item", id, item);
        switch (operation) {
            case "insert" -> writes.repository.insert("Item", id, item);
            case "upsert" -> writes.repository.save("Item", id, item);
            case "delete" -> writes.repository.delete("Item", id);
            default -> throw new IllegalArgumentException(operation);
        }
    }

    private record Writes(LocalTx tx, Service service, ObjectRepository repository) { }

    /** The emitted body of a stage: its own LocalTx on the data source, the update's writes on its connection. */
    private LocalBlocks.Stage stage(Service update, Consumer<Writes> body) {
        return stage(TransactionMode.SAGA, update, body);
    }

    private LocalBlocks.Stage stage(TransactionMode mode, Service update, Consumer<Writes> body) {
        return new LocalBlocks.Stage(mode, new Service[]{update}, () -> {
            try (LocalTx tx = LocalTx.begin(dataSource)) {
                try {
                    body.accept(new Writes(tx, update, repository.on(tx.connection())));
                    SourceTransactionBoundary.assertCommittable();
                    tx.commit();
                } catch (RuntimeException | Error failure) { tx.fail(failure); throw failure; }
            } catch (SQLException sql) { throw new IllegalStateException(sql); }
        });
    }

    private static LocalBlocks.Stage failing(String message) {
        return new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{MORE}, () -> { throw new IllegalStateException(message); });
    }

    private static void sagas(LocalBlocks.Stage... stages) {
        LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0], stages);
    }

    /** Every stored column of every Item row (payload, revision token, timestamp), by id. */
    private Map<String, List<Object>> rows() throws SQLException {
        Map<String, List<Object>> rows = new LinkedHashMap<>();
        try (var connection = dataSource.getConnection(); var result = connection.createStatement().executeQuery(
                "select * from spp_object_snapshot where object_type = 'Item' order by object_id")) {
            int columns = result.getMetaData().getColumnCount();
            while (result.next()) {
                List<Object> row = new ArrayList<>();
                for (int i = 1; i <= columns; i++) row.add(result.getString(i));
                rows.put(result.getString("object_id"), row);
            }
        }
        return rows;
    }

    private String payload(String id) throws SQLException {
        try (var connection = dataSource.getConnection(); var statement = connection.prepareStatement(
                "select payload_json from spp_object_snapshot where object_type = 'Item' and object_id = ?")) {
            statement.setString(1, id);
            try (var result = statement.executeQuery()) { return result.next() ? result.getString(1) : null; }
        }
    }

    @Test
    public void aLaterFailureRestoresTheRowsOfTheCommittedStage() throws Exception {
        var before = rows();
        var failure = assertThrows(IllegalStateException.class, () -> sagas(
                stage(SAVE, r -> { write(r, "insert", "C", 3); write(r, "upsert", "A", 9); write(r, "delete", "B", 0); }),
                failing("LATER_STAGE")));
        assertEquals("LATER_STAGE", failure.getMessage());
        assertEquals(0, failure.getSuppressed().length);
        assertEquals("inserted row deleted, updated and deleted rows put back exactly", before, rows());
        assertSame(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void committedStagesAreCompensatedNewestFirst() throws Exception {
        var before = rows();
        assertThrows(IllegalStateException.class, () -> sagas(
                stage(SAVE, r -> write(r, "upsert", "A", 5)),
                stage(MORE, r -> { write(r, "upsert", "A", 7); write(r, "insert", "D", 4); }),
                failing("THIRD")));
        assertEquals(before, rows());
    }

    @Test
    public void aStageWithoutAFailureStaysCommitted() throws Exception {
        sagas(stage(SAVE, r -> write(r, "upsert", "A", 6)), stage(MORE, r -> write(r, "insert", "E", 1)));
        assertTrue(payload("A").contains("6"));
        assertTrue(payload("E") != null);
    }

    @Test
    public void aRowWrittenByOthersAfterTheStageCommittedIsNotOverwritten() throws Exception {
        var failure = assertThrows(IllegalStateException.class, () -> sagas(
                stage(SAVE, r -> write(r, "upsert", "A", 9)),
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{MORE}, () -> {
                    // Another request writes A after the first stage committed.
                    try (var connection = dataSource.getConnection()) {
                        connection.createStatement().executeUpdate("update spp_object_snapshot set payload_json = '{\"code\":\"A\",\"qty\":42}'"
                                + " where object_type = 'Item' and object_id = 'A'");
                    } catch (SQLException sql) { throw new IllegalStateException(sql); }
                    throw new IllegalStateException("SECOND");
                })));
        assertEquals("SECOND", failure.getMessage());
        assertEquals(1, failure.getSuppressed().length);
        assertTrue(failure.getSuppressed()[0].getMessage(), failure.getSuppressed()[0].getMessage().startsWith("SAGA_COMPENSATION_CONFLICT: Item:A"));
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals("the other request's write stays", "{\"code\":\"A\",\"qty\":42}", payload("A"));
    }

    @Test
    public void aFailedCompensationRollsBackItsOwnTransaction() throws Exception {
        // The newest object (A) conflicts; the older insert (F) of the same stage must not be undone alone.
        var failure = assertThrows(IllegalStateException.class, () -> sagas(
                stage(SAVE, r -> { write(r, "insert", "F", 1); write(r, "upsert", "A", 9); }),
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{MORE}, () -> {
                    try (var connection = dataSource.getConnection()) {
                        connection.createStatement().executeUpdate("update spp_object_snapshot set revision_token = 'other'"
                                + " where object_type = 'Item' and object_id = 'A'");
                    } catch (SQLException sql) { throw new IllegalStateException(sql); }
                    throw new IllegalStateException("SECOND");
                })));
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertTrue(payload("F") != null);
    }

    @Test
    public void writesOfAnIrreversibleServiceAreLeftToTheBusinessFailPath() throws Exception {
        var vendor = new Irreversible("submitVendor");
        var failure = assertThrows(IllegalStateException.class, () -> sagas(
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE, vendor}, () -> {
                    try (LocalTx tx = LocalTx.begin(dataSource)) {
                        var r = repository.on(tx.connection());
                        write(new Writes(tx, SAVE, r), "insert", "Y", 1);
                        write(new Writes(tx, vendor, r), "insert", "X", 1);
                        tx.commit();
                    } catch (SQLException sql) { throw new IllegalStateException(sql); }
                }),
                failing("LATER")));
        assertEquals("LATER", failure.getMessage());
        assertEquals("the reversible write is compensated", null, payload("Y"));
        assertTrue("the irreversible call's effect stays for the business fail path", payload("X") != null);
        assertNotEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
    }

    /**
     * A compensated stage puts the participants' read revisions back with its rows: a revision the participant read in
     * the stage is gone again, as after a LOCAL rollback (the restored row carries the revision from before the stage).
     */
    @Test
    public void compensationPutsBackTheReadRevisionsOfTheStage() throws Exception {
        Map<String, Object> participant = item("A", 1);
        RepositoryParticipantSnapshots.advanced(participant, repository, "Item", "A", "BEFORE");
        assertThrows(IllegalStateException.class, () -> sagas(
                stage(SAVE, w -> {
                    write(w, "upsert", "A", 5);
                    RepositoryParticipantSnapshots.advanced(participant, repository, "Item", "A", "IN-STAGE");
                }),
                failing("LATER")));
        assertEquals("BEFORE", RepositoryParticipantSnapshots.requireRevision(participant, repository, "Item", "A"));
    }

    @Test
    public void irreversibleUpdateWithoutAnImageCallKeepsItsRevision() throws Exception {
        var vendor = new Irreversible("submitVendor");
        var participant = item("X", 1);
        checkMixedRows(participant, stage(vendor, w -> externalWrite(participant)), failing("LATER"));
    }

    @Test
    public void irreversibleImageCallWithoutAnUpdateDeclarationKeepsItsRevision() throws Exception {
        var participant = item("X", 1);
        checkMixedRows(participant, stage(SAVE, w -> {
            write(new Writes(w.tx, new Irreversible("submitVendor"), w.repository), "insert", "X", 1);
            advance(participant, "X", "AFTER-IRREVERSIBLE");
        }), failing("LATER"));
    }

    @Test
    public void sharedLocalRollbackKeepsTheIndependentIrreversibleRevision() throws Exception {
        var participant = item("X", 1);
        class Local extends Update implements com.servpp.service.repository.RepositoryWriteRuleProvider {
            Local() { super("local"); }
            public Object getRepositoryTransactionResource() { return dataSource; }
            public java.util.Set<String> repositoryFootprint(Object[] args) { return java.util.Set.of(); }
            public void configureRepositoryWrites(java.util.function.Supplier<ObjectRepository> repository) { }
        };
        var local = new Local();
        checkMixedRows(participant,
                stage(TransactionMode.LOCAL, local, w -> {
                    write(w, "insert", "W", 1);
                    advance(participant, "W", "JOINED");
                }),
                stage(new Irreversible("submitVendor"), w -> externalWrite(participant)),
                stage(TransactionMode.LOCAL, local, w -> {
                    write(w, "insert", "Z", 1);
                    advance(participant, "Z", "LOCAL");
                    throw new IllegalStateException("LATER");
                }));
        for (String id : List.of("W", "Z")) {
            assertEquals(null, payload(id));
            assertThrows(IllegalStateException.class, () -> RepositoryParticipantSnapshots.requireRevision(participant, repository, "Item", id));
        }
    }

    private void checkMixedRows(Object participant, LocalBlocks.Stage... stages) throws Exception {
        var block = new ArrayList<LocalBlocks.Stage>();
        block.add(stage(SAVE, w -> {
            write(w, "insert", "Y", 1);
            advance(participant, "Y", "REVERSIBLE");
        }));
        block.addAll(List.of(stages));
        var failure = assertThrows(IllegalStateException.class, () -> sagas(block.toArray(LocalBlocks.Stage[]::new)));
        assertEquals("LATER", failure.getMessage());
        assertEquals("the earlier reversible stage is compensated", null, payload("Y"));
        assertTrue("the irreversible write stays", payload("X") != null);
        assertEquals("AFTER-IRREVERSIBLE", RepositoryParticipantSnapshots.requireRevision(participant, repository, "Item", "X"));
        assertThrows(IllegalStateException.class, () -> RepositoryParticipantSnapshots.requireRevision(participant, repository, "Item", "Y"));
        assertSame(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    private void advance(Object participant, String id, String token) {
        RepositoryParticipantSnapshots.advanced(participant, repository, "Item", id, token);
    }

    private void externalWrite(Object participant) {
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(true);
            repository.on(connection).insert("Item", "X", item("X", 1));
            advance(participant, "X", "AFTER-IRREVERSIBLE");
        } catch (SQLException sql) { throw new IllegalStateException(sql); }
    }

    @Test
    public void failureAfterAnUnobservedExternalCommitRequiresRecovery() throws Exception {
        checkUnobservedCommit(false);
    }

    @Test
    public void aSkippedImageAlsoFlagsAnUnobservedCommitInTheFailingStage() throws Exception {
        checkUnobservedCommit(true);
    }

    private void checkUnobservedCommit(boolean imageOnly) throws Exception {
        var participant = item("X", 1);
        var vendor = new Irreversible("submitVendor");
        var failure = assertThrows(IllegalStateException.class, () -> sagas(
                stage(SAVE, w -> write(w, "insert", "Y", 1)),
                stage(imageOnly ? SAVE : vendor, w -> {
                    if (imageOnly) SagaStageImages.beforeWrite(w.tx, vendor, w.repository, "Item", "X", participant);
                    externalWrite(participant);
                    throw new IllegalStateException("LATER");
                })));
        assertEquals("LATER", failure.getMessage());
        assertEquals(null, payload("Y"));
        assertTrue(payload("X") != null);
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals("IRREVERSIBLE_STAGE_OUTCOME_UNKNOWN", failure.getSuppressed()[0].getMessage());
    }

    @Test
    public void aWriteWithoutARowImageStillNeedsCompensation() {
        ObjectRepository memory = new ObjectRepository() {
            public void save(String objectType, String objectId, Object value) { }
            public Optional<?> find(String objectType, String objectId) { return Optional.empty(); }
            public <T> T hydrate(String objectType, String objectId, T target) { return target; }
        };
        var failure = assertThrows(IllegalStateException.class, () -> sagas(
                new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE}, () -> {
                    try (LocalTx tx = LocalTx.detached()) {
                        SagaStageImages.beforeWrite(tx, SAVE, memory, "Item", "M", item("M", 1));
                        memory.save("Item", "M", item("M", 1));
                        tx.commit();
                    } catch (SQLException sql) { throw new IllegalStateException(sql); }
                }),
                failing("LATER")));
        assertTrue(failure.getSuppressed()[0].getMessage(), failure.getSuppressed()[0].getMessage().startsWith("COMMITTED_STAGE_COMPENSATION_REQUIRED: Item:M"));
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
    }
}
