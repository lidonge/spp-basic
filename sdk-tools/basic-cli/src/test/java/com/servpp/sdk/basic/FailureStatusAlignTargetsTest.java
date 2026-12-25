package com.servpp.sdk.basic;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.runtime.FailureClassification;
import java.io.ObjectOutputStream;
import java.net.ConnectException;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Infrastructure failures and unknown outcomes answer 503 on native, Spring and TypeScript. The failures the targets
 * share are built once here; what the native target answers for each is measured by running FailureClassification
 * (UNKNOWN, INFRA, or NONE for a failure it leaves to the request status), never written by hand. The Spring cells
 * (InfrastructureFailuresSpringTest) read the serialized failures and the native verdicts and run with
 * -Dspp.spring.verifyGeneratedProjects=true; the TypeScript cells (infrastructure.test.ts) build the same failures in
 * the shape a Node driver throws them (a network error code, a PostgreSQL SQLSTATE) and run when
 * SPP_TS_TEST_DATABASE_URL is set. A commit the database did not confirm is an unknown outcome on every target: native
 * (ExampleJdbcFaultsTest), Spring and TypeScript each fail a real commit in their cells.
 */
public class FailureStatusAlignTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final Path FIXTURE = Path.of("src/test/resources/rest-status").toAbsolutePath();

    /** The shared failures, by name; the TypeScript cells use the same names. */
    static Map<String, Throwable> sharedFailures() {
        var failures = new LinkedHashMap<String, Throwable>();
        failures.put("state-08001", new IllegalStateException("x", new SQLException("Connection to db.internal:5432 refused", "08001")));
        failures.put("state-53300", new SQLException("sorry, too many clients already", "53300"));
        failures.put("state-57P01", new SQLException("terminating connection due to administrator command", "57P01"));
        failures.put("state-40001", new SQLException("could not serialize access", "40001"));
        failures.put("state-23505", new IllegalStateException("x", new SQLException("duplicate key value", "23505")));
        failures.put("state-x08y1", new SQLException("an SQLState that only contains 08", "X08Y1"));
        failures.put("io-refused", new IllegalStateException("x", new ConnectException("Connection refused")));
        failures.put("io-reset", new SocketException("Connection reset"));
        failures.put("io-plain", new java.io.IOException("x"));
        failures.put("timeout", new java.util.concurrent.TimeoutException("slow"));
        failures.put("sql-transient", new java.sql.SQLTransientConnectionException("pool exhausted"));
        failures.put("sql-recoverable", new java.sql.SQLRecoverableException("recover"));
        failures.put("sql-nontransient-connection", new java.sql.SQLNonTransientConnectionException("closed"));
        failures.put("json", new IllegalStateException("Cannot read X", new JsonParseException(null, "bad stored json")));
        failures.put("json-and-infra", new IllegalStateException("Cannot read X",
                new JsonParseException(null, "bad reply", new SQLException("Connection refused", "08001"))));
        failures.put("illegal-argument", new IllegalArgumentException("x"));
        failures.put("illegal-state", new IllegalStateException("SOME_CODE"));
        var a = new IllegalStateException("a");
        var b = new IllegalStateException("b", a);
        a.initCause(b);
        failures.put("cycle", a);
        var c = new IllegalStateException("c");
        var d = new SQLException("Connection refused", "08001", c);
        c.initCause(d);
        failures.put("cycle-infra", c);
        return failures;
    }

    /** What the native target answers, measured. */
    static Map<String, String> nativeVerdicts(Map<String, Throwable> failures) {
        var verdicts = new TreeMap<String, String>();
        failures.forEach((name, failure) -> verdicts.put(name, switch (FailureClassification.classify(failure)) {
            case OUTCOME_UNKNOWN -> "UNKNOWN";
            case INFRA_UNAVAILABLE -> "INFRA";
            default -> "NONE";
        }));
        return verdicts;
    }

    @Test public void theNativeVerdictsAreMeasured() {
        var verdicts = nativeVerdicts(sharedFailures());
        // Guards against an empty or one-sided table; the values themselves come from the classifier.
        assertTrue(verdicts.toString(), verdicts.containsValue("INFRA") && verdicts.containsValue("NONE"));
        assertEquals(sharedFailures().keySet().size(), verdicts.size());
    }

    private Path source() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("limits.spp", "limits.spptest", "limits.app")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        return source;
    }

    private static void phy(Path source, String datasource, String driver) throws Exception {
        Files.writeString(source.resolve("limits.phy"), """
                domain limits;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; config table = "records"; }
                    backend limitsDb { adapter localJdbc; at limitsResource; repository records;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; }
                } }
                """.formatted(datasource, driver));
    }

    @Test public void springAnswersTheSharedFailuresAsNative() throws Exception {
        Path source = source();
        phy(source, "jdbc:h2:mem:limits;DB_CLOSE_DELAY=-1", "org.h2.Driver");
        Path out = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        assertTrue("the resolver is emitted", Files.exists(out.resolve("src/main/java/com/servpp/generated/InfrastructureFailures.java")));
        var failures = sharedFailures();
        Path resources = Files.createDirectories(out.resolve("src/test/resources"));
        try (var stream = new ObjectOutputStream(Files.newOutputStream(resources.resolve("failure-vectors.ser")))) {
            stream.writeObject(failures);
        }
        var properties = new StringBuilder();
        nativeVerdicts(failures).forEach((name, verdict) -> properties.append(name).append('=').append(verdict).append('\n'));
        Files.writeString(resources.resolve("failure-vectors.properties"), properties.toString());
        Path test = out.resolve("src/test/java/com/servpp/generated/limits/InfrastructureFailuresSpringTest.java");
        Files.createDirectories(test.getParent());
        Files.copy(Path.of("src/test/resources/spring-mybatis/InfrastructureFailuresSpringTest.java"), test);
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
    }

    @Test public void typeScriptAnswersTheSharedFailuresAsNative() throws Exception {
        Path source = source();
        phy(source, "jdbc:postgresql://localhost/limits", "org.postgresql.Driver");
        Path out = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        assertTrue("the filter is emitted", Files.exists(out.resolve("src/infrastructure.ts")));
        String bootstrap = Files.readString(out.resolve("src/bootstrap.ts"));
        assertTrue(bootstrap, bootstrap.contains("new InfrastructureFilter(app.getHttpAdapter())"));
        assertTrue(bootstrap, bootstrap.contains("dialect: confirmingOutcomes(new PostgresDialect("));
        Files.writeString(out.resolve("failure-vectors.json"), new ObjectMapper().writeValueAsString(nativeVerdicts(sharedFailures())));
        Files.copy(FIXTURE.resolve("infrastructure.test.ts"), out.resolve("infrastructure.test.ts"));
        ConcurrentSettleTsTargetTest.runPostgres(out, "infrastructure", false);
    }

    /**
     * A project of several domains: each domain's outcome.ts marks an unknown outcome through the root infrastructure
     * module, so every domain folder forwards to it and the project type-checks (npm ci and tsc, no database needed).
     */
    @Test public void aProjectOfSeveralDomainsWithAFailHandlerTypeChecks() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts-domains");
        Main.run(new String[]{"build", "--target", "ts-nest", "--environment", "develop", "--source",
                Path.of("src/test/resources/ts-local-application/source").toAbsolutePath().toString(), "--out", out.toString()});
        Path domain = out.resolve("src/domains/orders");
        assertTrue("the fixture has a fail handler", Files.readString(domain.resolve("outcome.ts")).contains("from \"./infrastructure\""));
        assertTrue("the domain forwards to the root module", Files.readString(domain.resolve("infrastructure.ts"))
                .contains("export * from '../../infrastructure';"));
        // tsc needs no database: the type check runs on every machine with node
        Path log = out.resolve("tsc.log");
        try { new ProcessBuilder("npm", "--version").redirectErrorStream(true).start().waitFor(); }
        catch (java.io.IOException notInstalled) {
            org.junit.Assume.assumeTrue("node/npm is not installed: the TypeScript type check is skipped", false);
        }
        for (var command : List.of(List.of("npm", "ci", "--no-audit", "--no-fund"), List.of("npx", "tsc", "--noEmit"))) {
            var process = new ProcessBuilder(command).directory(out.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile())).start();
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.MINUTES)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new AssertionError("Timed out: " + command + "\n" + Files.readString(log));
            }
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
    }
}
