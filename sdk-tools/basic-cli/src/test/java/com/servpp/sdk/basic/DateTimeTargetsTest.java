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
 * codes. Every target runs in a zone other than UTC so that t.date and the storage round trip cannot lean on the
 * default zone: JVM Asia/Shanghai (pgjdbc sends the JVM zone, so the Spring PostgreSQL session is Asia/Shanghai too),
 * Node America/Chicago with a PostgreSQL session in Asia/Tokyo (a database of its own whose default TimeZone is set, so
 * the generated bootstrap's search_path option stays untouched; both are shown by SHOW). The Spring cells run with
 * -Dspp.spring.verifyGeneratedProjects=true (and on PostgreSQL when SPP_TS_TEST_DATABASE_URL is set), the TypeScript
 * cell when SPP_TS_TEST_DATABASE_URL is set. The DateTime helpers are written only into projects that use DateTime;
 * the Date helpers stay byte-identical.
 */
public class DateTimeTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static final Path FIXTURE = Path.of("src/test/resources/datetime-instants").toAbsolutePath();
    static final int SUITE_TESTS = 63;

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

    /**
     * text-cases.txt and the suite stay in step: every row has one DateTime(text) test and one request test with the
     * row's result, and the literal compiler gives the same answer (accepted, or a diagnostic naming the row's code).
     */
    @Test public void theTextTableIsTheSuiteAndTheLiteralCompiler() throws Exception {
        String suite = Files.readString(FIXTURE.resolve("instants.spptest"));
        var tests = java.util.regex.Pattern.compile("(?ms)^test \"[^\n]*\" scenario (\\w+) \\{\\n(.*?)^\\}$").matcher(suite);
        var found = new java.util.ArrayList<String[]>();
        while (tests.find()) found.add(new String[]{tests.group(1), tests.group(2)});
        var rows = Files.readAllLines(FIXTURE.resolve("text-cases.txt")).stream().filter(line -> !line.startsWith("#") && !line.isEmpty()).toList();
        assertTrue(rows.toString(), rows.size() >= 26);
        for (String row : rows) {
            String input = row.substring(0, row.indexOf('\t')), expected = row.substring(row.indexOf('\t') + 1);
            String quoted = "\"" + input + "\"";
            for (var cell : List.of(List.of("parseStamp", "text = " + quoted + " }", "reply.stamp.parsed == "),
                    List.of("keepStamp", "at = " + quoted + " }", "reply.stamp.at == "))) {
                var matching = found.stream().filter(test -> test[0].equals(cell.get(0)) && test[1].contains(cell.get(1))).toList();
                assertEquals(row + " " + cell.get(0), 1, matching.size());
                String body = matching.get(0)[1];
                assertTrue(row + " " + cell.get(0) + "\n" + body, expected.startsWith("SPP_")
                        ? body.contains("expect rejected " + expected + ";")
                        : body.contains("expect accepted;") && body.contains(cell.get(2) + "\"" + expected + "\";"));
            }
            var errors = literalErrors(quoted);
            if (expected.startsWith("SPP_")) assertTrue(row + " " + errors, errors.stream().anyMatch(e -> e.contains(expected)));
            else assertEquals(row, List.of(), errors);
        }
    }

    private static List<String> literalErrors(String literal) throws Exception {
        Path file = Files.createTempFile("spp-datetime-literal", ".spp");
        Files.writeString(file, "domain clock;\nRole T { DateTime other; }\natomic calculate c(T) { t.other = DateTime(" + literal + "); }\n");
        var project = new com.servpp.lang.models.SppProject();
        try {
            new com.servpp.lang.SppCompiler(file.toFile(), project).compile();
            var errors = new java.util.ArrayList<String>(com.servpp.lang.models.DomainDeploymentValidator.validateBusinessSources(project));
            for (var domain : project.getSppDomainMap().values()) {
                domain.dealEntityToRoleMaps();
                errors.addAll(domain.validateAppDeclarations());
            }
            errors.addAll(com.servpp.lang.models.DomainDeploymentValidator.validate(project));
            errors.removeIf(e -> e.contains("APP quantum store"));
            return errors;
        } catch (Exception | Error failure) {
            return List.of(String.valueOf(failure.getMessage()));
        } finally {
            Files.deleteIfExists(file);
        }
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
        String ddl = schema(out);
        assertTrue(ddl, ddl.contains("TIMESTAMP(3) WITH TIME ZONE"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            verifyInZone(out, "Asia/Shanghai");
            assertEquals(SUITE_TESTS, springSuiteTests(out, "instants"));
        }

        String pg = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (pg != null && Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path pgOut = temporary.getRoot().toPath().resolve("spring-pg");
            Path pgSource = source(jdbcUrl(pg), "org.postgresql.Driver");
            Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", pgSource.toString(), "--tests", pgSource.toString(),
                    "--environment", "testing", "--out", pgOut.toString()});
            verifyInZone(pgOut, "Asia/Shanghai", jdbcUrl(pg));
            assertEquals(SUITE_TESTS, springSuiteTests(pgOut, "instants"));
        }
    }

    @Test public void springProjectsWithoutDateTimeGetNoDateTimeHelper() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring-dates");
        Path source = Path.of("src/test/resources/ts-date-calculations").toAbsolutePath();
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--out", out.toString()});
        assertFalse(Files.exists(out.resolve("src/main/java/com/servpp/generated/SppDateTimes.java")));
        // the emitted SppDates.java is formatted on write; its bytes are compared with the base CLI's output in the
        // byte-identical gate (this project is in that list), the resource itself is unchanged
        assertTrue(Files.exists(out.resolve("src/main/java/com/servpp/generated/SppDates.java")));
    }

    @Test public void typeScriptRunsTheSuiteInZonesOtherThanUtcAndWritesTheHelperOnlyWhenUsed() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source("jdbc:postgresql://localhost/instants", "org.postgresql.Driver");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        assertTrue("DateTime helper written", Files.exists(out.resolve("src/datetimes.ts")));
        try (var resource = Main.class.getResourceAsStream("/ts-nest/src/dates.ts")) {
            assertEquals("dates.ts stays byte-identical",
                    "// Generated by spp ts-nest, do not edit.\n" + new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8),
                    Files.readString(out.resolve("src/dates.ts")));
        }
        String api = Files.readString(out.resolve("openapi.json"));
        assertTrue(api, api.contains("\"date-time\""));
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database == null) return;
        String log = runTs(out, "suite-instants", database, "America/Chicago", "Asia/Tokyo");
        assertTrue(log, log.contains("PROBE TimeZone=Asia/Tokyo search_path=spp_probe"));
        assertTrue(log, log.replaceAll("\u001B\\[[0-9;]*m", "").matches("(?s).*Tests\\s+" + SUITE_TESTS + " passed.*"));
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

    /** The JDBC form of a postgres:// URL; pgjdbc sets the session TimeZone to the JVM zone. */
    static String jdbcUrl(String postgres) {
        var uri = java.net.URI.create(postgres);
        String user = uri.getUserInfo() == null ? "" : uri.getUserInfo();
        String[] parts = user.split(":", 2);
        String url = "jdbc:postgresql://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort()) + uri.getPath();
        if (!parts[0].isEmpty()) url += "?user=" + parts[0];
        if (parts.length > 1) url += "&password=" + parts[1];
        return url;
    }

    /**
     * Creates a database of its own whose default TimeZone is {@code zone}, proves through the generated bootstrap
     * (openDatabase with a schema) that a session there has that TimeZone and the bootstrap's search_path, and returns
     * its URL; {@link #dropDatabase} removes it.
     */
    private static final String ZONED_DATABASE = """
            const { Client } = require("pg");
            const base = process.env.SPP_BASE_URL, name = process.env.SPP_DATABASE, zone = process.env.SPP_ZONE;
            (async () => {
              const admin = new Client({ connectionString: base });
              await admin.connect();
              if (process.env.SPP_DROP) {
                await admin.query('DROP DATABASE IF EXISTS "' + name + '" WITH (FORCE)');
              } else {
                await admin.query('CREATE DATABASE "' + name + '"');
                await admin.query('ALTER DATABASE "' + name + '" SET TimeZone TO ' + "'" + zone + "'");
              }
              await admin.end();
              if (process.env.SPP_DROP) return;
              const url = new URL(base); url.pathname = "/" + name;
              const ts = require("typescript"), fs = require("fs");
              require.extensions[".ts"] = (module, filename) => {
                const source = fs.readFileSync(filename, "utf8");
                const output = ts.transpileModule(source, { compilerOptions: {
                  target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS,
                  experimentalDecorators: true, emitDecoratorMetadata: true, esModuleInterop: true
                }}).outputText;
                module._compile(output, filename);
              };
              const { openDatabase } = require("./src/bootstrap");
              const { sql } = require("kysely");
              const db = openDatabase(url.toString(), "spp_probe");
              const time = await sql`SHOW TimeZone`.execute(db), path = await sql`SHOW search_path`.execute(db);
              console.log("PROBE TimeZone=" + time.rows[0].TimeZone + " search_path=" + path.rows[0].search_path);
              await db.destroy();
            })().catch((failure) => { console.error(failure); process.exit(1); });
            """;

    private static String zonedDatabase(Path output, String base, String name, String zone, boolean drop, Path log) throws Exception {
        var builder = new ProcessBuilder("node", "-e", ZONED_DATABASE).directory(output.toFile()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        builder.environment().put("SPP_BASE_URL", base);
        builder.environment().put("SPP_DATABASE", name);
        builder.environment().put("SPP_ZONE", zone);
        if (drop) builder.environment().put("SPP_DROP", "1");
        var process = builder.start();
        assertTrue("database setup timed out", process.waitFor(2, TimeUnit.MINUTES));
        assertEquals(Files.readString(log), 0, process.exitValue());
        var url = java.net.URI.create(base);
        return new java.net.URI(url.getScheme(), url.getUserInfo(), url.getHost(), url.getPort(), "/" + name, url.getQuery(), null).toString();
    }

    /** The suite cases surefire ran in an emitted Spring project (one class per spptest case), all passed. */
    static int springSuiteTests(Path project, String domain) throws Exception {
        int total = 0;
        try (var reports = Files.list(project.resolve("target/surefire-reports"))) {
            for (Path report : reports.filter(file -> file.getFileName().toString().startsWith("TEST-com.servpp.generated." + domain + ".")).toList()) {
                String head = Files.readString(report);
                var suite = java.util.regex.Pattern.compile("<testsuite [^>]*").matcher(head);
                assertTrue(report.toString(), suite.find());
                String attributes = suite.group();
                for (String failed : List.of("failures", "errors", "skipped"))
                    assertTrue(report + " " + attributes, attributes.contains(failed + "=\"0\""));
                var tests = java.util.regex.Pattern.compile(" tests=\"(\\d+)\"").matcher(attributes);
                assertTrue(attributes, tests.find());
                total += Integer.parseInt(tests.group(1));
            }
        }
        return total;
    }

    static void verifyInZone(Path project, String zone) throws Exception {
        verifyInZone(project, zone, null);
    }

    static void verifyInZone(Path project, String zone, String pgUrl) throws Exception {
        String repository = System.getProperty("maven.repo.local");
        var command = new java.util.ArrayList<>(List.of("mvn", "-B", "verify", "-Duser.timezone=" + zone,
                "-DargLine=-Duser.timezone=" + zone + " \"-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir") + "\""));
        if (repository != null) command.add("-Dmaven.repo.local=" + repository);
        Path log = project.resolve("verify.log");
        var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("TZ", zone);
        if (pgUrl != null) {
            var initializer = project.resolve("src/test/java/com/servpp/generated/DateTimePgInitializer.java");
            Files.createDirectories(initializer.getParent());
            Files.copy(Path.of("src/test/resources/datetime-matrix/DateTimePgInitializer.java"), initializer);
            var factories = project.resolve("src/test/resources/META-INF/spring.factories");
            Files.createDirectories(factories.getParent());
            Files.writeString(factories, """
                    org.springframework.context.ApplicationContextInitializer=com.servpp.generated.DateTimePgInitializer
                    """);
            builder.environment().put("SPP_DATETIME_PG_URL", pgUrl);
        }
        Process maven = builder.start();
        try {
            assertTrue("Emitted Maven project timed out", maven.waitFor(5, TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, maven.exitValue());
        } finally {
            if (maven.isAlive()) maven.destroyForcibly();
        }
    }

    static String runTs(Path output, String suite, String database, String zone) throws Exception {
        return runTs(output, suite, database, zone, null);
    }

    /** npm ci, build and the suite; with {@code pgZone}, on a database of its own whose sessions run in that zone. */
    static String runTs(Path output, String suite, String database, String zone, String pgZone) throws Exception {
        Path log = output.resolve("run.log");
        String name = "spp_zoned_" + java.util.UUID.randomUUID().toString().replace("-", "");
        boolean zoned = false;
        String base = database;
        try {
        for (var command : List.of(List.of("npm", "ci", "--no-audit", "--no-fund"),
                List.of("./node_modules/.bin/tsc", "--noEmit", "--rootDir", "."), List.of("npm", "test", "--", suite))) {
            if (pgZone != null && !zoned && command.get(1).equals("test")) {
                database = zonedDatabase(output, database, name, pgZone, false, log);
                zoned = true;
            }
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
        } finally {
            if (zoned) zonedDatabase(output, base, name, pgZone, true, log);
        }
        if (System.getenv("SPP_TS_TEST_LOG") != null) System.out.println(Files.readString(log));
        return Files.readString(log);
    }
}
