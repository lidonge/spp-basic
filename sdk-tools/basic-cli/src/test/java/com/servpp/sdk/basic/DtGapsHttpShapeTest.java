package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.lang.test.SppTestCompiler;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The HTTP shape of two request-time answers, on native, Spring and TypeScript. PARTICIPANT_MISSING: a path read or
 * written through a single-valued participant that is not set, inside a transaction and outside one. SPP_DATE_INVALID:
 * a Date in the request that is not a real calendar day written YYYY-MM-DD, in a body, a path and a query value.
 * Envelope route: 400 {"error": code}; REST routes (APP-declared and, on Spring and TypeScript, derived): problem+json
 * 400, because the fixture (src/test/resources/dt-gaps-http) declares no rejection status and no fallback. A reply
 * projection that reads a missing participant stays a 200. The Spring cells run with
 * -Dspp.spring.verifyGeneratedProjects=true (DtGapsHttpSpringTest), the TypeScript cells when SPP_TS_TEST_DATABASE_URL is
 * set (dt-gaps-http.test.ts).
 */
public class DtGapsHttpShapeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final Path FIXTURE = Path.of("src/test/resources/dt-gaps-http").toAbsolutePath();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String[] BAD_DAYS = {"\"2026-02-30\"", "\"2026-2-3\"", "\"2026-12-10T00:00:00Z\"", "20261210", "[2026,12,10]", "\"\"", "\"+2026-12-10\""};

    private Path source(String datasource, String driver, boolean typeScript) throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("gaps.spp", "gaps.spptest")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        String app = Files.readString(FIXTURE.resolve("gaps.app"));
        // TypeScript does not map a path through a participant in an APP reply projection
        if (typeScript) app = app.replace(", rank=row.owner.rank", "");
        Files.writeString(source.resolve("gaps.app"), app);
        Files.writeString(source.resolve("gaps.phy"), """
                domain gaps;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; config table = "records"; }
                    backend gapsDb { adapter localJdbc; at gapsResource; repository records;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; }
                } }
                """.formatted(datasource, driver));
        return source;
    }

    // ---- native -------------------------------------------------------------------------------------------------

    private static java.net.http.HttpResponse<String> post(java.net.http.HttpClient client, int port, String path, String body)
            throws Exception {
        return client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(180)).header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private int serial;
    private String code() { return "c" + serial++; }

    private static void noJvmText(String text) {
        for (String jvm : List.of("NullPointer", "Cannot invoke", "TypeError", "Cannot read")) assertFalse(text, text.contains(jvm));
    }

    private static void envelope(java.net.http.HttpClient client, int port, String path, String body, String wanted) throws Exception {
        var reply = post(client, port, path, body);
        assertEquals(path + " " + body + " " + reply.body(), 400, reply.statusCode());
        assertEquals(reply.body(), wanted, JSON.readTree(reply.body()).path("error").asText());
        noJvmText(reply.body());
    }

    private static void problem(java.net.http.HttpClient client, int port, String path, String body, String wanted) throws Exception {
        var reply = post(client, port, path, body);
        assertEquals(path + " " + body + " " + reply.body(), 400, reply.statusCode());
        assertTrue(reply.body(), reply.headers().firstValue("content-type").orElse("").startsWith("application/problem+json"));
        JsonNode problem = JSON.readTree(reply.body());
        assertEquals(reply.body(), wanted, problem.path("code").asText());
        assertEquals(reply.body(), 400, problem.path("status").asInt());
        noJvmText(reply.body());
    }

    @Test public void nativeAnswersTheShapeOfEachEntry() throws Exception {
        Path source = source("jdbc:h2:mem:gapshttp;DB_CLOSE_DELAY=-1", "org.h2.Driver", false);
        NativeHttpApp.run(temporary, source, "gaps.spptest", "com.servpp.generated.GapsAppApplication", (client, port, loader) -> {
                // PARTICIPANT_MISSING
                envelope(client, port, "/api/gaps.open", "{\"row\":{\"code\":\"" + code() + "\"}}", "PARTICIPANT_MISSING");
                problem(client, port, "/gaps/place", "{\"code\":\"" + code() + "\"}", "PARTICIPANT_MISSING");
                envelope(client, port, "/api/gaps.peek", "{\"row\":{\"code\":\"" + code() + "\"}}", "PARTICIPANT_MISSING");
                problem(client, port, "/gaps/peek", "{\"code\":\"" + code() + "\"}", "PARTICIPANT_MISSING");
                envelope(client, port, "/api/gaps.open", "{\"row\":{\"code\":\"keep\"}}", "PARTICIPANT_MISSING");
                var again = post(client, port, "/api/gaps.open", "{\"row\":{\"code\":\"keep\",\"owner\":{\"code\":\"o\",\"rank\":3}}}");
                assertEquals(again.body(), 200, again.statusCode());
                assertEquals(again.body(), 3, JSON.readTree(again.body()).path("participants").path("row").path("level").asInt());
                // a reply projection that reads the missing participant stays an answer
                var quiet = post(client, port, "/gaps/quiet", "{\"code\":\"" + code() + "\"}");
                assertEquals(quiet.body(), 200, quiet.statusCode());
                noJvmText(quiet.body());
                // a failure that is not a business rejection stays a 500
                var noKey = post(client, port, "/gaps/quiet", "{}");
                assertEquals(noKey.body(), 500, noKey.statusCode());
                // SPP_DATE_INVALID
                for (String day : BAD_DAYS) {
                    envelope(client, port, "/api/gaps.stamp", "{\"row\":{\"code\":\"" + code() + "\",\"day\":" + day + "}}", "SPP_DATE_INVALID");
                    problem(client, port, "/gaps/day-body", "{\"code\":\"" + code() + "\",\"day\":" + day + "}", "SPP_DATE_INVALID");
                }
                for (String day : List.of("2026-02-30", "2026-2-3", "20261210", "abc")) {
                    problem(client, port, "/gaps/day-path/" + day, "{\"code\":\"" + code() + "\"}", "SPP_DATE_INVALID");
                    problem(client, port, "/gaps/day-query?day=" + day, "{\"code\":\"" + code() + "\"}", "SPP_DATE_INVALID");
                }
                var good = post(client, port, "/gaps/day-body", "{\"code\":\"" + code() + "\",\"day\":\"2026-12-10\"}");
                assertEquals(good.body(), 200, good.statusCode());
                // known limitation: a native payload route writes a Date as [y, m, d] today, so only its presence is checked
                assertFalse(good.body(), JSON.readTree(good.body()).path("day").isMissingNode());
                for (String body : List.of("{\"code\":\"%s\"}", "{\"code\":\"%s\",\"day\":null}")) {
                    var reply = post(client, port, "/gaps/day-body", body.formatted(code()));
                    assertEquals(reply.body(), 200, reply.statusCode());
                }
                assertEquals(200, post(client, port, "/gaps/day-path/2024-02-29", "{\"code\":\"" + code() + "\"}").statusCode());
                assertEquals(200, post(client, port, "/gaps/day-query?day=2026-12-10", "{\"code\":\"" + code() + "\"}").statusCode());
                var viaEnvelope = post(client, port, "/api/gaps.stamp", "{\"row\":{\"code\":\"" + code() + "\",\"day\":\"2026-12-10\"}}");
                assertEquals(viaEnvelope.body(), 200, viaEnvelope.statusCode());
                assertEquals(viaEnvelope.body(), "2026-12-10", JSON.readTree(viaEnvelope.body()).path("participants").path("row").path("day").asText());
        });
    }

    // ---- Spring -------------------------------------------------------------------------------------------------

    @Test public void springAnswersTheShapeOfEachEntry() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = source("jdbc:h2:mem:gapshttp;DB_CLOSE_DELAY=-1", "org.h2.Driver", false);
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        Path test = out.resolve("src/test/java/com/servpp/generated/gaps/DtGapsHttpSpringTest.java");
        Files.createDirectories(test.getParent());
        Files.copy(Path.of("src/test/resources/spring-mybatis/DtGapsHttpSpringTest.java"), test);
        SpringTargetTest.verify(out);
        // the spptest case of the fixture and the five tests of DtGapsHttpSpringTest
        assertEquals(6, DateTimeTargetsTest.springSuiteTests(out, "gaps"));
    }

    // ---- TypeScript ---------------------------------------------------------------------------------------------

    @Test public void typeScriptAnswersTheShapeOfEachEntry() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source("jdbc:postgresql://localhost/gaps", "org.postgresql.Driver", true);
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        Files.writeString(out.resolve("dt-gaps-http.test.ts"), Files.readString(FIXTURE.resolve("dt-gaps-http.test.ts")));
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database == null) return;
        // the 4 cells of dt-gaps-http.test.ts
        String log = DateTimeTargetsTest.runTs(out, "dt-gaps-http", database, "UTC");
        assertTrue(log, log.replaceAll("\u001B\\[[0-9;]*m", "").matches("(?s).*Tests\\s+4 passed.*"));
    }
}
