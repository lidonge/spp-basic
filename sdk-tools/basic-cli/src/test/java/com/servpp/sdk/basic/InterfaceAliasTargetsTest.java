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
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The interface-alias rule on the three targets (fixture src/test/resources/interface-aliases). G1: a scenario listed in two APP interface
 * blocks gets two routes, each with its own request and response projection and tag; a block that repeats a route is a
 * compile error. G8: an explicit projection on a scenario whose participants include a collection; the route starts the
 * collection empty and the scenario fills it, as on the native target. The emitted Spring project test
 * (spring-mybatis/ListingRoutesSpringTest.java) runs with -Dspp.spring.verifyGeneratedProjects=true; the TypeScript
 * suite (listing-routes.test.ts) runs when SPP_TS_TEST_DATABASE_URL is set.
 */
public class InterfaceAliasTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final Path FIXTURE = Path.of("src/test/resources/interface-aliases").toAbsolutePath();

    private Path source(String datasource, String driver, String app) throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("listing.spp", "listing.spptest")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("listing.app"), app == null ? Files.readString(FIXTURE.resolve("listing.app")) : app);
        Files.writeString(source.resolve("listing.phy"), """
                domain listing;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; config table = "records"; }
                    backend listingDb { adapter localJdbc; at listingResource; repository records;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; }
                } }
                """.formatted(datasource, driver));
        return source;
    }

    private Path h2Source() throws Exception {
        return source("jdbc:h2:mem:listing;DB_CLOSE_DELAY=-1", "org.h2.Driver", null);
    }

    @Test public void nativeServesBothBlocksAndRunsTheSuite() throws Throwable {
        Path source = h2Source();
        assertEquals(2, runNativeSuite(source, source.resolve("listing.spptest")));
        Path yaml;
        try (var files = Files.walk(temporary.getRoot().toPath().resolve("native"))) {
            yaml = files.filter(file -> file.getFileName().toString().equals("listing.spp.yaml")).findFirst().orElseThrow();
        }
        var api = new com.fasterxml.jackson.databind.ObjectMapper(new com.fasterxml.jackson.dataformat.yaml.YAMLFactory())
                .readTree(Files.readString(yaml));
        assertEquals("preview", api.at("/paths/~1listing~1entries~1{id}/post/operationId").asText());
        assertEquals("preview_2", api.at("/paths/~1listing~1Groups~1{groupId}~1Entries~1{entryId}~1Preview/put/operationId").asText());
        assertEquals("Groups", api.at("/paths/~1listing~1Groups~1{groupId}~1Entries~1{entryId}~1Preview/put/tags/0").asText());
        assertFalse(api.at("/paths/~1listing~1ranges~1{group}/get").isMissingNode());
    }

    @Test public void springEmitsEveryBlockAndProjectsACollectionScenario() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = h2Source();
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        Path pkg = out.resolve("src/main/java/com/servpp/generated/listing");
        // The emitted Java is formatted; compare without whitespace.
        String preview = compact(Files.readString(pkg.resolve("PreviewController.java")));
        assertTrue(preview, preview.contains(compact("path = \"/listing/entries/{id}\")")));
        assertTrue(preview, preview.contains(compact("path = \"/listing/Groups/{groupId}/Entries/{entryId}/Preview\")")));
        assertTrue(preview, preview.contains("publicResponseEntity<?>preview_2("));
        assertTrue(preview, preview.contains(compact("withObject(\"/Group\").put(\"Reference\"")));
        assertTrue(preview, preview.contains(".getGroupCode()"));
        assertTrue(preview, preview.contains(".setGroupCode("));
        assertFalse(preview, preview.contains("valueToTree(result)"));
        assertFalse(preview, preview.contains("treeToValue("));
        assertEquals("one malformed-request handler per controller", 1, count(preview, "ProblemDetailmalformedRequest()"));
        String range = compact(Files.readString(pkg.resolve("ReadRangeController.java")));
        assertTrue(range, range.contains(compact("path = \"/listing/ranges/{group}\")")));
        assertTrue(range, range.contains("List<EntryView>") && range.contains("=newArrayList<>();"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = out.resolve("src/test/java/com/servpp/generated/listing/ListingRoutesSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/ListingRoutesSpringTest.java"), test);
            SpringTargetTest.verify(out);
        }
    }

    @Test public void typeScriptEmitsEveryBlockAndProjectsACollectionScenario() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source("jdbc:postgresql://localhost/listing", "org.postgresql.Driver", null);
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        String controller;
        try (var files = Files.walk(out.resolve("src"))) {
            controller = files.filter(file -> file.getFileName().toString().equals("controller.ts")).findFirst()
                    .map(file -> { try { return Files.readString(file); } catch (java.io.IOException e) { throw new RuntimeException(e); } })
                    .orElseThrow();
        }
        assertTrue(controller, controller.contains("@Post(\"/listing/entries/:id\")"));
        assertTrue(controller, controller.contains("@Put(\"/listing/Groups/:groupId/Entries/:entryId/Preview\")"));
        assertTrue(controller, controller.contains("async preview_2("));
        assertTrue(controller, controller.contains("@Get(\"/listing/ranges/:group\")"));
        assertTrue(controller, controller.contains("inputList(undefined,"));
        String api = Files.readString(out.resolve("openapi.json"));
        assertTrue(api, api.contains("\"/listing/Groups/{groupId}/Entries/{entryId}/Preview\""));
        assertTrue(api, api.contains("\"listing.preview_2\""));
        Files.copy(FIXTURE.resolve("listing-routes.test.ts"), out.resolve("listing-routes.test.ts"));
        ConcurrentSettleTsTargetTest.runPostgres(out, "listing", false);
    }

    /**
     * A second block that resolves to a route the scenario already has is refused, on every target (the diagnostic text
     * itself is asserted in InterfaceDeclarationsTest; here the compiler runs in a worker whose output is the console).
     */
    @Test public void aRepeatedRouteIsACompileError() throws Exception {
        String app = Files.readString(FIXTURE.resolve("listing.app")).replace(
                "path=\"Groups/{groupId}/Entries/{entryId}/Preview\", method=\"PUT\"", "path=\"entries/{entry}\", method=\"POST\"")
                .replace("item.groupCode=path.groupId, item.itemCode=path.entryId", "item.groupCode=path.entry");
        assertTrue(app, app.contains("path=\"entries/{entry}\""));
        Path source = source("jdbc:h2:mem:listing_dup;DB_CLOSE_DELAY=-1", "org.h2.Driver", app);
        for (String target : List.of("spring-mybatis", "ts-nest"))
            assertThrows(target, Exception.class, () -> Main.run(new String[]{"build", "--target", target,
                    "--source", source.toString(), "--environment", "testing",
                    "--out", temporary.getRoot().toPath().resolve("dup-" + target).toString()}));
        assertThrows(Exception.class, () -> Main.run(new String[]{"generate", "--source", source.toString(),
                "--output", temporary.getRoot().toPath().resolve("dup-native").toString(), "--environment", "testing"}));
        // The same two blocks with distinct routes compile.
        Main.run(new String[]{"generate", "--source", h2Source().toString(),
                "--output", temporary.getRoot().toPath().resolve("distinct-native").toString(), "--environment", "testing"});
    }

    private static String compact(String text) {
        return text.replaceAll("\\s+", "");
    }

    private static int count(String text, String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) count++;
        return count;
    }

    private int runNativeSuite(Path source, Path suite) throws Throwable {
        var output = temporary.getRoot().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "testing"});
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
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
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
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                }
                executed++;
            }
            assertNativeProjection(loader);
            return executed;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
    private static void assertNativeProjection(ClassLoader loader) throws Exception {
        var application = loader.loadClass("com.servpp.generated.ListingAppApplication");
        try (var app = (AutoCloseable) application.getConstructor().newInstance();
             var server = (AutoCloseable) application.getMethod("serve", java.net.InetSocketAddress.class)
                     .invoke(app, new java.net.InetSocketAddress("127.0.0.1", 0));
             var client = java.net.http.HttpClient.newHttpClient()) {
            int port = (int) server.getClass().getMethod("port").invoke(server);
            var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                            "http://127.0.0.1:" + port + "/listing/entries/g1?code=c1"))
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"entry\":{\"details\":null,\"order\":2}}"))
                    .build();
            var reply = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(reply.body(), 200, reply.statusCode());
            assertEquals("{\"record\":{\"code\":\"c1\"},\"reference\":\"g1\",\"sequence\":3}", reply.body());
        }
    }

}
