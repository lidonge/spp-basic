package com.servpp.sdk.basic;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * The generated {@code <App>Application} is the process entry: it starts the HTTP adapter, registers the
 * APP-declared web extensions by typed calls, and its class name is recorded for deploy-gen.
 */
public class GeneratedAppWebExtensionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path generate(String webEntries) throws Exception {
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("stats.spp"), """
                domain stats;
                Role Counter { int total; }
                atomic calculate bump(Counter) { counter.total += 1; }
                readonly Scenario count(Counter) { bump; }
                Contract Result { int amount; int step; }
                atomic calculate copyTotal(Counter, Result) { result.amount = counter.total + 1; }
                readonly Scenario preview(Counter, Result) { copyTotal; }
                """);
        Files.writeString(input.resolve("stats.app"), """
                domain stats;
                application statsDesk { environment develop { deploy stats; } }
                scope { local { bump; count; copyTotal; preview; } }
                web {
                    expose count;
                    expose preview;
                %s
                }
                """.formatted(webEntries));
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", input.toString(), "--output", output.toString()});
        return output;
    }

    private static int compile(Path output, Path classes) throws Exception {
        var arguments = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        return ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new));
    }

    @Test public void generatedApplicationStartsAndRegistersDeclaredExtensions() throws Exception {
        var output = generate("    extension \"com.servpp.sdk.basic.PingWebExtension\";");
        String className = "com.servpp.generated.StatsDeskApplication";
        var source = Files.readString(output.resolve("src/main/java/" + className.replace('.', '/') + ".java"));
        assertTrue(source, source.contains("server.register(new com.servpp.sdk.basic.PingWebExtension());"));
        assertFalse(source, source.contains("ServiceLoader"));
        assertTrue(source, source.contains("System.getProperties().putIfAbsent(\"sun.net.httpserver.nodelay\", \"true\");"));

        var catalog = new Properties();
        try (var in = Files.newInputStream(output.resolve("src/main/resources/META-INF/spp/applications.properties"))) { catalog.load(in); }
        assertEquals("statsDesk", catalog.getProperty("application.0.name"));
        assertEquals(className, catalog.getProperty("application.0.mainClass"));

        var classes = temporary.newFolder().toPath();
        assertEquals(0, compile(output, classes));
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, getClass().getClassLoader())) {
            var type = loader.loadClass(className);
            assertNotNull(type.getMethod("main", String[].class));
            try (var application = (AutoCloseable) type.getConstructor().newInstance();
                 var server = (com.servpp.service.runtime.HttpRouteServer) type.getMethod("serve", InetSocketAddress.class)
                         .invoke(application, new InetSocketAddress("127.0.0.1", 0))) {
                var client = HttpClient.newHttpClient();
                var ready = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/spp/readiness")).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(ready.body(), 200, ready.statusCode());
                assertTrue(ready.body(), ready.body().contains("\"ready\":true"));
                var ping = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/spp/ping")).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, ping.statusCode());
                assertEquals("{\"pong\":true}", ping.body());
            }
        }
    }

    @Test public void omittedWebParticipantBehavesLikeAnEmptyObject() throws Exception {
        var output = generate("");
        var classes = temporary.newFolder().toPath();
        assertEquals(0, compile(output, classes));
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, getClass().getClassLoader());
             var client = HttpClient.newHttpClient()) {
            var type = loader.loadClass("com.servpp.generated.StatsDeskApplication");
            try (var app = (AutoCloseable) type.getConstructor().newInstance();
                 var server = (com.servpp.service.runtime.HttpRouteServer) type.getMethod("serve", InetSocketAddress.class)
                         .invoke(app, new InetSocketAddress("127.0.0.1", 0))) {
                var uri = URI.create("http://127.0.0.1:" + server.port() + "/api/stats.preview");
                for (var suffix : List.of("", ",\"result\":{}", ",\"result\":null")) {
                    var payload = "{\"counter\":{\"total\":5}" + suffix + "}";
                    var reply = client.send(HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.ofString(payload)).build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(reply.body(), 200, reply.statusCode());
                    var result = new com.fasterxml.jackson.databind.ObjectMapper().readTree(reply.body()).at("/participants/result");
                    assertEquals(6, result.path("amount").asInt());
                    assertEquals(0, result.path("step").asInt(-1));
                }
            }
        }
    }

    @Test public void anExtensionThatIsNotAWebServerExtensionFailsTheGeneratedCompile() throws Exception {
        var output = generate("    extension \"java.lang.StringBuilder\";");
        assertNotEquals(0, compile(output, temporary.newFolder().toPath()));
    }

    /** Rejected by APP validation ("APP web extension must name a fully qualified class", reported by the compiler worker). */
    @Test public void webExtensionMustBeAQualifiedClassName() {
        assertThrows(org.apache.maven.plugin.MojoExecutionException.class, () -> generate("    extension \"Ping\";"));
    }
}
