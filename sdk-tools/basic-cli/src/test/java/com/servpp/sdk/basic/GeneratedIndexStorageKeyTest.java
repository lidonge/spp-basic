package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** Indexes are exactly the declared ones (no per-column derivation) and the APP key {@code storage} (PostgreSQL only). */
public class GeneratedIndexStorageKeyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain vault;
            Entity Product short product, products { String productId; String label; String kind; int rank; }
            """;

    private static final String APP = """
            domain vault;
            tables entities {
                table PRODUCT(Product) {
                    %s
                    primarykey(Product.productId);
                    index byKindRank(Product.kind, Product.rank);
                    index(Product.label);
                    index(Product.kind, Product.label);
                }
            }
            """;

    private String generated(String keys) throws Exception {
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("vault.spp"), SPP);
        Files.writeString(input.resolve("vault.app"), APP.formatted(keys));
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", input.toString(), "--output", output.toString()});
        var files = new TreeMap<String, String>();
        try (var walk = Files.walk(output)) {
            for (Path file : walk.filter(Files::isRegularFile).toList())
                if (file.toString().endsWith("ProductTable.java")) files.put(file.getFileName().toString(), Files.readString(file));
        }
        assertEquals(files.toString(), 1, files.size());
        return files.values().iterator().next().replace("\\\"", "\"");
    }

    @Test public void onlyDeclaredIndexesAreCreatedAnonymousOnesAsOneCompositeIndex() throws Exception {
        String table = generated("");
        assertTrue(table, table.contains("\"PRODUCT_BYKINDRANK\" on \"PRODUCT\" (\"KIND\", \"RANK\")"));
        assertTrue(table, table.contains("\"PRODUCT_IDX_LABEL\" on \"PRODUCT\" (\"LABEL\")"));
        assertTrue(table, table.contains("\"PRODUCT_IDX_KIND_LABEL\" on \"PRODUCT\" (\"KIND\", \"LABEL\")"));
        assertFalse("no derived single-column index", table.contains("\"PRODUCT_IDX_KIND\" on") || table.contains("\"PRODUCT_IDX_RANK\" on"));
        assertFalse(table, table.contains("alter table \"PRODUCT\" set"));
    }

    @Test public void storageKeyAddsAnAlterTableToTheStatementsOfPostgresOnly() throws Exception {
        String table = generated("storage: fillfactor=70, autovacuum_vacuum_scale_factor=0, autovacuum_vacuum_threshold=200;");
        String[] lines = table.split("\n");
        String portable = null, postgres = null;
        for (String line : lines) {
            if (line.contains("String[] DDL =")) portable = line;
            if (line.contains("String[] DDL_POSTGRES =")) postgres = line;
        }
        assertNotNull(table, postgres);
        assertFalse(portable, portable.contains("fillfactor"));
        assertTrue(postgres, postgres.contains("alter table \"PRODUCT\" set (fillfactor=70, autovacuum_vacuum_scale_factor=0, autovacuum_vacuum_threshold=200)"));
    }

    @Test public void unknownDuplicateAndOutOfRangeParametersAreRejected() {
        for (String keys : new String[] {"storage: toast_tuple_target=100;", "storage: fillfactor=5;", "storage: fillfactor=70, fillfactor=80;",
                "storage: fillfactor=70; storage: fillfactor=80;", "storage: autovacuum_enabled=1;", "storage: fillfactor=abc;"})
            assertThrows(keys, Throwable.class, () -> generated(keys));
    }
}
