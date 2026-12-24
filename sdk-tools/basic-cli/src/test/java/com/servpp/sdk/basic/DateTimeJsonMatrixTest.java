package com.servpp.sdk.basic;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Storage cases M10, M11 and M13, with a separate request for the read on each target. */
public class DateTimeJsonMatrixTest {
    private static final Path FIXTURE = Path.of("src/test/resources/datetime-matrix");
    private static final int CASES = 3;
    private static final String ZONE = "Pacific/Auckland";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void M10_M11_M13_nativeH2() throws Throwable {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone(ZONE));
        try {
            Path source = source("jdbc:h2:mem:matrix;DB_CLOSE_DELAY=-1", "org.h2.Driver");
            assertEquals(CASES, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("matrix.spptest")));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test public void M10_M11_M13_springH2() throws Exception {
        spring("spring-h2", "jdbc:h2:mem:matrix;DB_CLOSE_DELAY=-1", "org.h2.Driver");
    }

    @Test public void M10_M11_M13_springPg() throws Exception {
        springDatabase(url -> spring("spring-pg", url, "org.postgresql.Driver"));
    }

    @Test public void M10_M11_M13_typeScriptPg() throws Exception {
        Path source = source("jdbc:postgresql://localhost/matrix", "org.postgresql.Driver");
        Path output = emit(source, "ts-nest", "ts");
        Files.copy(FIXTURE.resolve("suite-matrix-storage.test.ts"), output.resolve("test/suite-matrix-storage.test.ts"));
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database == null) return;
        String log = DateTimeTargetsTest.runTs(output, "suite-matrix", database, ZONE, "Asia/Tokyo");
        assertTrue(log, log.contains("PROBE TimeZone=Asia/Tokyo"));
        assertTrue(log, log.replaceAll("\u001b\\[[0-9;]*m", "").matches("(?s).*Tests\\s+" + (CASES + 1) + " passed.*"));
    }

    private void spring(String variant, String url, String driver) throws Exception {
        Path source = source(url, driver);
        Path output = emit(source, "spring-mybatis", variant);
        Path extra = output.resolve("src/test/java/com/servpp/generated/matrix/ArchiveStorageChecksTest.java");
        Files.createDirectories(extra.getParent());
        String checks = Files.readString(FIXTURE.resolve(extra.getFileName()));
        boolean postgres = "org.postgresql.Driver".equals(driver);
        Files.writeString(extra, checks.replace("EXPECTED_DATABASE", postgres ? "PostgreSQL" : "H2"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            DateTimeTargetsTest.verifyInZone(output, ZONE, postgres ? url : null);
            assertEquals(CASES + 2, DateTimeTargetsTest.springSuiteTests(output, "matrix"));
        }
    }

    private Path emit(Path source, String target, String variant) throws Exception {
        return emit(source, target, variant, "testing");
    }

    private Path emit(Path source, String target, String variant, String environment) throws Exception {
        Path output = temporary.getRoot().toPath().resolve(variant);
        Main.run(new String[]{"build", "--target", target, "--source", source.toString(), "--tests", source.toString(),
                "--environment", environment, "--out", output.toString()});
        return output;
    }

    @Test public void M4_M12_springSnapshotRows() throws Exception {
        springSnapshot("snapshot-h2", "jdbc:h2:mem:datetime_snapshot;DB_CLOSE_DELAY=-1", "org.h2.Driver");
        springDatabase(url -> springSnapshot("snapshot-pg", url, "org.postgresql.Driver"));
    }

    private void springSnapshot(String variant, String url, String driver) throws Exception {
        var output = emit(snapshotSource(url, driver), "spring-mybatis", variant, "develop");
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            DateTimeTargetsTest.verifyInZone(output, ZONE, "org.postgresql.Driver".equals(driver) ? url : null);
            assertEquals(2, DateTimeTargetsTest.springSuiteTests(output, "racks"));
        }
    }

    @Test public void M4_M12_typeScriptRefusesSharedDateTimeMemberRows() throws Exception {
        var source = snapshotSource("jdbc:postgresql://localhost/racks", "org.postgresql.Driver");
        var failure = assertThrows(com.servpp.sdk.CompilationException.class,
                () -> emit(source, "ts-nest", "snapshot-ts", "develop"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("shared member storage for Shelf.blocks")
                && failure.getMessage().contains("DateTime"));
    }

    private Path snapshotSource(String url, String driver) throws Exception {
        Path fixture = FIXTURE.resolveSibling("datetime-snapshot");
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("racks.spp", "racks.app", "racks.spptest")) {
            Files.copy(fixture.resolve(name), source.resolve(name));
        }
        Files.writeString(source.resolve("racks.phy"), Files.readString(fixture.resolve("racks.phy"))
                .replace("jdbc:h2:mem:datetime_snapshot;DB_CLOSE_DELAY=-1", url).replace("org.h2.Driver", driver));
        return source;
    }

    @FunctionalInterface
    interface SpringDatabaseCheck {
        void run(String url) throws Exception;
    }

    static void springDatabase(SpringDatabaseCheck check) throws Exception {
        String postgres = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (postgres == null || !Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        Class.forName("org.postgresql.Driver");
        String name = "spp_matrix_" + UUID.randomUUID().toString().replace("-", "");
        URI base = URI.create(postgres);
        URI database = new URI(base.getScheme(), base.getUserInfo(), base.getHost(), base.getPort(),
                "/" + name, base.getQuery(), null);
        try (var connection = DriverManager.getConnection(DateTimeTargetsTest.jdbcUrl(postgres));
             var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
            try {
                check.run(DateTimeTargetsTest.jdbcUrl(database.toString()));
            } finally {
                statement.execute("DROP DATABASE " + name + " WITH (FORCE)");
            }
        }
    }

    private Path source(String url, String driver) throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("matrix.spp", "matrix.app", "matrix.spptest")) {
            Files.copy(FIXTURE.resolve(name), source.resolve(name));
        }
        Files.writeString(source.resolve("matrix.phy"), """
                domain matrix;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; config table = "matrix_snapshots"; }
                    backend matrixDb { adapter localJdbc; at matrixResource; repository records; quantumStore q;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; }
                    quantumStore q { adapter jdbcQuantum; config datasourceUrl = "%1$s"; config driverClassName = "%2$s";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        config journalTable = "matrix_journal"; config valueTable = "matrix_values"; }
                } }
                """.formatted(url, driver));
        return source;
    }
}
