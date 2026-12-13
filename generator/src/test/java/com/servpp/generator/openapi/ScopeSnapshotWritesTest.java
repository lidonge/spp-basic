package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.test.GeneratedApp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * An APP scope snapshot rule of a writing update ({@code snapshot(tag.tagCode)}) writes its snapshot when the update
 * runs in a LOCAL transaction block (a LocalTx block calls the update's $body directly, without the participant
 * decoration the snapshot used to hang on), and does not when the block rolls back.
 */
public class ScopeSnapshotWritesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String URL = "jdbc:h2:mem:scope-snapshots;DB_CLOSE_DELAY=-1";

    @Test public void aLocalBlockWritesTheScopeSnapshotOfItsUpdate() throws Exception {
        Path root = temp.getRoot().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("tagging.spp"), """
                domain tagging;
                Enum Fault { REJECTED }
                Contract Receipt short receipt { String receiptNumber; String note; }
                Role Tag short tag { String tagCode; String note; }
                atomic update storeReceipt(Receipt, Tag);
                atomic check accepted(Receipt) { require(receipt.note != "reject", Fault.REJECTED); }
                Scenario record(Receipt, Tag) {
                    transaction { storeReceipt; accepted; }
                }
                """);
        Files.writeString(source.resolve("tagging.app"), """
                domain tagging;
                application receipts { deploy tagging; }
                transactions { mode: LOCAL; resource: records; }
                tables contracts { table RECEIPTS(Receipt) { primarykey(Receipt.receiptNumber); } }
                tables roles { table TAGS(Tag) { primarykey(Tag.tagCode); } }
                scope { local {
                    persist receipt insert keys (receiptNumber) snapshot(tag.tagCode) storeReceipt;
                } }
                phy { repository records {
                    adapter jdbcObjectRepository;
                    config default = true;
                    config appDdlTables = true;
                    config datasourceUrl = "%s"; config driverClassName = "org.h2.Driver";
                } }
                """.formatted(URL));
        GeneratedDatabaseFixture.run(root, source, "tagging", DatabaseFixture.class, "run");
    }

    public static class DatabaseFixture {
        public static void main(String[] args) throws Exception {
            var source = new DriverManagerJdbcDataSource("org.h2.Driver", URL, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var runtime = GeneratedApp.boot(source, mapper);
            runtime.install("receipts");
            var requestType = Class.forName("generated.tagging.model.RecordRequest");
            runtime.execute("tagging.record", mapper.convertValue(Map.of(
                    "receipt", Map.of("receiptNumber", "R1", "note", "ok"),
                    "tag", Map.of("tagCode", "T1", "note", "first")), requestType));
            try { runtime.execute("tagging.record", mapper.convertValue(Map.of(
                    "receipt", Map.of("receiptNumber", "R2", "note", "reject"),
                    "tag", Map.of("tagCode", "T2", "note", "second")), requestType)); }
            catch (RuntimeException rejected) { /* the check rejects the block */ }
            try (var connection = source.getConnection()) {
                assertEquals("first", note(connection, "T1"));
                assertNull("a rolled-back block writes no snapshot", note(connection, "T2"));
                try (var rows = connection.createStatement().executeQuery("SELECT COUNT(*) FROM RECEIPTS WHERE receiptNumber = 'R2'")) {
                    rows.next();
                    assertEquals(0, rows.getInt(1));
                }
            }
        }

        private static String note(java.sql.Connection connection, String code) throws Exception {
            try (var query = connection.prepareStatement("SELECT note FROM TAGS WHERE tagCode = ?")) {
                query.setString(1, code);
                try (var row = query.executeQuery()) { return row.next() ? row.getString(1) : null; }
            }
        }
    }
}
