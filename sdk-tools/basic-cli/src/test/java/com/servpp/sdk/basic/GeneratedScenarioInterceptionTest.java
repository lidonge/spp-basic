package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.GeneratedServiceEntry;
import com.servpp.service.test.SppTestApp;
import example.interception.ReceiptService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.tools.ToolProvider;

import static org.junit.Assert.*;

public class GeneratedScenarioInterceptionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final Path source = Path.of("src/test/resources/scenario-interception").toAbsolutePath();

    @Test public void springExecutesTheScenarioTechnicalContract() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("spring");
        Main.run(build("spring-mybatis", output));
        Path main = output.resolve("src/main/java/example/interception");
        Files.copy(Path.of("src/test/java/example/interception/ReceiptService.java"), main.resolve("ReceiptService.java"));
        Path tests = output.resolve("src/test/java/example/interception");
        Files.createDirectories(tests);
        Files.copy(source.resolve("SpringReceiptTest.java"), tests.resolve("SpringReceiptTest.java"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(output);
    }

    @Test public void nativeExecutesTheSameScenarioTechnicalContract() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--package", "example.interception", "--environment", "develop"});
        Path classes = temporary.newFolder("classes").toPath();
        var javac = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Path::toString).sorted().forEach(javac::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        int exit = ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, javac.toArray(String[]::new));
        assertEquals(diagnostics.toString(), 0, exit);

        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL(),
                output.resolve("src/main/resources").toUri().toURL()}, getClass().getClassLoader())) {
            thread.setContextClassLoader(loader);
            try (var app = SppTestApp.start("receipts", "receiptApp", null)) {
                var request = loader.loadClass("example.interception.receipts.model.ReceiveRequest");
                var service = app.application.services().get("receipts.receive");
                ReceiptService.verify((reference, units) -> {
                    Object input = app.mapper.convertValue(Map.of("item", Map.of("code", reference),
                            "delivery", Map.of("reference", reference, "units", units)), request);
                    Object result = GeneratedServiceEntry.executeLocal(service, input);
                    return new ReceiptService.Reply(result, BusinessChecks.scenarioResult().code());
                }, () -> countRows(app.jdbcUrl), () -> dropItems(app.jdbcUrl));
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static int countRows(String url) {
        try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement();
             var rows = statement.executeQuery("select count(*) from \"ITEMS\"")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        } catch (SQLException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void dropItems(String url) {
        try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
            statement.execute("drop table \"ITEMS\"");
        } catch (SQLException failure) {
            throw new AssertionError(failure);
        }
    }

    @Test public void typescriptDiagnosesPendingScenarioHooks() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("nest");
        var failure = assertThrows(CompilationException.class, () -> Main.run(build("ts-nest", output)));
        assertTrue(failure.getMessage(), failure.getMessage().contains(
                "technical service receipt (before) on receive (custom scenario interception is pending)"));
    }

    private String[] build(String target, Path output) {
        return new String[]{"build", "--target", target, "--source", source.toString(),
                "--out", output.toString(), "--package", "example.interception", "--environment", "develop"};
    }
}
