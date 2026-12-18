package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalResources;
import com.servpp.service.test.GeneratedApp;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class RoleWriteRevisionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void deleteUsesTheRevisionWrittenThroughTheRoleAndPreservesForeignKeyErrors() throws Exception {
        var output = temporary.getRoot().toPath().resolve("generated");
        var source = Path.of("src/test/resources/role-write-revision").toAbsolutePath();
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "testing"});
        var classes = temporary.newFolder().toPath();
        var arguments = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));

        var mapper = new ObjectMapper();
        var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:" + UUID.randomUUID(), null, null);
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        var urls = new URL[]{classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()};
        try (var loader = new URLClassLoader(urls, getClass().getClassLoader());
             var connection = dataSource.getConnection(); var sql = connection.createStatement()) {
            thread.setContextClassLoader(loader);
            var app = new GeneratedApp(LocalResources.forLocalTests(dataSource, mapper)).installOnlyApplication();
            // Install the physical constraint used by the deployment.
            sql.executeUpdate("alter table RESERVATIONS add foreign key (item_id) references ITEM_ROWS(id)");
            sql.executeUpdate("insert into ITEM_ROWS(id, quantity) values (1, 10), (2, 20)");
            sql.executeUpdate("insert into RESERVATIONS(id, item_id) values (1, 2)");
            var request = loader.loadClass("com.servpp.generated.items.model.ReplaceThenDeleteRequest");

            app.execute("items.replaceThenDelete", mapper.convertValue(
                    Map.of("command", Map.of("id", 1), "view", Map.of("id", 1)), request));
            try (var rows = sql.executeQuery("select id from ITEM_ROWS")) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
                assertFalse(rows.next());
            }

            var blocked = mapper.convertValue(Map.of("command", Map.of("id", 2), "view", Map.of("id", 2)), request);
            var failure = assertThrows(RuntimeException.class, () -> app.execute("items.replaceThenDelete", blocked));
            Throwable cause = failure;
            while (cause != null && !(cause instanceof SQLException)) cause = cause.getCause();
            assertTrue(failure.toString(), cause instanceof SQLException);
            assertEquals("23503", ((SQLException) cause).getSQLState());
            try (var rows = sql.executeQuery("select quantity, spp_version from ITEM_ROWS where id = 2")) {
                assertTrue(rows.next());
                assertEquals(20, rows.getInt(1));
                assertEquals(0, rows.getLong(2));
            }
        } finally {
            GeneratedApp.reset();
            thread.setContextClassLoader(previous);
        }
    }
}
