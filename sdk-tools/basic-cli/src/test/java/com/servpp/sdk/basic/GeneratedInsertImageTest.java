package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalResources;
import com.servpp.service.test.GeneratedApp;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

public class GeneratedInsertImageTest {
    private static final Path SOURCE = Path.of("src/test/resources/insert-image").toAbsolutePath();
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void springRetainsTheInsertedRowAndItsRevision() throws Exception {
        var project = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", SOURCE.toString(),
                "--tests", SOURCE.toString(), "--out", project.toString(), "--environment", "testing"});
        var mapper = Files.readString(project.resolve("src/main/resources/mappers/EntryMapper.xml"));
        assertTrue(mapper, mapper.contains("useGeneratedKeys=\"true\""));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = project.resolve("src/test/java/com/servpp/generated/InsertImageSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(SOURCE.resolve("InsertImageSpringTest.java.txt"), test);
            SpringTargetTest.verifyProject(project);
        }
    }

    @Test public void nativeReusesTheInsertedCompositeKey() throws Exception {
        var project = temporary.getRoot().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", SOURCE.toString(), "--output", project.toString(),
                "--environment", "testing"});
        var classes = temporary.newFolder().toPath();
        var arguments = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(project.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));

        var source = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:" + UUID.randomUUID(), null, null);
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        var urls = new URL[]{classes.toUri().toURL(), project.resolve("src/main/resources").toUri().toURL()};
        try (var loader = new URLClassLoader(urls, getClass().getClassLoader());
             var connection = source.getConnection(); var sql = connection.createStatement()) {
            thread.setContextClassLoader(loader);
            var mapper = new ObjectMapper();
            var app = new GeneratedApp(LocalResources.forLocalTests(source, mapper)).installOnlyApplication();
            sql.execute("SET QUERY_STATISTICS TRUE");
            var request = loader.loadClass("com.servpp.generated.entries.model.StoreAndReadRequest");
            var input = mapper.convertValue(Map.of("entry", Map.of("id", "A", "step", 7, "amount", "12.34")), request);
            app.execute("entries.storeAndRead", input);
            assertEquals("12.34", mapper.valueToTree(input).at("/entry/amount").asText());
            try (var stats = sql.executeQuery("""
                    SELECT COALESCE(SUM(EXECUTION_COUNT), 0) FROM INFORMATION_SCHEMA.QUERY_STATISTICS
                    WHERE UPPER(SQL_STATEMENT) LIKE 'SELECT%FROM ENTRIES%WHERE%'
                    """)) {
                assertTrue(stats.next());
                assertEquals(0, stats.getLong(1));
            }
        } finally {
            GeneratedApp.reset();
            thread.setContextClassLoader(previous);
        }
    }
}
