package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.JsonNode;
import com.servpp.lang.test.SppTestCompiler;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * The status of a business rejection the APP does not map (no {@code @rejectionStatus} entry, no {@code fallback}) is
 * 400 on native, Spring and TypeScript, for a code that matches no name rule (LIMIT_EXCEEDED). The name rules
 * (_NOT_FOUND 404, _ALREADY_EXISTS 409, INVALID_ 400) are unchanged; a declared status and the domain fallback win over
 * both (a declared status outside 4xx is kept by native and by the Spring APP route; the Spring derived routes and
 * TypeScript drop it and answer the default); an unreadable body is 400 MALFORMED_REQUEST. Fixture src/test/resources/rest-status: scenario open has no APP
 * route (Spring and TypeScript derive POST /rows), scenario place is an APP route (POST /limits/place). The Spring cells
 * run with -Dspp.spring.verifyGeneratedProjects=true (RestStatusSpringTest), the TypeScript cells when
 * SPP_TS_TEST_DATABASE_URL is set (rest-status.test.ts). The OpenAPI documents of Spring and TypeScript are checked
 * from the generated sources.
 */
public class RestStatusAlignTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final Path FIXTURE = Path.of("src/test/resources/rest-status").toAbsolutePath();
    private static final ObjectMapper JSON = new ObjectMapper();

    private Path source(String datasource, String driver, boolean fallback) throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("limits.spp", "limits.spptest")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        Files.copy(FIXTURE.resolve(fallback ? "limits-fallback.app" : "limits.app"), source.resolve("limits.app"));
        Files.writeString(source.resolve("limits.phy"), """
                domain limits;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; config table = "records"; }
                    backend limitsDb { adapter localJdbc; at limitsResource; repository records;
                        config datasourceUrl = "%1$s"; config driverClassName = "%2$s"; }
                } }
                """.formatted(datasource, driver));
        return source;
    }

    // ---- native -------------------------------------------------------------------------------------------------

    @Test public void declaredRestOperationInApiDomainIsReachable() throws Exception {
        Path source = source("jdbc:h2:mem:declaredApi;DB_CLOSE_DELAY=-1", "org.h2.Driver", false);
        for (String ext : List.of("spp", "app", "phy", "spptest")) {
            Path file = source.resolve("limits." + ext);
            Files.writeString(file, Files.readString(file).replace("domain limits;", "domain api;")
                    .replace("deploy limits;", "deploy api;").replace("path=\"place\"", "path=\"submit\""));
        }
        NativeHttpApp.run(temporary, source, "limits.spptest", "com.servpp.generated.LimitsAppApplication",
                (client, port, loader) -> {
                    var reply = post(client, port, "/api/submit", "{\"code\":\"r1\",\"mode\":\"ok\",\"divisor\":1}");
                    assertEquals("declared POST /api/submit " + reply.body(), 200, reply.statusCode());
                    assertEquals("projected row", "r1", JSON.readTree(reply.body()).path("code").asText());
                });
    }

    private void runNative(boolean fallback) throws Exception {
        Path source = source("jdbc:h2:mem:limits" + (fallback ? "f" : "d") + ";DB_CLOSE_DELAY=-1", "org.h2.Driver", fallback);
        Path output = temporary.getRoot().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        Path classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var generated = SppTestCompiler.compile("limits.spptest", Files.readString(source.resolve("limits.spptest")));
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
        Files.writeString(testJava, generated.javaSource());
        arguments.add(testJava.toString());
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            // The suite of the fixture runs first, as in the other native fixtures, so the runtime is initialised.
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var nativeTest = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var suite = testClass.getConstructor().newInstance();
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try { method.invoke(suite); } catch (java.lang.reflect.InvocationTargetException failure) { throw (Exception) failure.getCause(); }
            }
            var application = loader.loadClass("com.servpp.generated.LimitsAppApplication");
            try (var app = (AutoCloseable) application.getConstructor().newInstance();
                 var server = (AutoCloseable) application.getMethod("serve", java.net.InetSocketAddress.class)
                         .invoke(app, new java.net.InetSocketAddress("127.0.0.1", 0));
                 var client = java.net.http.HttpClient.newHttpClient()) {
                int port = (int) server.getClass().getMethod("port").invoke(server);
                // Declared REST route: native answers the status table (declared > fallback > 400), never a name rule.
                int other = fallback ? 410 : 400;
                String[][] declared = {{"limit", "" + other}, {"frozen", "403"}, {"missing", "" + other},
                        {"dup", "" + other}, {"invalid", "" + other}, {"hold", "503"}};
                int n = 0;
                for (String[] cell : declared) {
                    var reply = post(client, port, "/limits/place", "{\"code\":\"n" + n++ + "\",\"mode\":\"" + cell[0] + "\"}");
                    System.out.println("MATRIX|native|rest|" + cell[0] + "|" + reply.statusCode() + "|" + reply.body());
                    assertEquals(cell[0] + " " + reply.body(), Integer.parseInt(cell[1]), reply.statusCode());
                    assertTrue(reply.body(), reply.headers().firstValue("content-type").orElse("").startsWith("application/problem+json"));
                    assertEquals(reply.body(), Integer.parseInt(cell[1]), JSON.readTree(reply.body()).path("status").asInt());
                }
                var limit = post(client, port, "/limits/place", "{\"code\":\"z\",\"mode\":\"limit\"}");
                assertEquals(limit.body(), "LIMIT_EXCEEDED", JSON.readTree(limit.body()).path("code").asText());
                // The envelope route answers 400 {"error": code} whatever the table says.
                var envelope = post(client, port, "/api/limits.place", "{\"row\":{\"code\":\"e1\",\"mode\":\"limit\"}}");
                System.out.println("MATRIX|native|envelope|limit|" + envelope.statusCode() + "|" + envelope.body());
                assertEquals(envelope.body(), 400, envelope.statusCode());
                assertEquals(envelope.body(), "LIMIT_EXCEEDED", JSON.readTree(envelope.body()).path("error").asText());
                // An unreadable body is the caller's mistake.
                for (String path : List.of("/limits/place", "/api/limits.place")) {
                    var bad = post(client, port, path, "{\"mode\":");
                    System.out.println("MATRIX|native|" + path + "|bad-json|" + bad.statusCode() + "|" + bad.body());
                    assertEquals(bad.body(), 400, bad.statusCode());
                }
                // A failure that is not a business rejection stays a 500.
                var noKey = post(client, port, "/limits/place", "{\"mode\":\"plain\"}");
                System.out.println("MATRIX|native|rest|no-key|" + noKey.statusCode() + "|" + noKey.body());
                assertEquals(noKey.body(), NATIVE_NON_BUSINESS, noKey.statusCode());
                assertEquals(JSON.createObjectNode().put("error", "INTERNAL_ERROR"), JSON.readTree(noKey.body()));
                var arith = post(client, port, "/limits/place", "{\"code\":\"a1\",\"mode\":\"arith\",\"divisor\":0}");
                System.out.println("MATRIX|native|rest|arith|" + arith.statusCode() + "|" + arith.body());
                assertEquals(arith.body(), NATIVE_NON_BUSINESS, arith.statusCode());
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /** Measured on the base: a RuntimeException of the scenario (division by zero) is a 500 on native. */
    private static final int NATIVE_NON_BUSINESS = 500;

    private static java.net.http.HttpResponse<String> post(java.net.http.HttpClient client, int port, String path, String body)
            throws Exception {
        return client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(180)).header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test public void nativeAnswers400ForAnUnmappedRejectionOnTheRestRoute() throws Exception { runNative(false); }

    @Test public void nativeDomainFallbackAndDeclaredStatusWinOnTheRestRoute() throws Exception { runNative(true); }

    // ---- Spring -------------------------------------------------------------------------------------------------

    private void runSpring(boolean fallback) throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = source("jdbc:h2:mem:limits;DB_CLOSE_DELAY=-1", "org.h2.Driver", fallback);
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = out.resolve("src/test/java/com/servpp/generated/limits/RestStatusSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.writeString(test, Files.readString(Path.of("src/test/resources/spring-mybatis/RestStatusSpringTest.java"))
                    .replace("FALLBACK = 0", "FALLBACK = " + (fallback ? 410 : 0)));
            try {
                SpringTargetTest.verify(out);
            } finally {
                if (Files.exists(out.resolve("target/rest-status-matrix.txt")))
                    System.out.print(Files.readString(out.resolve("target/rest-status-matrix.txt")));
            }
        }
    }

    @Test public void springAnswers400ForAnUnmappedRejectionOnDerivedAndDeclaredRoutes() throws Exception { runSpring(false); }

    @Test public void springDocumentsAnUnmappedRejectionUnder400() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = source("jdbc:h2:mem:limits;DB_CLOSE_DELAY=-1", "org.h2.Driver", false);
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        assertOpenApiSpring(out);
    }

    @Test public void springDomainFallbackWinsOverTheNameRulesOnDerivedAndDeclaredRoutes() throws Exception { runSpring(true); }

    /** The generated controller documents LIMIT_EXCEEDED under 400 and no response is documented under 422. */
    private static void assertOpenApiSpring(Path out) throws Exception {
        var documented = new ArrayList<String>();
        try (var files = Files.walk(out.resolve("src/main/java"))) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String text = Files.readString(file);
                if (text.contains("responseCode = ")) documented.add(text);
            }
        }
        String all = String.join("\n", documented);
        assertFalse(all, documented.isEmpty());
        assertFalse("no response documented under 422", all.contains("responseCode = \"422\""));
        assertTrue(all, java.util.regex.Pattern.compile("responseCode = \"400\"[^;]*LIMIT_EXCEEDED", java.util.regex.Pattern.DOTALL).matcher(all).find());
    }

    // ---- TypeScript ---------------------------------------------------------------------------------------------

    private void runTs(boolean fallback) throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source("jdbc:postgresql://localhost/limits", "org.postgresql.Driver", fallback);
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        Files.writeString(out.resolve("rest-status.test.ts"), Files.readString(FIXTURE.resolve("rest-status.test.ts"))
                .replace("FALLBACK = 0", "FALLBACK = " + (fallback ? 410 : 0)));
        ConcurrentSettleTsTargetTest.runPostgres(out, "rest-status", false);
    }

    @Test public void typeScriptKeepsEachDomainsRejectionTable() throws Exception {
        Path source = source("jdbc:postgresql://localhost/limits", "org.postgresql.Driver", true);
        Path app = source.resolve("limits.app");
        String first = Files.readString(app).replace("deploy limits;", "deploy limits; deploy secondary;")
                .replace("expose open;", "");
        Files.writeString(app, first);
        Files.writeString(source.resolve("secondary.app"), first.replaceAll("application .*\n", "")
                .replace("domain limits;", "domain secondary;").replace("ROWS(", "OTHER_ROWS(")
                .replace("403", "422").replace("410", "418"));
        for (String ext : List.of("spp", "phy"))
            Files.writeString(source.resolve("secondary." + ext), Files.readString(source.resolve("limits." + ext))
                    .replace("domain limits;", "domain secondary;"));
        Path out = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        var paths = JSON.readTree(out.resolve("openapi.json").toFile()).path("paths");
        for (String domain : List.of("limits", "secondary")) {
            var responses = paths.path("/" + domain + "/place").path("post").path("responses");
            assertTrue(responses.toString(), responses.path(domain.equals("limits") ? "403" : "422")
                    .path("description").asText().contains("ACCOUNT_FROZEN"));
            assertTrue(responses.toString(), responses.path(domain.equals("limits") ? "410" : "418")
                    .path("description").asText().contains("LIMIT_EXCEEDED"));
        }
        Files.writeString(out.resolve("domains.test.ts"), """
                import { expect, test } from "vitest";
                import { createApp, databaseUrl, openDatabase } from "./src/bootstrap";
                test("domain-specific status and fallback", async () => {
                  const db = openDatabase(databaseUrl());
                  const app = await createApp(db);
                  try {
                    await app.listen(0, "127.0.0.1");
                    for (const [domain, frozen, limit] of [["limits", 403, 410], ["secondary", 422, 418]] as const) {
                      for (const mode of ["frozen", "limit"]) {
                        const reply = await fetch(await app.getUrl() + "/" + domain + "/place", {
                          method: "POST", headers: {"content-type": "application/json"},
                          body: JSON.stringify({code: "one", mode}),
                        });
                        expect(reply.status).toBe(mode === "frozen" ? frozen : limit);
                        expect((await reply.json()).code).toBe(mode === "frozen" ? "ACCOUNT_FROZEN" : "LIMIT_EXCEEDED");
                      }
                    }
                  } finally {
                    await app.close();
                    await db.destroy();
                  }
                });
                """);
        ConcurrentSettleTsTargetTest.runPostgres(out, "domains.test.ts", false);
    }

    @Test public void typeScriptDocumentsAnUnmappedRejectionUnder400() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source("jdbc:postgresql://localhost/limits", "org.postgresql.Driver", false);
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        JsonNode paths = JSON.readTree(out.resolve("openapi.json").toFile()).path("paths");
        String all = paths.toString();
        assertFalse(all, all.contains("\"422\""));
        for (String path : List.of("/rows", "/limits/place"))
            assertTrue(all, paths.path(path).path("post").path("responses").path("400").path("description").asText().contains("LIMIT_EXCEEDED"));
    }

    @Test public void typeScriptAnswers400ForAnUnmappedRejectionOnDerivedAndDeclaredRoutes() throws Exception { runTs(false); }

    @Test public void typeScriptDomainFallbackWinsOverTheNameRules() throws Exception { runTs(true); }
}
