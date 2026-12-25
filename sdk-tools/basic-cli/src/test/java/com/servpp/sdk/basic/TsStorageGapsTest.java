package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class TsStorageGapsTest {
    private static final Path FIXTURES = Path.of("src/test/resources/ts-storage-gaps");

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void writesUnversionedCollectionsAndAssignsExplicitInsertNumbers() throws Exception {
        Path source = persistenceSource();
        Path output = build(source);
        String service = Files.readString(output.resolve("src/service.ts"));
        assertTrue(service.contains("for (const $member of receipts)"));
        assertTrue(service.contains("await repository.insertReceipt(trx, $member, \"upsert\");"));
        assertTrue(service.contains("await repository.insertReceipt(trx, $member, \"insertIfAbsent\");"));
        assertTrue(service.contains("await repository.deleteReceipt(trx, $member);"));
        assertTrue(service.contains("receipt.code = \"RC-\" + uuid7();"));
        assertTrue(service.contains("import { uuid7 } from './numbers';"));
        assertTrue(Files.readString(output.resolve("src/numbers.ts")).endsWith(Files.readString(Path.of("src/main/resources/ts-nest/src/numbers.ts"))));
        Files.copy(FIXTURES.resolve("persistence/persistence.test.ts"), output.resolve("persistence.test.ts"));
        ConcurrentSettleTsTargetTest.runPostgres(output, "persistence.test.ts", false);
    }

    @Test public void dynamicMyBatisDiagnosticsNameTheTagAndTheStaticForm() throws Exception {
        Path source = persistenceSource();
        for (var example : List.of(
                new String[]{"if", "<if test=\"filter.code != null\">where code = #{filter.code}</if>", "static SQL"},
                new String[]{"include", "<include refid=\"filter\"/>", "inline the referenced SQL fragment"})) {
            Files.writeString(source.resolve("mappers/receipts.xml"), """
                    <mapper namespace="receipts">
                      <sql id="filter">where code = #{filter.code}</sql>
                      <select id="count" resultType="result">select count(*) as quantity from RECEIPT %s</select>
                    </mapper>
                    """.formatted(example[1]));
            var error = assertThrows(CompilationException.class, () -> build(source));
            assertEquals("TS_TARGET_UNSUPPORTED", error.code());
            assertTrue(error.getMessage(), error.getMessage().contains("MyBatis <" + example[0] + ">"));
            assertTrue(error.getMessage(), error.getMessage().contains(example[2]));
        }
    }

    @Test public void mappedQueriesKeepQuotedIdentifiers() throws Exception {
        Path source = persistenceSource();
        Files.writeString(source.resolve("mappers/receipts.xml"), """
                <mapper namespace="receipts">
                  <select id="count" resultType="result">
                    select count(*) as "QUANTITY" from "RECEIPT" r where (#{filter.code} is null or r."CODE" = #{filter.code})
                  </select>
                </mapper>
                """);
        Path output = build(source);
        String queries = Files.readString(output.resolve("src/queries.ts"));
        assertTrue(queries, queries.contains("from \\\"RECEIPT\\\" \\\"R\\\" where"));
        assertTrue(queries, queries.contains("\\\"R\\\".\\\"CODE\\\" = $2::text"));
        Files.copy(FIXTURES.resolve("persistence/persistence.test.ts"), output.resolve("persistence.test.ts"));
        ConcurrentSettleTsTargetTest.runPostgres(output, "persistence.test.ts", false);
    }

    @Test public void versionedWritesReuseInsertRevisionsAndReturnAssignedNumbers() throws Exception {
        Path output = build(FIXTURES.resolve("revisions"));
        ConcurrentSettleTsTargetTest.runPostgres(output, "suite-entries-1-entries-spptest.test.ts", false);
    }

    @Test public void booleanKeyPartsLockAndUpdateSeparatePositions() throws Exception {
        Path source = temporary.newFolder().toPath();
        var wallet = Path.of("src/test/resources/analysis-stages/full");
        Files.copy(wallet.resolve("wallet.phy"), source.resolve("wallet.phy"));
        Files.writeString(source.resolve("wallet.spp"), Files.readString(wallet.resolve("wallet.spp"))
                .replace("Entity Wallet {", "Entity Wallet {\n    boolean trial;")
                .replace("wallet.balance: [0, null]; };\n    }\n    insertReceipt;",
                        "wallet.balance: [0, null]; };\n        insertReceipt;\n    }"));
        Files.writeString(source.resolve("wallet.app"), Files.readString(wallet.resolve("wallet.app"))
                .replace("primarykey(Wallet.code)", "primarykey(Wallet.code, Wallet.trial)")
                .replace("(code == wallet.code)", "(code == wallet.code and trial == wallet.trial)"));
        Files.copy(FIXTURES.resolve("boolean-keys.spptest"), source.resolve("wallet.spptest"));
        Path output = build(source);
        String service = Files.readString(output.resolve("src/service.ts"));
        assertTrue(service.contains("keyColumns: [\"CODE\", \"TRIAL\"]"));
        assertTrue(service.contains("key: [wallet.code, wallet.trial]"));
        ConcurrentSettleTsTargetTest.runPostgres(output, "suite-walletdemo-1-wallet-spptest.test.ts", false);
    }

    @Test public void crossDomainPlayedEndpointsUseRenamedKeysInProviderOrder() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String file : List.of("balances.spp", "balances.app", "balances.phy",
                "booking.spp", "booking.app", "booking.phy", "booking.spptest"))
            Files.copy(FIXTURES.resolve("played").resolve(file), source.resolve(file));
        Path output = build(source);
        String service = Files.readString(output.resolve("src/domains/booking/service.ts"));
        assertTrue(service.contains("keyColumns: [\"LABEL\", \"SLOT\"]"));
        assertTrue(service.contains("key: [source.code, source.pocket]"));
        ConcurrentSettleTsTargetTest.runPostgres(output, "suite-booking-1-booking-spptest.test.ts", false);
    }

    @Test public void linkedInsertDoesNotCompareTheNarrowedMode() throws Exception {
        // Petstore SHOP_CART_LINES is a linked (relationship) table: insert rejects every mode but 'insert'.
        // Comparing the narrowed mode with 'upsert'/'insertIfAbsent' afterwards failed strict tsc (TS2367).
        Path output = build(Path.of("../../examples/demos/petstore/src/main/spp").toAbsolutePath().normalize());
        String storage = Files.readString(output.resolve("src/domains/petshop/storage/CartLine.ts")).replace('"', '\'');
        String insert = storage.substring(storage.indexOf("export async function insertCartLine("));
        insert = insert.substring(0, insert.indexOf("\n}\n"));
        assertTrue(insert, insert.contains("PERSISTENCE_RELATIONSHIP_INSERT_REQUIRED"));
        assertFalse(insert, insert.contains("mode !== 'upsert'"));
        assertFalse(insert, insert.contains("mode === 'insertIfAbsent'"));
    }

    private Path persistenceSource() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String file : List.of("receipts.spp", "receipts.app", "receipts.phy"))
            Files.copy(FIXTURES.resolve("persistence").resolve(file), source.resolve(file));
        Files.createDirectory(source.resolve("mappers"));
        Files.copy(FIXTURES.resolve("persistence/mappers/receipts.xml"), source.resolve("mappers/receipts.xml"));
        return source;
    }

    private Path build(Path source) throws Exception {
        Path output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--environment", "develop", "--out", output.toString()});
        return output;
    }
}
