package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A request body the server cannot decode (an unknown enum code, bad JSON) is the caller's mistake: 400 on all three
 * targets, on the envelope route and on the APP REST route (fixture src/test/resources/enum-request). Every cell of the
 * status matrix prints one MATRIX line. The Spring cells run with -Dspp.spring.verifyGeneratedProjects=true
 * (EnumRequestSpringTest), the TypeScript cells when SPP_TS_TEST_DATABASE_URL is set (enum-request.test.ts).
 */
public class EnumRequestTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final Path FIXTURE = Path.of("src/test/resources/enum-request").toAbsolutePath();

    private Path source(String datasource, String driver) throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("kinds.spp", "kinds.app", "kinds.spptest")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("kinds.phy"), """
                domain kinds;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; config table = "records"; }
                    backend kindsDb { adapter localJdbc; at kindsResource; repository records;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; }
                } }
                """.formatted(datasource, driver));
        return source;
    }

    @Test public void nativeAnswers400ForAnUnknownEnumCodeAndBadJsonOnBothRoutes() throws Exception {
        Path source = source("jdbc:h2:mem:kinds;DB_CLOSE_DELAY=-1", "org.h2.Driver");
        Path output = NativeHttpApp.run(temporary, source, "kinds.spptest", "com.servpp.generated.KindsAppApplication",
            (client, port, generated) -> {
                String[][] routes = {{"envelope", "/api/kinds.plain"}, {"rest", "/kinds/classify"}};
                String[][] inputs = {{"unknown-enum", "{\"item\":{\"kind\":\"NOPE\"},\"kind\":\"NOPE\"}"}, {"bad-json", "{\"kind\":"}};
                for (String[] route : routes) for (String[] input : inputs) {
                    var reply = post(client, port, route[1], input[1]);
                    System.out.println("MATRIX|native|" + route[0] + "|" + input[0] + "|" + reply.statusCode() + "|" + reply.body());
                    assertEquals(route[0] + " " + input[0] + " " + reply.body(), 400, reply.statusCode());
                    if (route[0].equals("rest") && input[0].equals("bad-json")) {
                        assertProblem(reply, route[1], 400, "MALFORMED_REQUEST");
                    }
                }
                var json = new com.fasterxml.jackson.databind.ObjectMapper();
                for (String path : List.of("/api/kinds.inspect", "/api/kinds.plain", "/kinds/classify")) {
                    String lines = "{\"lines\":[{\"n\":1},null]}";
                    String body = path.endsWith("plain") ? "{\"item\":" + lines + "}" : lines;
                    var reply = post(client, port, path, body);
                    assertEquals(path + " " + reply.body(), 400, reply.statusCode());
                    assertEquals("MALFORMED_REQUEST", json.readTree(reply.body()).path(path.startsWith("/api/") ? "error" : "code").asText());
                }
                var valid = post(client, port, "/api/kinds.inspect", "{\"lines\":[{}]}");
                assertEquals(valid.body(), 200, valid.statusCode());
                var business = post(client, port, "/kinds/classify", "{\"count\":42}");
                assertEquals(business.body(), 409, business.statusCode());
                assertEquals("MALFORMED_REQUEST", json.readTree(business.body()).path("code").asText());

                String key = "{\"item\":{\"code\":\"legacy\"}}";
                var inserted = post(client, port, "/api/kinds.addItem", key);
                assertEquals(inserted.body(), 200, inserted.statusCode());
                try (var db = java.sql.DriverManager.getConnection("jdbc:h2:mem:kinds"); var statement = db.createStatement()) {
                    assertEquals(1, statement.executeUpdate("UPDATE ITEMS SET LINES = '[{\"n\":7},null]' WHERE CODE = 'legacy'"));
                }
                var read = post(client, port, "/api/kinds.readItem", key);
                assertEquals(read.body(), 200, read.statusCode());
                assertEquals(read.body(), 7, json.readTree(read.body()).at("/participants/item/lines/0/n").asInt());
            });
        var api = io.swagger.v3.core.util.Yaml.mapper().readTree(output.resolve("openapi/kinds.spp.yaml").toFile());
        var items = api.at("/components/schemas/InspectRequest/properties/lines/items");
        assertTrue(items.toString(), items.has("$ref"));
        assertFalse(items.toString(), items.path("nullable").asBoolean());
    }

    static void assertProblem(java.net.http.HttpResponse<String> reply, String path, int status, String code) throws Exception {
        assertEquals(reply.body(), status, reply.statusCode());
        assertEquals("application/problem+json", reply.headers().firstValue("Content-Type").orElseThrow());
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals(json.valueToTree(java.util.Map.of("type", "about:blank", "title", "Business rejection",
                "status", status, "detail", code, "instance", path, "code", code)), json.readTree(reply.body()));
    }

    static java.net.http.HttpResponse<String> post(java.net.http.HttpClient client, int port, String path, String body)
            throws Exception {
        return client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(30)).header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test public void springAnswers400ForAnUnknownEnumCodeAndBadJsonOnBothRoutes() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = source("jdbc:h2:mem:kinds;DB_CLOSE_DELAY=-1", "org.h2.Driver");
        Path app = source.resolve("kinds.app");
        Files.writeString(app, Files.readString(app).replace("count=item.count", "count=item.count, lines=item.lines"));
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = out.resolve("src/test/java/com/servpp/generated/kinds/EnumRequestSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/EnumRequestSpringTest.java"), test);
            SpringTargetTest.verify(out);
            System.out.print(Files.readString(out.resolve("target/enum-matrix.txt")));
        }
    }

    @Test public void typeScriptAnswers400ForAnUnknownEnumCodeAndBadJsonOnBothRoutes() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source("jdbc:postgresql://localhost/kinds", "org.postgresql.Driver");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        var api = new com.fasterxml.jackson.databind.ObjectMapper().readTree(out.resolve("openapi.json").toFile());
        var items = api.at("/components/schemas/kinds.classifyRequest/properties/lines/items");
        assertTrue(items.toString(), items.has("$ref"));
        assertFalse(items.toString(), items.path("nullable").asBoolean());
        Files.copy(FIXTURE.resolve("enum-request.test.ts"), out.resolve("enum-request.test.ts"));
        ConcurrentSettleTsTargetTest.runPostgres(out, "enum-request", false);
    }

    @Test public void typeScriptDistinguishesAnApiDomainFromTheEnvelope() throws Exception {
        Path source = source("jdbc:postgresql://localhost/kinds", "org.postgresql.Driver");
        for (String suffix : List.of(".spp", ".app", ".phy", ".spptest")) {
            Path file = source.resolve("kinds" + suffix);
            Files.writeString(file, Files.readString(file).replace("kinds", "api").replace("path=\"classify\"", "path=\"submit\""));
        }
        Path out = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        Files.writeString(out.resolve("api-domain.test.ts"), """
                import { expect, test } from "vitest";
                import { createApp } from "./src/bootstrap";
                import { databaseCase } from "./test/database-case";

                test("a REST path under /api uses the problem response with either envelope setting", async () => {
                  await databaseCase(async t => {
                    const post = (address: string, path: string, body: string) => fetch(address + path, {
                      method: "POST", headers: { "content-type": "application/json" }, body,
                    });
                    const restOnly = await createApp(t.db, false);
                    try {
                      await restOnly.listen(0, "127.0.0.1");
                      for (const address of [t.address, await restOnly.getUrl()]) {
                        const valid = await post(address, "/api/submit", '{"count":1}');
                        expect(valid.status).toBe(200);
                        expect(await valid.json()).toEqual({count: 2});
                        const bad = await post(address, "/api/submit?trace=1", '{"count":');
                        expect(bad.status).toBe(400);
                        expect(bad.headers.get("content-type")).toContain("application/problem+json");
                        expect(await bad.json()).toMatchObject({code: "MALFORMED_REQUEST", instance: "/api/submit"});
                      }
                      const envelope = await post(t.address, "/api/api.plain", '{"item":');
                      expect(envelope.status).toBe(400);
                      expect(envelope.headers.get("content-type")).not.toContain("application/problem+json");
                    } finally {
                      await restOnly.close();
                    }
                  }, false, "api");
                });
                """);
        ConcurrentSettleTsTargetTest.runPostgres(out, "api-domain", false);
    }
}
