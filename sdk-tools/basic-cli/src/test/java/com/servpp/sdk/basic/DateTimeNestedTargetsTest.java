package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TimeZone;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A DateTime inside stored participant facts: elements of a participant array (Leg[] legs with DateTime dep and arr), a
 * nested participant (Leg lead) and a DateTime[] field. One suite (src/test/resources/datetime-nested, crew.spptest)
 * writes them, reads them back and compares the text on native, Spring (H2 and PostgreSQL) and TypeScript (PostgreSQL),
 * in zones other than UTC; it also compares a filter on a DateTime element field with the loop and selects rows by a
 * DateTime range through an APP repository query. On Spring and TypeScript a test of our own, added to the generated
 * project, reads the JSON column itself (canonical text, never a number) and pins the answer to an invalid DateTime on
 * each entry; native reads the facts back through the strict DateTime reader, which refuses anything but the text.
 * Shared member storage with a DateTime member field: native and Spring store and read it back, TypeScript refuses it
 * at compile time (shared member storage has a scalar-only member row there).
 */
public class DateTimeNestedTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static final Path FIXTURE = Path.of("src/test/resources/datetime-nested").toAbsolutePath();
    static final Path MEMBERS = Path.of("src/test/resources/ngr-gaps/members").toAbsolutePath();
    static final int SUITE_TESTS = 3;
    /** Tests of the class this test adds to the generated Spring project. */
    static final int SPRING_EXTRA_TESTS = 4;
    /** Tests of the file this test adds to the generated TypeScript project. */
    static final int TS_EXTRA_TESTS = 4;

    private Path source(String datasource, String driver) throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("crew.spp", "crew.app", "crew.spptest")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("crew.phy"), """
                domain crew;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; config table = "records"; }
                    backend crewDb { adapter localJdbc; at crewResource; repository records;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; }
                } }
                """.formatted(datasource, driver));
        return source;
    }

    private record StatusCase(String declaration, int status) {}
    private static final List<StatusCase> STATUS_CASES = List.of(
            new StatusCase("@rejectionStatus(SPP_DATETIME_INVALID=\"422\") { }", 422),
            new StatusCase("@rejectionStatus(fallback=\"409\") { }", 409),
            new StatusCase("@rejectionStatus(SPP_DATETIME_INVALID=\"403\", fallback=\"409\") { }", 403),
            new StatusCase("", 400));

    private Path statusSource(StatusCase test, boolean postgres) throws Exception {
        Path source = postgres ? source("jdbc:postgresql://localhost/crew", "org.postgresql.Driver")
                : source("jdbc:h2:mem:crew_status_" + test.status(), "org.h2.Driver");
        // APP status keys must name enum members. Supply only the code declaration in the temporary project.
        if (test.declaration().contains("SPP_DATETIME_INVALID")) {
            Files.writeString(source.resolve("codes.spp"), "domain crew;\nEnum DecodeFailure { SPP_DATETIME_INVALID }\n");
        }
        Files.writeString(source.resolve("crew.app"), "\n" + test.declaration() + "\n", java.nio.file.StandardOpenOption.APPEND);
        return source;
    }

    @Test public void nativeDateTimeStatusUsesDeclarationThenFallbackThen400() throws Exception {
        for (var test : STATUS_CASES) {
            NativeHttpApp.run(temporary, statusSource(test, false), "crew.spptest",
                    "com.servpp.generated.CrewAppApplication", (client, port, generated) -> {
                // Native exposes the APP projection, while Spring and TS also derive POST /rosters.
                String path = "/crew/rosters/x";
                var reply = EnumRequestTargetsTest.post(client, port, path, "{\"starts\":\"bad\"}");
                EnumRequestTargetsTest.assertProblem(reply, path, test.status(), "SPP_DATETIME_INVALID");
                var malformed = EnumRequestTargetsTest.post(client, port, path, "{\"starts\":");
                EnumRequestTargetsTest.assertProblem(malformed, path, 400, "MALFORMED_REQUEST");
            });
        }
    }

    @Test public void springDateTimeStatusUsesDeclarationThenFallbackThen400() throws Exception {
        org.junit.Assume.assumeTrue(Boolean.getBoolean("spp.spring.verifyGeneratedProjects"));
        for (var test : STATUS_CASES) {
            Path out = statusProject(test, "spring-mybatis");
            Path file = out.resolve("src/test/java/com/servpp/generated/crew/DateTimeStatusTest.java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, SPRING_STATUS.formatted(test.status()));
            SpringTargetTest.verify(out);
        }
    }

    @Test public void typeScriptDateTimeStatusUsesDeclarationThenFallbackThen400() throws Exception {
        org.junit.Assume.assumeTrue(System.getenv("SPP_TS_TEST_DATABASE_URL") != null);
        for (var test : STATUS_CASES) {
            Path out = statusProject(test, "ts-nest");
            Files.writeString(out.resolve("test/datetime-status.test.ts"), TS_STATUS.formatted(test.status()));
            ConcurrentSettleTsTargetTest.runPostgres(out, "datetime-status", false);
        }
    }

    private Path statusProject(StatusCase test, String target) throws Exception {
        Path out = temporary.newFolder().toPath().resolve("project");
        Path source = statusSource(test, target.equals("ts-nest"));
        Main.run(new String[]{"build", "--target", target, "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        return out;
    }

    private static final String SPRING_STATUS = """
            package com.servpp.generated.crew;

            import com.fasterxml.jackson.databind.ObjectMapper;
            import org.junit.jupiter.api.Test;
            import org.springframework.beans.factory.annotation.Autowired;
            import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
            import org.springframework.boot.test.context.SpringBootTest;
            import org.springframework.test.web.servlet.MockMvc;
            import static org.junit.jupiter.api.Assertions.assertEquals;
            import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

            @SpringBootTest(classes = com.servpp.generated.Application.class)
            @AutoConfigureMockMvc
            class DateTimeStatusTest {
                @Autowired MockMvc http;

                @Test void decoding() throws Exception {
                    check("{\\"roster\\":{\\"starts\\":\\"bad\\"}}", %d, "SPP_DATETIME_INVALID");
                    check("{\\"roster\\":", 400, "MALFORMED_REQUEST");
                }

                private void check(String body, int status, String code) throws Exception {
                    var reply = http.perform(post("/rosters").contentType("application/json").content(body)).andReturn().getResponse();
                    assertEquals(status, reply.getStatus(), reply.getContentAsString());
                    assertEquals("application/problem+json", reply.getContentType());
                    var json = new ObjectMapper();
                    assertEquals(json.valueToTree(java.util.Map.of("type", "about:blank", "title", "Business rejection",
                            "status", status, "detail", code, "instance", "/rosters", "code", code)),
                            json.readTree(reply.getContentAsString()));
                }
            }
            """;

    private static final String TS_STATUS = """
            import { expect, test } from "vitest";
            import { databaseCase } from "./database-case";

            test("DateTime status and malformed JSON", async () => {
              await databaseCase(async (t) => {
                for (const [body, status, code] of [
                  ['{"roster":{"starts":"bad"}}', %d, "SPP_DATETIME_INVALID"],
                  ['{"roster":', 400, "MALFORMED_REQUEST"],
                ] as const) {
                  const reply = await fetch(t.address + "/rosters?trace=1", {
                    method: "POST", headers: { "content-type": "application/json" }, body,
                  });
                  const text = await reply.text();
                  expect(reply.status, text).toBe(status);
                  expect(reply.headers.get("content-type")).toContain("application/problem+json");
                  expect(JSON.parse(text)).toEqual({
                    type: "about:blank", title: "Business rejection", status, detail: code, instance: "/rosters", code,
                  });
                }
              }, false, "crew");
            });
            """;

    @Test public void nativeReadsNestedInstantsBackInAZoneOtherThanUtc() throws Throwable {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            Path source = source("jdbc:h2:mem:crew;DB_CLOSE_DELAY=-1", "org.h2.Driver");
            assertEquals(SUITE_TESTS, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("crew.spptest")));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test public void springStoresNestedInstantsAsTextOnH2AndPostgres() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = source("jdbc:h2:mem:crew;DB_CLOSE_DELAY=-1", "org.h2.Driver");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        addSpringChecks(out);
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            DateTimeTargetsTest.verifyInZone(out, "Asia/Shanghai");
            assertEquals(SUITE_TESTS + SPRING_EXTRA_TESTS, DateTimeTargetsTest.springSuiteTests(out, "crew"));
        }
        String pg = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (pg == null || !Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        String name = "spp_crew_" + java.util.UUID.randomUUID().toString().replace("-", "");
        String admin = DateTimeTargetsTest.jdbcUrl(pg);
        try (var connection = java.sql.DriverManager.getConnection(admin); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE \"" + name + "\"");
        }
        try {
            var base = java.net.URI.create(pg);
            String database = new java.net.URI(base.getScheme(), base.getUserInfo(), base.getHost(), base.getPort(), "/" + name,
                    base.getQuery(), null).toString();
            Path pgOut = temporary.getRoot().toPath().resolve("spring-pg");
            Path pgSource = source(DateTimeTargetsTest.jdbcUrl(database), "org.postgresql.Driver");
            Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", pgSource.toString(), "--tests", pgSource.toString(),
                    "--environment", "testing", "--out", pgOut.toString()});
            addSpringChecks(pgOut);
            DateTimeTargetsTest.verifyInZone(pgOut, "Asia/Shanghai", DateTimeTargetsTest.jdbcUrl(database));
            assertEquals(SUITE_TESTS + SPRING_EXTRA_TESTS, DateTimeTargetsTest.springSuiteTests(pgOut, "crew"));
        } finally {
            try (var connection = java.sql.DriverManager.getConnection(admin); var statement = connection.createStatement()) {
                statement.execute("DROP DATABASE IF EXISTS \"" + name + "\" WITH (FORCE)");
            }
        }
    }

    @Test public void typeScriptStoresNestedInstantsAsTextOnPostgres() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source("jdbc:postgresql://localhost/crew", "org.postgresql.Driver");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        String storage;
        try (var files = Files.walk(out.resolve("src"))) {
            storage = files.filter(file -> file.toString().endsWith(".ts")).map(file -> {
                try { return Files.readString(file); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            }).filter(text -> text.contains("ROSTERS") || text.contains("Roster")).reduce("", String::concat);
        }
        assertTrue("the legs, lead and marks columns are written with the DateTime-aware JSON writer",
                storage.contains("writeStoredInstantJson("));
        Files.writeString(out.resolve("test/suite-crew-checks.test.ts"), TS_CHECKS);
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database == null) return;
        String log = DateTimeTargetsTest.runTs(out, "suite-crew", database, "America/Chicago", "Asia/Tokyo");
        assertTrue(log, log.contains("PROBE TimeZone=Asia/Tokyo"));
        assertTrue(log, log.replaceAll("\u001B\\[[0-9;]*m", "").matches("(?s).*Tests\\s+" + (SUITE_TESTS + TS_EXTRA_TESTS) + " passed.*"));
    }

    /** Shared member storage (one Hold row reached from two arrays) with a DateTime member field. */
    private Path members() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("book.spp", "book.app", "book.phy")) Files.copy(MEMBERS.resolve(name), source.resolve(name));
        String spp = Files.readString(source.resolve("book.spp"));
        spp = replaceOnce(spp, "Role Hold { business(\"Reservation number\") String eventNo; long expiresAt; quantum long reserved; }",
                "Role Hold { business(\"Reservation number\") String eventNo; long expiresAt; DateTime placedAt; quantum long reserved; }");
        spp = replaceOnce(spp, "Contract Request { String code; String eventNo; long amount; long until; }",
                "Contract Request { String code; String eventNo; long amount; long until; DateTime at; }");
        spp = replaceOnce(spp, "    h.expiresAt = request.until;\n", "    h.expiresAt = request.until;\n    h.placedAt = request.at;\n");
        Files.writeString(source.resolve("book.spp"), spp);
        Files.writeString(source.resolve("book.spptest"), """
                domain book;
                application bookApp;
                test "A DateTime member field reads back the same through both arrays" scenario inspectBook {
                    given Account "A" { code = "A"; free = 10 }
                    given Schedule "Q" { code = "Q" }
                    request openHold { request = { code = "A"; eventNo = "A1"; amount = 2; until = 30; at = "2026-11-01T01:30:00.5Z" } }
                    expect accepted;
                    request openHold { request = { code = "A"; eventNo = "A2"; amount = 3; until = 10; at = "0001-01-01T00:00:00Z" } }
                    expect accepted;
                    request openHold { request = { code = "A"; eventNo = "A3"; amount = 1; until = 40; at = "2026-11-01T01:30:00Z" } }
                    expect accepted;
                    request openHold { request = { code = "A"; eventNo = "A4"; amount = 1; until = 50; at = null } }
                    expect accepted;
                    request inspectBook { request = { code = "A" } }
                    expect accepted;
                    expect reply.account.holds[0].placedAt == "2026-11-01T01:30:00.500Z";
                    expect reply.account.holds[1].placedAt == "0001-01-01T00:00:00.000Z";
                    expect reply.account.holds[2].placedAt == "2026-11-01T01:30:00.000Z";
                    expect reply.account.holds[3].placedAt == null;
                    expect reply.expiry.queue[0].placedAt == "0001-01-01T00:00:00.000Z";
                    expect reply.expiry.queue[1].placedAt == "2026-11-01T01:30:00.500Z";
                    expect reply.expiry.queue[2].placedAt == "2026-11-01T01:30:00.000Z";
                    expect reply.expiry.queue[3].placedAt == null;
                }
                """);
        return source;
    }

    private static String replaceOnce(String text, String from, String to) {
        assertTrue(from, text.contains(from));
        return text.replace(from, to);
    }

    @Test public void nativeSharedMemberStorageKeepsADateTimeMemberField() throws Throwable {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            Path source = members();
            assertEquals(1, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("book.spptest")));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test public void springSharedMemberStorageKeepsADateTimeMemberField() throws Exception {
        springMembers(members(), "spring-members", null);
        DateTimeJsonMatrixTest.springDatabase(url -> {
            Path source = members();
            Path phy = source.resolve("book.phy");
            Files.writeString(phy, Files.readString(phy).replace("jdbc:h2:mem:book;DB_CLOSE_DELAY=-1", url)
                    .replace("org.h2.Driver", "org.postgresql.Driver"));
            springMembers(source, "spring-members-pg", url);
        });
    }

    private void springMembers(Path source, String variant, String pgUrl) throws Exception {
        Path out = temporary.getRoot().toPath().resolve(variant);
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            DateTimeTargetsTest.verifyInZone(out, "Asia/Shanghai", pgUrl);
            assertEquals(1, DateTimeTargetsTest.springSuiteTests(out, "book"));
        }
    }

    @Test public void typeScriptRefusesSharedMemberStorageWithADateTimeMemberField() throws Exception {
        Path source = members();
        Path out = temporary.getRoot().toPath().resolve("ts-members");
        Throwable failure = null;
        try {
            Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--out", out.toString(),
                    "--environment", "testing"});
        } catch (Exception | AssertionError e) { failure = e; }
        assertTrue("expected a diagnostic", failure != null);
        String chain = "";
        for (Throwable t = failure; t != null; t = t.getCause()) chain += t + "\n";
        assertTrue(chain, chain.contains("shared member storage") && chain.contains("DateTime"));
    }

    static final Path CROSS_DOMAIN = Path.of("src/test/resources/datetime-crossdomain").toAbsolutePath();

    /*
     * A consumer domain (b) whose field-less Role plays another domain's entity with a DateTime fact: b declares no
     * DateTime itself. The played fact still reaches b's reply as canonical text on every target. A request of b can
     * only carry a DateTime in a type b declares (a Contract or model field of its own), which makes b use DateTime,
     * or in a model that holds one, like the played role here; on Spring either one gives b's controllers the local
     * DateTime handler, so an invalid instant keeps its reject code without the removed global handler.
     */
    @Test public void nativeConsumerDomainRepliesAPlayedDateTimeAsCanonicalText() throws Throwable {
        assertEquals(1, TakeValueCopyTest.runNativeSuite(temporary, CROSS_DOMAIN, CROSS_DOMAIN.resolve("crossdomain.spptest")));
    }

    @Test public void springConsumerDomainRepliesAPlayedDateTimeAsCanonicalText() throws Exception {
        springConsumer(CROSS_DOMAIN, "spring-crossdomain", null);
        DateTimeJsonMatrixTest.springDatabase(url -> {
            Path source = temporary.newFolder().toPath();
            try (var files = Files.walk(CROSS_DOMAIN)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    Path copy = source.resolve(CROSS_DOMAIN.relativize(file));
                    Files.createDirectories(copy.getParent());
                    Files.copy(file, copy);
                }
            }
            Path phy = source.resolve("a/a.phy");
            Files.writeString(phy, Files.readString(phy).replace("jdbc:h2:mem:two;DB_CLOSE_DELAY=-1", url)
                    .replace("org.h2.Driver", "org.postgresql.Driver"));
            springConsumer(source, "spring-crossdomain-pg", url);
        });
    }

    private void springConsumer(Path source, String variant, String pgUrl) throws Exception {
        Path out = temporary.getRoot().toPath().resolve(variant);
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests",
                source.toString(), "--environment", "testing", "--out", out.toString()});
        String payer = Files.readString(out.resolve("src/main/java/com/servpp/generated/b/Payer.java"));
        assertTrue(payer, payer.contains("@JsonSerialize(using = SppDateTimes.Writer.class)")
                && payer.contains("@JsonDeserialize(using = SppDateTimes.Reader.class)"));
        Path check = out.resolve("src/test/java/com/servpp/generated/b/ConsumerEnvelopeChecksTest.java");
        Files.createDirectories(check.getParent());
        Files.writeString(check, SPRING_CONSUMER_CHECKS);
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            DateTimeTargetsTest.verifyInZone(out, "Asia/Shanghai", pgUrl);
            assertEquals(1, DateTimeTargetsTest.springSuiteTests(out, "a"));
            assertEquals(2, DateTimeTargetsTest.springSuiteTests(out, "b"));
        }
    }

    /** b's envelope route refuses an invalid instant in the played role with the reject code (Spring). */
    static final String SPRING_CONSUMER_CHECKS = """
            package com.servpp.generated.b;

            import static org.junit.jupiter.api.Assertions.*;

            import com.fasterxml.jackson.databind.ObjectMapper;
            import org.junit.jupiter.api.Test;
            import org.springframework.beans.factory.annotation.Autowired;
            import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
            import org.springframework.boot.test.context.SpringBootTest;
            import org.springframework.test.web.servlet.MockMvc;
            import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

            @SpringBootTest(classes = com.servpp.generated.Application.class,
                    properties = {"spp.web-startup.enabled=false", "spp.web.envelope-enabled=true"})
            @AutoConfigureMockMvc
            class ConsumerEnvelopeChecksTest {
                @Autowired MockMvc http;

                @Test void anInvalidPlayedDateTimeKeepsItsRejectCode() throws Exception {
                    for (String opened : new String[] { "\\"2026-12-10T10:00:00+08:00\\"", "5" }) {
                        var reply = http.perform(MockMvcRequestBuilders.post("/api/b.showPayer").contentType("application/json")
                                .content("{\\"ask\\":{\\"account\\":\\"P1\\"},\\"payer\\":{\\"account\\":\\"P1\\",\\"opened\\":" + opened + "}}"))
                                .andReturn().getResponse();
                        assertEquals(400, reply.getStatus(), reply.getContentAsString());
                        assertEquals(new ObjectMapper().readTree("{\\"error\\":\\"SPP_DATETIME_INVALID\\"}"),
                                new ObjectMapper().readTree(reply.getContentAsString()));
                    }
                }
            }
            """;

    @Test public void typeScriptConsumerDomainRepliesAPlayedDateTimeAsCanonicalText() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts-crossdomain");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", CROSS_DOMAIN.toString(), "--tests",
                CROSS_DOMAIN.toString(), "--environment", "testing", "--out", out.toString()});
        Files.writeString(out.resolve("test/consumer-envelope-checks.test.ts"), TS_CONSUMER_CHECKS);
        TakeValueCopyTest.runTs(out);
    }

    /** b's envelope route refuses an invalid instant in the played role with the reject code (TypeScript). */
    static final String TS_CONSUMER_CHECKS = """
            import { expect, test } from "vitest";
            import { databaseCase } from "./database-case";

            test("An invalid played DateTime keeps its reject code", async () => {
              await databaseCase(async (t) => {
                for (const opened of ["2026-12-10T10:00:00+08:00", 5]) {
                  const body = JSON.stringify({ ask: { account: "P1" }, payer: { account: "P1", opened } });
                  const response = await fetch(t.address + "/api/b.showPayer", { method: "POST", headers: { "content-type": "application/json" }, body });
                  const text = await response.text();
                  expect(response.status, text).toBe(400);
                  expect(JSON.parse(text)).toEqual({ error: "SPP_DATETIME_INVALID" });
                }
              }, false, "b");
            });
            """;

    static final Path STORED = Path.of("src/test/resources/datetime-stored").toAbsolutePath();

    /*
     * Two more places that keep facts as JSON: an inline performer column (APP performers inline: the Person of a Seat
     * row in SPP_PERFORMER_PERSON) and the stored result of an idempotent request (APP requests idempotency), replayed
     * for the same request. Each reads back the DateTime text it was given: the performer through seats.spptest on every
     * target, the replay through HTTP (one caller, one request serial) in the checks added to the Spring and TypeScript
     * projects, whose suite runner gives every request a caller of its own. Native keeps only the performer's key in that
     * column and reads the Person from its own table; native request replay is an optional provider outside Basic.
     */
    private Path stored(String datasource, String driver) throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("seats.spp", "seats.app", "seats.spptest")) Files.copy(STORED.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("seats.phy"), Files.readString(STORED.resolve("seats.phy"))
                .replace("jdbc:h2:mem:seats;DB_CLOSE_DELAY=-1", datasource).replace("org.h2.Driver", driver));
        return source;
    }

    @Test public void nativeInlinePerformerKeepsItsDateTime() throws Throwable {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            Path source = stored("jdbc:h2:mem:seats;DB_CLOSE_DELAY=-1", "org.h2.Driver");
            assertEquals(1, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("seats.spptest")));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test public void springInlinePerformerAndReplayedResultKeepTheirDateTimeOnH2AndPostgres() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring-seats");
        Path source = stored("jdbc:h2:mem:seats;DB_CLOSE_DELAY=-1", "org.h2.Driver");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        addSeatsChecks(out);
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        DateTimeTargetsTest.verifyInZone(out, "Asia/Shanghai");
        assertEquals(1 + 2, DateTimeTargetsTest.springSuiteTests(out, "seats"));
        String pg = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (pg == null) return;
        Class.forName("org.postgresql.Driver");
        String name = "spp_seats_" + java.util.UUID.randomUUID().toString().replace("-", "");
        String admin = DateTimeTargetsTest.jdbcUrl(pg);
        try (var connection = java.sql.DriverManager.getConnection(admin); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE \"" + name + "\"");
        }
        try {
            var base = java.net.URI.create(pg);
            String database = new java.net.URI(base.getScheme(), base.getUserInfo(), base.getHost(), base.getPort(), "/" + name,
                    base.getQuery(), null).toString();
            Path pgOut = temporary.getRoot().toPath().resolve("spring-seats-pg");
            Path pgSource = stored(DateTimeTargetsTest.jdbcUrl(database), "org.postgresql.Driver");
            Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", pgSource.toString(), "--tests", pgSource.toString(),
                    "--environment", "testing", "--out", pgOut.toString()});
            addSeatsChecks(pgOut);
            DateTimeTargetsTest.verifyInZone(pgOut, "Asia/Shanghai", DateTimeTargetsTest.jdbcUrl(database));
            assertEquals(1 + 2, DateTimeTargetsTest.springSuiteTests(pgOut, "seats"));
        } finally {
            try (var connection = java.sql.DriverManager.getConnection(admin); var statement = connection.createStatement()) {
                statement.execute("DROP DATABASE IF EXISTS \"" + name + "\" WITH (FORCE)");
            }
        }
    }

    @Test public void typeScriptInlinePerformerAndReplayedResultKeepTheirDateTimeOnPostgres() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts-seats");
        Path source = stored("jdbc:postgresql://localhost/seats", "org.postgresql.Driver");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        Files.writeString(out.resolve("test/suite-seats-checks.test.ts"), TS_SEATS_CHECKS);
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database == null) return;
        String log = DateTimeTargetsTest.runTs(out, "suite-seats", database, "America/Chicago", "Asia/Tokyo");
        assertTrue(log, log.replaceAll("\u001B\\[[0-9;]*m", "").matches("(?s).*Tests\\s+" + (1 + 2) + " passed.*"));
    }

    private static void addSeatsChecks(Path project) throws Exception {
        Path test = project.resolve("src/test/java/com/servpp/generated/seats/SeatsStorageChecksTest.java");
        Files.createDirectories(test.getParent());
        Files.writeString(test, SPRING_SEATS_CHECKS);
    }

    /** The inline performer column itself holds the canonical text (Spring). */
    static final String SPRING_SEATS_CHECKS = """
            package com.servpp.generated.seats;

            import static org.junit.jupiter.api.Assertions.*;

            import org.junit.jupiter.api.Test;
            import org.springframework.beans.factory.annotation.Autowired;
            import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
            import org.springframework.boot.test.context.SpringBootTest;
            import org.springframework.jdbc.core.JdbcTemplate;
            import org.springframework.test.annotation.DirtiesContext;
            import org.springframework.test.web.servlet.MockMvc;
            import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

            @SpringBootTest(classes = com.servpp.generated.Application.class,
                    properties = {"spp.web-startup.enabled=false", "spp.web.envelope-enabled=true"})
            @AutoConfigureMockMvc
            @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
            class SeatsStorageChecksTest {
                @Autowired MockMvc http;
                @Autowired JdbcTemplate db;

                @Test void theInlinePerformerColumnHoldsCanonicalText() throws Exception {
                    var reply = http.perform(MockMvcRequestBuilders.post("/api/seats.storeSeat").contentType("application/json")
                            .content("{\\"booking\\":{\\"code\\":\\"b9\\",\\"seat\\":{\\"person\\":{\\"pid\\":\\"P9\\","
                                    + "\\"joined\\":\\"2026-12-10T09:00:00.5Z\\",\\"zero\\":\\"2026-12-10T09:00:00Z\\",\\"past\\":\\"1969-12-31T23:59:59.875Z\\",\\"missing\\":null},\\"row\\":1}}}")).andReturn().getResponse();
                    assertEquals(200, reply.getStatus(), reply.getContentAsString());
                    var found = new StringBuilder();
                    for (var row : db.queryForList("SELECT * FROM \\"SEATS\\""))
                        for (var entry : row.entrySet()) {
                            Object value = entry.getValue();
                            if (value instanceof java.sql.Clob clob) value = clob.getSubString(1, (int) clob.length());
                            if (entry.getKey().equalsIgnoreCase("SPP_PERFORMER_PERSON")) found.append(value);
                        }
                    String column = found.toString();
                    assertTrue(column.contains("\\"joined\\":\\"2026-12-10T09:00:00.500Z\\""), column);
                }

                @Test void aReplayedResultKeepsItsDateTime() throws Exception {
                    var json = new com.fasterxml.jackson.databind.ObjectMapper();
                    for (boolean replayed : new boolean[] { false, true }) {
                        var reply = http.perform(MockMvcRequestBuilders.post("/api/seats.mark").contentType("application/json")
                                .cookie(new jakarta.servlet.http.Cookie("spp-client", "6f1d2c3b-4a5e-4f60-8a7b-9c0d1e2f3a4b"))
                                .header("X-SPP-Request-Serial", "replay-1")
                                .content("{\\"stamp\\":{\\"code\\":\\"s1\\",\\"at\\":\\"2026-12-10T09:00:00.5Z\\",\\"zero\\":\\"2026-12-10T09:00:00Z\\",\\"past\\":\\"1969-12-31T23:59:59.875Z\\",\\"missing\\":null}}"))
                                .andReturn().getResponse();
                        assertEquals(200, reply.getStatus(), reply.getContentAsString());
                        var body = json.readTree(reply.getContentAsString());
                        assertEquals(replayed, body.path("replayed").asBoolean(), body.toString());
                        var stamp = body.path("participants").path("stamp");
                        assertEquals("2026-12-10T09:00:00.000Z", stamp.path("zero").textValue());
                        assertEquals("1969-12-31T23:59:59.875Z", stamp.path("past").textValue());
                        assertTrue(stamp.path("missing").isNull());
                        assertEquals("2026-12-10T09:00:00.500Z", stamp.path("at").asText(), body.toString());
                        assertEquals(1, body.path("participants").path("stamp").path("times").asInt(), body.toString());
                    }
                    var stored = db.queryForList("SELECT response FROM \\"SPP_REQUEST_OUTCOMES\\" WHERE response IS NOT NULL",
                            String.class);
                    assertFalse(stored.isEmpty());
                    for (String response : stored) {
                        var stamp = json.readTree(response).path("participants").path("stamp");
                        assertEquals("2026-12-10T09:00:00.500Z", stamp.path("at").textValue());
                        assertEquals("2026-12-10T09:00:00.000Z", stamp.path("zero").textValue());
                        assertEquals("1969-12-31T23:59:59.875Z", stamp.path("past").textValue());
                        assertTrue(stamp.path("missing").isNull());
                    }
                }
            }
            """;

    /** The inline performer column itself holds the canonical text (TypeScript, PostgreSQL). */
    static final String TS_SEATS_CHECKS = """
            import { expect, test } from "vitest";
            import { sql } from "kysely";
            import { databaseCase } from "./database-case";

            test("The inline performer column holds canonical text", async () => {
              await databaseCase(async (t) => {
                const body = JSON.stringify({ booking: { code: "b9", seat: { person: { pid: "P9", joined: "2026-12-10T09:00:00.5Z" }, row: 1 } } });
                const response = await fetch(t.address + "/api/seats.storeSeat", { method: "POST", headers: { "content-type": "application/json" }, body });
                const text = await response.text();
                expect(response.status, text).toBe(200);
                const rows = await sql<Record<string, unknown>>`SELECT "SPP_PERFORMER_PERSON" AS person FROM "SEATS"`.execute(t.db);
                expect(String(rows.rows[0].person)).toContain('"joined":"2026-12-10T09:00:00.500Z"');
              }, false, "seats");
            });

            test("A replayed result keeps its DateTime", async () => {
              await databaseCase(async (t) => {
                const body = JSON.stringify({ stamp: { code: "s1", at: "2026-12-10T09:00:00.5Z", zero: "2026-12-10T09:00:00Z", past: "1969-12-31T23:59:59.875Z", missing: null } });
                for (const replayed of [false, true]) {
                  const response = await fetch(t.address + "/api/seats.mark", { method: "POST", body, headers: {
                    "content-type": "application/json", cookie: "spp-client=6f1d2c3b-4a5e-4f60-8a7b-9c0d1e2f3a4b",
                    "X-SPP-Request-Serial": "replay-1" } });
                  const text = await response.text();
                  expect(response.status, text).toBe(200);
                  const reply = JSON.parse(text);
                  expect(reply.replayed, text).toBe(replayed);
                  expect(reply.participants.stamp, text).toMatchObject({
                    zero: "2026-12-10T09:00:00.000Z", past: "1969-12-31T23:59:59.875Z", missing: null,
                  });
                  expect(reply.participants.stamp.at, text).toBe("2026-12-10T09:00:00.500Z");
                  expect(Number(reply.participants.stamp.times), text).toBe(1);
                }
                const stored = await sql<{ response: string }>`
                  SELECT response FROM "SPP_REQUEST_OUTCOMES" WHERE response IS NOT NULL
                `.execute(t.db);
                expect(stored.rows.length).toBeGreaterThan(0);
                for (const row of stored.rows) {
                  expect(JSON.parse(row.response).stamp).toMatchObject({
                    at: "2026-12-10T09:00:00.500Z", zero: "2026-12-10T09:00:00.000Z",
                    past: "1969-12-31T23:59:59.875Z", missing: null,
                  });
                }
              }, false, "seats");
            });
            """;

    /** Adds the storage and HTTP checks of {@link #SPRING_CHECKS} to a generated Spring project. */
    private static void addSpringChecks(Path project) throws Exception {
        Path test = project.resolve("src/test/java/com/servpp/generated/crew/CrewStorageChecksTest.java");
        Files.createDirectories(test.getParent());
        Files.writeString(test, SPRING_CHECKS);
    }

    /**
     * Runs inside the generated Spring project. The JSON columns hold canonical text; an invalid DateTime is refused on
     * the envelope route with 400 {"error": code} (like any unreadable envelope body, also pinned here), and with
     * problem+json and the status the route gives any business rejection without a declared status: 400 on the
     * APP-declared route (/crew/rosters/{id}) and on the derived resource routes (POST /rosters, GET /rosters/{code},
     * GET /crew/read-from with the instant in the query); nothing is stored. The derived routes answer canonical text.
     */
    static final String SPRING_CHECKS = """
            package com.servpp.generated.crew;

            import static org.junit.jupiter.api.Assertions.*;

            import com.fasterxml.jackson.databind.JsonNode;
            import com.fasterxml.jackson.databind.ObjectMapper;
            import org.junit.jupiter.api.Test;
            import org.springframework.beans.factory.annotation.Autowired;
            import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
            import org.springframework.boot.test.context.SpringBootTest;
            import org.springframework.jdbc.core.JdbcTemplate;
            import org.springframework.test.annotation.DirtiesContext;
            import org.springframework.test.web.servlet.MockMvc;
            import org.springframework.test.web.servlet.MvcResult;
            import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

            @SpringBootTest(classes = com.servpp.generated.Application.class,
                    properties = {"spp.web-startup.enabled=false", "spp.web.envelope-enabled=true"})
            @AutoConfigureMockMvc
            @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
            class CrewStorageChecksTest {
                @Autowired MockMvc http;
                @Autowired JdbcTemplate db;
                private final ObjectMapper json = new ObjectMapper();

                private MvcResult post(String path, String body) throws Exception {
                    return http.perform(MockMvcRequestBuilders.post(path).contentType("application/json").content(body)).andReturn();
                }

                private java.util.List<String> texts(String code) throws Exception {
                    var found = new java.util.ArrayList<String>();
                    for (var row : db.queryForList("SELECT * FROM \\"ROSTERS\\" WHERE \\"CODE\\" = ?", code))
                        for (Object value : row.values()) {
                            if (value instanceof java.sql.Clob clob) value = clob.getSubString(1, (int) clob.length());
                            if (value instanceof String text) found.add(text);
                        }
                    return found;
                }

                @Test void jsonColumnsHoldCanonicalText() throws Exception {
                    var reply = post("/api/crew.plan", "{\\"roster\\":{\\"code\\":\\"s1\\",\\"starts\\":\\"2027-01-01T00:00:00Z\\","
                            + "\\"legs\\":[{\\"code\\":\\"a\\",\\"dep\\":\\"2026-12-10T09:00:00.5Z\\",\\"arr\\":\\"0001-01-01T00:00:00Z\\"}],"
                            + "\\"lead\\":{\\"code\\":\\"L\\",\\"dep\\":\\"2026-11-01T01:30:00Z\\",\\"arr\\":\\"9999-12-31T23:59:59.999Z\\"},"
                            + "\\"marks\\":[\\"2026-12-10T09:00:00Z\\"]}}");
                    assertEquals(200, reply.getResponse().getStatus(), reply.getResponse().getContentAsString());
                    var texts = texts("s1");
                    String all = String.join("\\n", texts);
                    assertTrue(all.contains("\\"dep\\":\\"2026-12-10T09:00:00.500Z\\""), all);
                    assertTrue(all.contains("\\"arr\\":\\"0001-01-01T00:00:00.000Z\\""), all);
                    assertTrue(all.contains("[\\"2026-12-10T09:00:00.000Z\\"]"), all);
                    assertFalse(java.util.regex.Pattern.compile("\\"(dep|arr)\\":\\\\s*-?[0-9]").matcher(all).find(), all);
                    for (String text : texts)
                        if (text.contains("\\"code\\":\\"L\\"")) assertTrue(text.contains("\\"arr\\":\\"9999-12-31T23:59:59.999Z\\""), text);
                }

                @Test void anInvalidDateTimeIsRefusedInTheShapeOfEachEntry() throws Exception {
                    String[][] cases = { { "\\"2026-12-10T10:00:00+08:00\\"", "SPP_DATETIME_INVALID" },
                            { "1796292000000", "SPP_DATETIME_INVALID" }, { "\\"0000-12-31T23:59:59Z\\"", "SPP_DATE_RANGE" } };
                    for (String[] item : cases) {
                        var envelope = post("/api/crew.plan", "{\\"roster\\":{\\"code\\":\\"x1\\",\\"starts\\":" + item[0] + "}}").getResponse();
                        assertEquals(400, envelope.getStatus(), envelope.getContentAsString());
                        assertEquals(json.readTree("{\\"error\\":\\"" + item[1] + "\\"}"), json.readTree(envelope.getContentAsString()));
                        var rest = post("/crew/rosters/x2", "{\\"starts\\":" + item[0] + "}").getResponse();
                        assertEquals(400, rest.getStatus(), rest.getContentAsString());
                        assertTrue(String.valueOf(rest.getContentType()).startsWith("application/problem+json"), rest.getContentType());
                        JsonNode problem = json.readTree(rest.getContentAsString());
                        assertEquals(item[1], problem.path("code").asText(), rest.getContentAsString());
                        assertEquals(400, problem.path("status").asInt(), rest.getContentAsString());
                        assertEquals("Business rejection", problem.path("title").asText(), rest.getContentAsString());
                    }
                    assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM \\"ROSTERS\\" WHERE \\"CODE\\" IN ('x1', 'x2')", Integer.class));
                    var accepted = post("/crew/rosters/x3", "{\\"starts\\":\\"2027-01-01T00:00:00Z\\"}").getResponse();
                    assertEquals(200, accepted.getStatus(), accepted.getContentAsString());
                    assertEquals("2027-01-01T00:00:00.000Z", json.readTree(accepted.getContentAsString()).path("starts").asText());
                }

                private MvcResult get(String path) throws Exception {
                    return http.perform(MockMvcRequestBuilders.get(java.net.URI.create(path))).andReturn();
                }

                private void assertDateTimeRefused(MvcResult result, String what) throws Exception {
                    var response = result.getResponse();
                    assertEquals(400, response.getStatus(), what + " " + response.getContentAsString());
                    assertTrue(String.valueOf(response.getContentType()).startsWith("application/problem+json"), what);
                    JsonNode problem = json.readTree(response.getContentAsString());
                    assertEquals("SPP_DATETIME_INVALID", problem.path("code").asText(), what + " " + response.getContentAsString());
                    assertEquals(400, problem.path("status").asInt(), what);
                    assertEquals("Business rejection", problem.path("title").asText(), what);
                }

                @Test void derivedRoutesTakeStrictTextAndAnswerCanonicalText() throws Exception {
                    for (String roster : new String[] { "\\"code\\":\\"p1\\",\\"starts\\":\\"2026-12-10T10:00:00+08:00\\"",
                            "\\"code\\":\\"p2\\",\\"starts\\":\\"2026-12-10T10:00:00Z\\",\\"legs\\":[{\\"code\\":\\"a\\",\\"dep\\":5}]",
                            "\\"code\\":\\"p3\\",\\"starts\\":\\"2026-12-10T10:00:00Z\\",\\"marks\\":[\\"x\\"]",
                            "\\"code\\":\\"p5\\",\\"starts\\":\\"2026-12-10T10:00:00.123456789Z\\"" })
                        assertDateTimeRefused(post("/rosters", "{\\"roster\\":{" + roster + "}}"), roster);
                    assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM \\"ROSTERS\\"", Integer.class));
                    var created = post("/rosters", "{\\"roster\\":{\\"code\\":\\"p4\\",\\"starts\\":\\"2026-12-10T10:00:00Z\\","
                            + "\\"legs\\":[{\\"code\\":\\"a\\",\\"dep\\":\\"2026-12-10T09:00:00.5Z\\",\\"arr\\":\\"2026-12-10T11:00:00Z\\"}],"
                            + "\\"lead\\":{\\"code\\":\\"L\\",\\"dep\\":\\"2026-12-10T08:00:00Z\\",\\"arr\\":\\"2026-12-10T12:00:00Z\\"},"
                            + "\\"marks\\":[\\"2026-12-10T09:00:00Z\\"]}}").getResponse();
                    assertEquals(201, created.getStatus(), created.getContentAsString());
                    for (var reply : new JsonNode[] { json.readTree(created.getContentAsString()),
                            json.readTree(get("/rosters/p4").getResponse().getContentAsString()) }) {
                        assertEquals("2026-12-10T10:00:00.000Z", reply.path("roster").path("starts").asText(), reply.toString());
                        assertEquals("2026-12-10T09:00:00.500Z", reply.path("roster").path("legs").path(0).path("dep").asText(), reply.toString());
                        assertEquals("2026-12-10T08:00:00.000Z", reply.path("roster").path("lead").path("dep").asText(), reply.toString());
                        assertEquals("2026-12-10T09:00:00.000Z", reply.path("roster").path("marks").path(0).asText(), reply.toString());
                    }
                    for (String low : new String[] { "2026-12-10T18:00:00%2B08:00", "5", "2026-12-10T10:00:00.123456789Z" })
                        assertDateTimeRefused(get("/crew/read-from?low=" + low), low);
                    var read = get("/crew/read-from?low=2026-12-10T10:00:00Z").getResponse();
                    assertEquals(200, read.getStatus(), read.getContentAsString());
                    JsonNode window = json.readTree(read.getContentAsString());
                    assertEquals("2026-12-10T10:00:00.000Z", window.path("window").path("low").asText(), window.toString());
                    assertEquals("2026-12-10T10:00:00.000Z", window.path("results").path(0).path("starts").asText(), window.toString());
                }

                @Test void anUnreadableEnvelopeBodyIsMalformed() throws Exception {
                    for (String body : new String[] { "{\\"roster\\":", "{\\"roster\\":{\\"code\\":\\"x4\\",\\"late\\":\\"many\\"}}" }) {
                        var envelope = post("/api/crew.plan", body).getResponse();
                        assertEquals(400, envelope.getStatus(), envelope.getContentAsString());
                        assertEquals(json.readTree("{\\"error\\":\\"MALFORMED_REQUEST\\"}"), json.readTree(envelope.getContentAsString()));
                    }
                }
            }
            """;

    /**
     * Runs inside the generated TypeScript project (vitest, the generated database harness). The JSON columns hold
     * canonical text; an invalid DateTime is refused on the envelope route with 400 {"error": code} and on the REST
     * routes (APP-declared and derived) with problem+json 400, the status every target gives a business rejection
     * without a declared status that matches no name rule; a reply turns only instants into text, every other fact keeps the
     * shared wire form.
     */
    static final String TS_CHECKS = """
            import { expect, test } from "vitest";
            import { sql } from "kysely";
            import { databaseCase } from "./database-case";
            import { decimal } from "../src/decimal";
            import { projectReply as instantReply, wireFact as instantFact } from "../src/datetimes";
            import { projectReply, wireFact } from "../src/wire";

            async function post(address: string, path: string, body: string) {
              const response = await fetch(address + path, { method: "POST", headers: { "content-type": "application/json" }, body });
              return { status: response.status, type: response.headers.get("content-type") ?? "", text: await response.text() };
            }

            const roster = {
              roster: {
                code: "s1", starts: "2027-01-01T00:00:00Z",
                legs: [{ code: "a", dep: "2026-12-10T09:00:00.5Z", arr: "0001-01-01T00:00:00Z" }],
                lead: { code: "L", dep: "2026-11-01T01:30:00Z", arr: "9999-12-31T23:59:59.999Z" },
                marks: ["2026-12-10T09:00:00Z", "1969-12-31T23:59:59.875Z", null],
              },
            };

            test("JSON columns hold DateTime facts as canonical text", async () => {
              await databaseCase(async (t) => {
                const reply = await post(t.address, "/api/crew.plan", JSON.stringify(roster));
                expect(reply.status, reply.text).toBe(200);
                const rows = await sql<Record<string, unknown>>`SELECT * FROM "ROSTERS" WHERE "CODE" = 's1'`.execute(t.db);
                const texts = rows.rows.flatMap((row) => Object.values(row)).filter((value): value is string => typeof value === "string");
                const all = texts.join("\\n");
                expect(all).toContain('"dep":"2026-12-10T09:00:00.500Z"');
                expect(all).toContain('"arr":"0001-01-01T00:00:00.000Z"');
                expect(all).toContain('["2026-12-10T09:00:00.000Z","1969-12-31T23:59:59.875Z",null]');
                expect(all).not.toMatch(/"(dep|arr)":\\s*-?[0-9]/);
                for (const text of texts) if (text.includes('"code":"L"')) expect(text).toContain('"arr":"9999-12-31T23:59:59.999Z"');
                // Existing rows written before null entries were retained use the same array of canonical strings.
                const legacy = ["1969-12-31T23:59:59.875Z", "2026-12-10T09:00:00.000Z"];
                await sql`UPDATE "ROSTERS" SET "MARKS" = ${JSON.stringify(legacy)} WHERE "CODE" = 's1'`.execute(t.db);
                const read = await post(t.address, "/api/crew.readRoster", '{"roster":{"code":"s1"}}');
                expect(read.status, read.text).toBe(200);
                expect(JSON.parse(read.text).participants.roster.marks).toEqual(legacy);
              }, false, "crew");
            });

            test("An invalid DateTime is refused in the shape of each entry", async () => {
              await databaseCase(async (t) => {
                const cases: Array<[unknown, string]> = [
                  ["2026-12-10T10:00:00+08:00", "SPP_DATETIME_INVALID"],
                  [1796292000000, "SPP_DATETIME_INVALID"],
                  ["0000-12-31T23:59:59Z", "SPP_DATE_RANGE"],
                ];
                for (const [starts, code] of cases) {
                  const envelope = await post(t.address, "/api/crew.plan", JSON.stringify({ roster: { code: "x1", starts } }));
                  expect(envelope.status, envelope.text).toBe(400);
                  expect(JSON.parse(envelope.text)).toEqual({ error: code });
                  const rest = await post(t.address, "/crew/rosters/x2", JSON.stringify({ starts }));
                  expect(rest.status, rest.text).toBe(400);
                  expect(rest.type).toContain("application/problem+json");
                  expect(JSON.parse(rest.text)).toEqual({
                    type: "about:blank", title: "Business rejection", status: 400,
                    code, detail: code, instance: "/crew/rosters/x2",
                  });
                }
                const stored = await sql<{ n: string }>`SELECT COUNT(*) AS n FROM "ROSTERS"`.execute(t.db);
                expect(Number(stored.rows[0].n)).toBe(0);
                const accepted = await post(t.address, "/crew/rosters/x3", JSON.stringify({ starts: "2027-01-01T00:00:00Z" }));
                expect(accepted.status, accepted.text).toBe(200);
                expect(JSON.parse(accepted.text).starts).toBe("2027-01-01T00:00:00.000Z");
              }, false, "crew");
            });

            async function refused(reply: { status: number; type: string; text: string }, what: string) {
              expect(reply.status, what + " " + reply.text).toBe(400);
              expect(reply.type).toContain("application/problem+json");
              expect(JSON.parse(reply.text)).toMatchObject({ code: "SPP_DATETIME_INVALID", status: 400, title: "Business rejection" });
            }

            async function get(address: string, path: string) {
              const response = await fetch(address + path);
              return { status: response.status, type: response.headers.get("content-type") ?? "", text: await response.text() };
            }

            test("Derived routes take strict text and answer canonical text", async () => {
              await databaseCase(async (t) => {
                const bad: Array<Record<string, unknown>> = [
                  { code: "p1", starts: "2026-12-10T10:00:00+08:00" },
                  { code: "p2", starts: "2026-12-10T10:00:00Z", legs: [{ code: "a", dep: 5 }] },
                  { code: "p3", starts: "2026-12-10T10:00:00Z", marks: ["x"] },
                  { code: "p5", starts: "2026-12-10T10:00:00.123456789Z" },
                ];
                for (const roster of bad) await refused(await post(t.address, "/rosters", JSON.stringify({ roster })), JSON.stringify(roster));
                const stored = await sql<{ n: string }>`SELECT COUNT(*) AS n FROM "ROSTERS"`.execute(t.db);
                expect(Number(stored.rows[0].n)).toBe(0);
                const created = await post(t.address, "/rosters", JSON.stringify({ roster: {
                  code: "p4", starts: "2026-12-10T10:00:00Z",
                  legs: [{ code: "a", dep: "2026-12-10T09:00:00.5Z", arr: "2026-12-10T11:00:00Z" }],
                  lead: { code: "L", dep: "2026-12-10T08:00:00Z", arr: "2026-12-10T12:00:00Z" },
                  marks: ["2026-12-10T09:00:00Z"] } }));
                expect(created.status, created.text).toBe(201);
                for (const text of [created.text, (await get(t.address, "/rosters/p4")).text]) {
                  const reply = JSON.parse(text);
                  expect(reply.roster.starts, text).toBe("2026-12-10T10:00:00.000Z");
                  expect(reply.roster.legs[0].dep, text).toBe("2026-12-10T09:00:00.500Z");
                  expect(reply.roster.lead.dep, text).toBe("2026-12-10T08:00:00.000Z");
                  expect(reply.roster.marks[0], text).toBe("2026-12-10T09:00:00.000Z");
                }
                for (const low of ["2026-12-10T18:00:00%2B08:00", "5", "2026-12-10T10:00:00.123456789Z"])
                  await refused(await get(t.address, "/crew/read-from?low=" + low), low);
                const read = await get(t.address, "/crew/read-from?low=2026-12-10T10:00:00Z");
                expect(read.status, read.text).toBe(200);
                const window = JSON.parse(read.text);
                expect(window.window.low, read.text).toBe("2026-12-10T10:00:00.000Z");
                expect(window.results[0].starts, read.text).toBe("2026-12-10T10:00:00.000Z");
              }, false, "crew");
            });

            test("A reply turns only instants into text", async () => {
              const facts = { late: decimal("3"), legCount: decimal("2"), hours: decimal("1.50"), ok: true, status: "OPEN",
                legs: [{ code: "a", ok: false }], marks: [], none: null };
              expect(JSON.stringify(instantReply([[["roster"], facts]]))).toBe(JSON.stringify(projectReply([[["roster"], facts]])));
              expect(JSON.stringify(instantFact(facts))).toBe(JSON.stringify(wireFact(facts)));
              await databaseCase(async (t) => {
                const reply = await post(t.address, "/api/crew.plan", JSON.stringify({ roster: { ...roster.roster, code: "s2" } }));
                expect(reply.status, reply.text).toBe(200);
                expect(reply.text).toMatch(/"late":0[,}]/);
                expect(reply.text).toMatch(/"loopLate":0[,}]/);
                expect(reply.text).toMatch(/"legCount":1[,}]/);
                expect(reply.text).toMatch(/"hours":1\\.50?[,}]/);
                expect(reply.text).toMatch(/"ok":true[,}]/);
                expect(reply.text).toMatch(/"status":"OPEN"[,}]/);
                expect(reply.text).toContain('"dep":"2026-12-10T09:00:00.500Z"');
              }, false, "crew");
            });
            """;
}
