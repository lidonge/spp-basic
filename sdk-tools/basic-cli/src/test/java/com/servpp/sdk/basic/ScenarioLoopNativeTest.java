package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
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
 * The bounded scenario loop on the native target, over a generic batch (src/test/resources/scenario-loop): zero, one,
 * three and twenty items, twenty-one items refused as a whole (also inside serial, an if, a guard body, a transaction
 * with a failure handler, a failure handler, and before the first write of a transaction), a failure at item 2 (rollback, no item-3 work), a blank line that stops the reads,
 * a read that misses (no stale identity), a check that ends only its serial block, and the loop against the same step
 * written out three times (U = L).
 */
public class ScenarioLoopNativeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "scenario-loop").toAbsolutePath(); }

    @Test public void loopSuiteRunsOnTheNativeTarget() throws Throwable {
        assertEquals(27, runNativeSuite(fixture(), fixture().resolve("shelves.spptest")));
        assertEquals(3, runNativeSuite(fixture(), fixture().resolve("serial.spptest")));
    }

    /** The declared {@code @rejectionStatus} of the fixture (422) is the HTTP status of a loop refusal on the native route. */
    @Test public void declaredStatusAppliesToLoopRefusal() throws Exception {
        Path source = temporary.newFolder("http-source").toPath();
        try (var files = Files.list(fixture())) {
            for (Path file : files.filter(Files::isRegularFile).toList())
                Files.copy(file, source.resolve(file.getFileName().toString()));
        }
        Path app = source.resolve("shelves.app");
        String model = Files.readString(app);
        assertTrue(model, model.contains("@rejectionStatus(SCENARIO_LOOP_BOUND_EXCEEDED=\"422\") { }"));
        // the generated native application is built for the environment NativeHttpApp asks for
        Files.writeString(app, model.replace("environment develop", "environment testing"));
        NativeHttpApp.run(temporary, source, "shelves.spptest", "com.servpp.generated.ShelvesAppApplication",
                (client, port, loader) -> {
                    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                    String line = "{\"account\":\"A1\",\"amount\":1},";
                    var refused = post(client, port, "{\"lines\":[" + line.repeat(20) + "{\"account\":\"A1\",\"amount\":1}]}");
                    assertEquals(refused.body(), 422, refused.statusCode());
                    var problem = mapper.readTree(refused.body());
                    assertEquals(refused.body(), "SCENARIO_LOOP_BOUND_EXCEEDED", problem.path("code").asText());
                    assertEquals(refused.body(), 422, problem.path("status").asInt());
                });
    }

    private static java.net.http.HttpResponse<String> post(java.net.http.HttpClient client, int port, String body) throws Exception {
        return client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/shelves/positive"))
                .timeout(java.time.Duration.ofSeconds(180)).header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test public void generatedShape() throws Exception {
        var output = temporary.getRoot().toPath().resolve("shape");
        Main.run(new String[]{"generate", "--source", fixture().toString(), "--output", output.toString(), "--environment", "develop"});
        String review = Files.readString(output.resolve("src/main/java/com/servpp/generated/shelves/service/SimpleReview.java"));
        // the bound check before the snapshot, one for, no label for the loop itself
        assertEquals(review, 1, review.split("for \\(final ", -1).length - 1);
        assertTrue(review, review.contains(".size() > 20) throw new com.servpp.service.transaction.ScenarioRequestRefusal(\"SCENARIO_LOOP_BOUND_EXCEEDED\")"));
        assertFalse(review, review.contains("Math.min("));
        assertFalse(review, review.contains("$sppLoop0:") || review.contains("$sppLoop1:"));
        assertTrue(review, review.contains("break $sppBlock"));
        String apply = Files.readString(output.resolve("src/main/java/com/servpp/generated/shelves/service/SimpleApply.java"));
        assertTrue(apply, apply.contains("SourceTransactionBoundary.rejectCurrent"));
        // The request asks for the collection, never for the loop variable; the bound rejection is a documented answer.
        var api = new com.fasterxml.jackson.dataformat.yaml.YAMLMapper().readTree(output.resolve("openapi/http/shelves.spp.yaml").toFile());
        for (String request : new String[]{"ReviewRequest", "ApplyRequest"}) {
            var schema = api.path("components").path("requestBodies").path(request).path("content").path("application/json").path("schema");
            assertTrue(request + " " + schema, schema.path("required").toString().contains("\"batch\""));
            assertFalse(request + " " + schema, schema.path("properties").has("line") || schema.path("required").toString().contains("\"line\""));
        }
        assertTrue(Files.readString(output.resolve("openapi/http/shelves.spp.yaml")).contains("SCENARIO_LOOP_BOUND_EXCEEDED"));
    }

    @Test public void requirementsListTheLoop() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("requirements.md");
        Main.run(new String[]{"req", "--source", fixture().toString(), "--lang", "en", "--out", out.toString()});
        String text = Files.readString(out);
        assertTrue(text, text.contains("For each") && text.contains("line : batch.lines, max MAXIMUM_ITEMS"));
    }

    private int runNativeSuite(Path source, Path suite) throws Throwable {
        var output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "develop"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
        Files.writeString(testJava, generated.javaSource());
        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertEquals(diagnostics.toString(), 0, compiled);
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var nativeTest = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            int executed = 0;
            var failures = new ArrayList<String>();
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    failures.add(method.getName() + ": " + failure.getCause());
                }
                executed++;
            }
            assertTrue(String.join("\n", failures), failures.isEmpty());
            return executed;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
