package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.fail;
import static org.junit.Assert.assertTrue;

/** Community (LOCAL, one PostgreSQL database) gaps of the ts-nest target: composite keys, several repositories, loops. */
public class TsCommunityGapsEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path emit(String resource) throws Exception {
        Path source = Path.of("src", "test", "resources", resource).toAbsolutePath();
        Path output = temporary.getRoot().toPath().resolve(resource);
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--tests", source.toString(), "--out", output.toString()});
        return output;
    }

    @Test public void compositeForeignKeyKeepsOneColumnPerReferencedKeyPart() throws Exception {
        String schema = Files.readString(emit("ts-composite-keys").resolve("schema.sql"));
        assertTrue(schema, schema.contains("\"PAY_UID\" VARCHAR"));
        assertTrue(schema, schema.contains("\"PAY_CURRENCY\" VARCHAR"));
        assertTrue(schema, schema.contains("ON \"ESCROWS\" (\"PAY_UID\", \"PAY_CURRENCY\")"));
    }

    @Test public void quantumTransferAddressesACompositeKeyByAllItsParts() throws Exception {
        Path output = emit("ts-composite-keys");
        String service = Files.readString(output.resolve("src/service.ts"));
        assertTrue(service, service.contains("keyColumns: [\"UID\", \"CURRENCY\"]"));
        assertTrue(service, service.contains("key: [position.uid, position.currency]"));
        assertTrue(service, service.contains("keyColumns: [\"SEQ\"]"));
        String settlement = Files.readString(output.resolve("src/settlement.ts"));
        assertTrue(settlement, settlement.contains("\"spp-composite:\""));
    }

    @Test public void databaseSuitesBoundConcurrentSchemaCreationAndCleanup() throws Exception {
        Path output = emit("ts-multi-repository");
        String config = Files.readString(output.resolve("vitest.config.ts"));
        assertTrue("Unbounded schema DDL can exhaust PostgreSQL shared locks: " + config,
                config.contains("maxWorkers: 4,"));
    }

    @Test public void severalRepositoriesOnOneDatasourceEmitOneSchema() throws Exception {
        String schema = Files.readString(emit("ts-multi-repository").resolve("schema.sql"));
        assertTrue(schema, schema.contains("CREATE TABLE \"LEDGER_ENTRIES\""));
        assertTrue(schema, schema.contains("CREATE TABLE \"DEPOSITS\""));
    }

    @Test public void repositoriesOnDifferentDatasourcesStayOutsideCommunity() throws Exception {
        Path source = temporary.newFolder("two-datasources").toPath();
        Path original = Path.of("src", "test", "resources", "ts-multi-repository").toAbsolutePath();
        for (String name : new String[]{"split.app", "split.phy", "split.spp"}) {
            String text = Files.readString(original.resolve(name));
            if (name.endsWith(".phy")) {
                int second = text.indexOf("repository depositRecords");
                String url = "jdbc:h2:mem:split;DB_CLOSE_DELAY=-1";
                int at = text.indexOf(url, second);
                text = text.substring(0, at) + "jdbc:h2:mem:other;DB_CLOSE_DELAY=-1" + text.substring(at + url.length());
            }
            Files.writeString(source.resolve(name), text);
        }
        try {
            Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                    "--out", temporary.getRoot().toPath().resolve("two-out").toString()});
            fail("A second datasource must be rejected");
        } catch (Exception expected) {
            // The LOCAL deployment check of the compiler already refuses separate stores.
            assertTrue(String.valueOf(expected), expected.getMessage().contains("Check local compiler diagnostics"));
        }
    }

    @Test public void generalStatementsInAQuantumUpdateFailWithTheDocumentedMessage() throws Exception {
        Path source = temporary.newFolder("general-statements").toPath();
        Path original = Path.of("src", "test", "resources", "ts-quantum-loops").toAbsolutePath();
        for (String name : new String[]{"carry.app", "carry.phy", "carry.spp"}) {
            String text = Files.readString(original.resolve(name));
            text = text.replace("balance.energy -> balance.spent : gift.wh;",
                    "balance.energy -> balance.spent : gift.wh;\n    balance.bucket = \"used\";");
            Files.writeString(source.resolve(name), text);
        }
        for (String target : new String[]{"ts-nest", "spring-mybatis"}) {
            try {
                Main.run(new String[]{"build", "--target", target, "--source", source.toString(),
                        "--out", temporary.getRoot().toPath().resolve("general-" + target).toString()});
                fail("A general statement in a quantum update must be rejected on " + target);
            } catch (Exception expected) {
                String message = String.valueOf(expected.getMessage());
                assertTrue(target + ": " + message, message.contains("spendEnergy"));
                assertTrue(target + ": " + message, message.contains("use the native target"));
                assertTrue(target + ": " + message, message.contains("docs/design/emit-typescript-nest.md"));
            }
        }
    }

    @Test public void pickedHoldersInsideALoopAreAlsoInScopeWhenStaging() throws Exception {
        String service = Files.readString(emit("ts-quantum-loops").resolve("src/service.ts"));
        // The pick is emitted once in the lock loop and once in the stage loop.
        int picks = service.split("let \\$local_source: model.Band \\| null = null;", -1).length - 1;
        assertTrue(service, picks == 2);
        // A nested participant may be a quantum update argument.
        assertTrue(service, service.contains("for (const $local_move of requireParticipant(batch.plan).moves ?? [])"));
        // The balance callback does not shadow a participant named balance.
        assertTrue(service, service.contains("hydrate: ($balance) => { balance.energy = $balance; }"));
    }

    @Test public void storedScalarArrayIsAJsonColumn() throws Exception {
        Path output = emit("ts-quantum-loops");
        assertTrue(Files.readString(output.resolve("schema.sql")).contains("\"TIERS\" TEXT"));
        String storage = Files.readString(output.resolve("src/storage/Band.ts"));
        assertTrue(storage, storage.contains("\"TIERS\": writeStoredJson(value.tiers)"));
        assertTrue(storage, storage.contains("readStoredJson(row[\"TIERS\"]"));
    }
}
