package com.servpp.sdk.basic;

import java.io.ByteArrayOutputStream;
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
        Path output = temporary.getRoot().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        var api = io.swagger.v3.core.util.Yaml.mapper().readTree(output.resolve("openapi/kinds.spp.yaml").toFile());
        var items = api.at("/components/schemas/InspectRequest/properties/lines/items");
        assertTrue(items.toString(), items.has("$ref"));
        assertFalse(items.toString(), items.path("nullable").asBoolean());
        Path classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        // The HTTP worker and the generated classes must share Jackson's module types.
        var urls = new URL[]{classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()};
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls, getClass().getClassLoader())) {
            thread.setContextClassLoader(loader);
            var application = loader.loadClass("com.servpp.generated.KindsAppApplication");
            try (var app = (AutoCloseable) application.getConstructor().newInstance();
                 var server = (AutoCloseable) application.getMethod("serve", java.net.InetSocketAddress.class)
                         .invoke(app, new java.net.InetSocketAddress("127.0.0.1", 0));
                 var client = java.net.http.HttpClient.newHttpClient()) {
                int port = (int) server.getClass().getMethod("port").invoke(server);
                String[][] routes = {{"envelope", "/api/kinds.plain"}, {"rest", "/kinds/classify"}};
                String[][] inputs = {{"unknown-enum", "{\"item\":{\"kind\":\"NOPE\"},\"kind\":\"NOPE\"}"}, {"bad-json", "{\"kind\":"}};
                for (String[] route : routes) for (String[] input : inputs) {
                    var reply = post(client, port, route[1], input[1]);
                    System.out.println("MATRIX|native|" + route[0] + "|" + input[0] + "|" + reply.statusCode() + "|" + reply.body());
                    assertEquals(route[0] + " " + input[0] + " " + reply.body(), 400, reply.statusCode());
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
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static java.net.http.HttpResponse<String> post(java.net.http.HttpClient client, int port, String path, String body)
            throws Exception {
        return client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(30)).header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test public void springAnswers400ForAnUnknownEnumCodeAndBadJsonOnBothRoutes() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = source("jdbc:h2:mem:kinds;DB_CLOSE_DELAY=-1", "org.h2.Driver");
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
}
