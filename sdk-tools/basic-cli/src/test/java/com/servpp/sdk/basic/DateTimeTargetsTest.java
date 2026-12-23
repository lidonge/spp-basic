package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * DateTime (an instant in UTC, millisecond precision) on the three targets: one suite (src/test/resources/datetime-instants,
 * instants.spptest, built from text-cases.txt) runs on native, Spring and TypeScript with the same results and rejection
 * codes. Every target runs in a zone other than UTC (JVM Asia/Shanghai, Node America/Chicago, PostgreSQL session
 * Asia/Tokyo) so that t.date and the storage round trip cannot lean on the default zone. The Spring cells run with
 * -Dspp.spring.verifyGeneratedProjects=true (and on PostgreSQL when SPP_TS_TEST_DATABASE_URL is set), the TypeScript
 * cell when SPP_TS_TEST_DATABASE_URL is set. The DateTime helpers are written only into projects that use DateTime;
 * the Date helpers stay byte-identical.
 */
public class DateTimeTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static final Path FIXTURE = Path.of("src/test/resources/datetime-instants").toAbsolutePath();
    static final int SUITE_TESTS = 53;

    private Path source(String datasource, String driver) throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("instants.spp", "instants.app", "instants.spptest")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("instants.phy"), """
                domain instants;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; config table = "records"; }
                    backend instantsDb { adapter localJdbc; at instantsResource; repository records;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; }
                } }
                """.formatted(datasource, driver));
        return source;
    }

    @Test public void nativeRunsTheSuiteInAZoneOtherThanUtc() throws Throwable {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            Path source = source("jdbc:h2:mem:instants;DB_CLOSE_DELAY=-1", "org.h2.Driver");
            assertEquals(SUITE_TESTS, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("instants.spptest")));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test public void nativeOpenApiDescribesAnInstantAsDateTimeText() throws Exception {
        Path source = source("jdbc:h2:mem:instants_api;DB_CLOSE_DELAY=-1", "org.h2.Driver");
        Path output = temporary.getRoot().toPath().resolve("native-api");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        Path yaml;
        try (var files = Files.walk(output)) {
            yaml = files.filter(file -> file.getFileName().toString().endsWith(".spp.yaml")).findFirst().orElseThrow();
        }
        var api = new com.fasterxml.jackson.databind.ObjectMapper(new com.fasterxml.jackson.dataformat.yaml.YAMLFactory())
                .readTree(Files.readString(yaml));
        var at = api.findValue("Stamp").at("/properties/at");
        assertEquals(at.toString(), "string", at.path("type").asText());
        assertEquals(at.toString(), "date-time", at.path("format").asText());
        var day = api.findValue("Stamp").at("/properties/day");
        assertEquals(day.toString(), "date", day.path("format").asText());
    }

    @Test public void springRunsTheSuiteInAZoneOtherThanUtcAndWritesTheHelperOnlyWhenUsed() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = source("jdbc:h2:mem:instants;DB_CLOSE_DELAY=-1", "org.h2.Driver");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        Path pkg = out.resolve("src/main/java/com/servpp/generated");
        assertTrue("DateTime helper written", Files.exists(pkg.resolve("SppDateTimes.java")));
        if (Files.exists(pkg.resolve("SppDates.java")))
            assertFalse("SppDates.java keeps only Date", Files.readString(pkg.resolve("SppDates.java")).contains("Instant"));
        String ddl = schema(out);
        assertTrue(ddl, ddl.toUpperCase(java.util.Locale.ROOT).contains("TIMESTAMP(3)"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verifyInZone(out, "Asia/Shanghai");

        String pg = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (pg != null && Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path pgOut = temporary.getRoot().toPath().resolve("spring-pg");
            Path pgSource = source(jdbcUrl(pg, "Asia/Tokyo"), "org.postgresql.Driver");
            Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", pgSource.toString(), "--tests", pgSource.toString(),
                    "--environment", "testing", "--out", pgOut.toString()});
            verifyInZone(pgOut, "Asia/Shanghai");
        }
    }

    @Test public void springProjectsWithoutDateTimeGetNoDateTimeHelper() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring-dates");
        Path source = Path.of("src/test/resources/ts-date-calculations").toAbsolutePath();
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--out", out.toString()});
        assertFalse(Files.exists(out.resolve("src/main/java/com/servpp/generated/SppDateTimes.java")));
        assertTrue(Files.exists(out.resolve("src/main/java/com/servpp/generated/SppDates.java")));
    }

    @Test public void typeScriptRunsTheSuiteInZonesOtherThanUtcAndWritesTheHelperOnlyWhenUsed() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source("jdbc:postgresql://localhost/instants", "org.postgresql.Driver");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        assertTrue("DateTime helper written", Files.exists(out.resolve("src/datetimes.ts")));
        try (var resource = Main.class.getResourceAsStream("/ts-nest/src/dates.ts")) {
            assertEquals("dates.ts stays byte-identical", new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8),
                    Files.readString(out.resolve("src/dates.ts")));
        }
        String api = Files.readString(out.resolve("openapi.json"));
        assertTrue(api, api.contains("\"date-time\""));
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database == null) return;
        String separator = database.contains("?") ? "&" : "?";
        runTs(out, "suite-instants", database + separator + "options=-c%20TimeZone%3DAsia%2FTokyo", "America/Chicago");
    }

    @Test public void typeScriptProjectsWithoutDateTimeGetNoDateTimeHelper() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts-dates");
        Path source = Path.of("src/test/resources/ts-date-calculations").toAbsolutePath();
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--out", out.toString()});
        assertFalse(Files.exists(out.resolve("src/datetimes.ts")));
        assertTrue(Files.exists(out.resolve("src/dates.ts")));
    }

    private static String schema(Path project) throws Exception {
        var text = new StringBuilder();
        try (var files = Files.walk(project.resolve("src/main/resources"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".sql")).toList()) text.append(Files.readString(file));
        }
        return text.toString();
    }

    static String jdbcUrl(String postgres, String zone) {
        var uri = java.net.URI.create(postgres);
        String user = uri.getUserInfo() == null ? "" : uri.getUserInfo();
        String[] parts = user.split(":", 2);
        String url = "jdbc:postgresql://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort()) + uri.getPath()
                + "?options=-c%20TimeZone%3D" + zone.replace("/", "%2F");
        if (!parts[0].isEmpty()) url += "&user=" + parts[0];
        if (parts.length > 1) url += "&password=" + parts[1];
        return url;
    }

    static void verifyInZone(Path project, String zone) throws Exception {
        String repository = System.getProperty("maven.repo.local");
        var command = new java.util.ArrayList<>(List.of("mvn", "-B", "verify", "-Duser.timezone=" + zone, "-DargLine=-Duser.timezone=" + zone));
        if (repository != null) command.add("-Dmaven.repo.local=" + repository);
        Path log = project.resolve("verify.log");
        var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("TZ", zone);
        Process maven = builder.start();
        try {
            assertTrue("Emitted Maven project timed out", maven.waitFor(5, TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, maven.exitValue());
        } finally {
            if (maven.isAlive()) maven.destroyForcibly();
        }
    }

    static void runTs(Path output, String suite, String database, String zone) throws Exception {
        Path log = output.resolve("run.log");
        for (var command : List.of(List.of("npm", "ci", "--no-audit", "--no-fund"),
                List.of("npm", "run", "build"), List.of("npm", "test", "--", suite))) {
            var builder = new ProcessBuilder(command).directory(output.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            builder.environment().put("DATABASE_URL", database);
            builder.environment().put("TZ", zone);
            var process = builder.start();
            if (!process.waitFor(5, TimeUnit.MINUTES)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new AssertionError("Timed out: " + command + "\n" + Files.readString(log));
            }
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
        if (System.getenv("SPP_TS_TEST_LOG") != null) System.out.println(Files.readString(log));
    }
}
