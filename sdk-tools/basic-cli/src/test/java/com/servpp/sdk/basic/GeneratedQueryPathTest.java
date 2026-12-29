package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.sdk.CompilationException;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.ExampleServiceBarrier;
import com.servpp.service.runtime.LocalResources;
import com.servpp.service.test.GeneratedApp;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** read an indexed performer through a stored role and an owner reference. */
public class GeneratedQueryPathTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final Path SOURCE = Path.of("src/test/resources/query-paths");
    private final ObjectMapper mapper = new ObjectMapper();

    private Object request(String name, String email) throws Exception {
        var type = Thread.currentThread().getContextClassLoader()
                .loadClass("com.servpp.generated.directory.model." + name + "Request");
        return mapper.convertValue(Map.of("search", Map.of("email", email),
                name.equals("Locate") ? "member" : "ticket", Map.of()), type);
    }

    private void race(GeneratedApp app, Statement other, String service, String gateName, String change) throws Exception {
        var input = request(service, "a@test");
        try (var worker = Executors.newSingleThreadExecutor();
             var gate = ExampleServiceBarrier.gate("directory." + gateName)) {
            var result = worker.submit(() -> app.execute("directory." + Character.toLowerCase(service.charAt(0))
                    + service.substring(1), input));
            assertTrue(gate.awaitReached(10_000));
            assertEquals(1, other.executeUpdate("update TICKETS set " + change + ", spp_version=spp_version+1 where number='T'"));
            gate.release();
            result.get(15, TimeUnit.SECONDS);
        }
    }

    @Test public void nativeReloadsThePredicateAfterConflictingUpdatesAndDeletes() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", SOURCE.toString(), "--environment", "testing", "--output", out.toString()});
        String ddl = Files.readString(out.resolve("openapi/sql/directory/ddl.sql"));
        assertTrue(ddl, ddl.contains("create index \"IDX_TICKETS_BYASSIGNEE\""));
        assertTrue(ddl, ddl.contains("create unique index \"IDX_PEOPLE_BYCONTACT\""));
        var classes = temporary.newFolder().toPath();
        var args = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(out.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(args::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)));
        var previous = Thread.currentThread().getContextClassLoader();
        var ds = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:" + UUID.randomUUID(), null, null);
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL(), out.resolve("src/main/resources").toUri().toURL()}, getClass().getClassLoader());
             var connection = ds.getConnection(); var sql = connection.createStatement()) {
            Thread.currentThread().setContextClassLoader(loader);
            var app = new GeneratedApp(LocalResources.forLocalTests(ds, mapper)).installOnlyApplication();
            sql.executeUpdate("insert into PEOPLE(code,email) values ('A','a@test'),('B','b@test')");
            sql.executeUpdate("insert into MEMBERS(code,active) values ('A',true),('B',false)");
            sql.executeUpdate("insert into TICKETS(number,owner_code,visits) values ('T','A',4)");
            var lookup = request("Locate", "a@test");
            app.execute("directory.locate", lookup);
            var member = mapper.valueToTree(lookup).path("member");
            assertEquals("A", member.path("code").asText());
            assertEquals("a@test", member.path("email").asText());
            app.execute("directory.visit", request("Visit", "a@test"));
            assertTicket(sql, "A", 5, 1);

            // The optimistic-step rule must replay the read and calculation against 40, exactly once.
            race(app, sql, "Visit", "countVisit", "visits=40");
            assertTicket(sql, "A", 41, 3);
            // A retry of a stale delete must no longer match the previous owner's email.
            race(app, sql, "RemoveTicket", "deleteTicket", "owner_code='B'");
            assertTicket(sql, "B", 41, 4);
            app.execute("directory.removeTicket", request("RemoveTicket", "b@test"));
            try (var rows = sql.executeQuery("select number from TICKETS")) { assertFalse(rows.next()); }
        } finally {
            GeneratedApp.reset();
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private static void assertTicket(Statement sql, String owner, long visits, long version) throws Exception {
        try (var rows = sql.executeQuery("select owner_code, visits, spp_version from TICKETS where number='T'")) {
            assertTrue(rows.next());
            assertEquals(owner, rows.getString(1));
            assertEquals(visits, rows.getLong(2));
            assertEquals(version, rows.getLong(3));
        }
    }

    @Test public void springKeepsTheResultMapAndNestJoinsThePath() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", SOURCE.toString(),
                "--environment", "testing", "--out", out.toString()});
        String xml = Files.readString(out.resolve("src/main/resources/mappers/TicketMapper.xml"));
        assertTrue(xml, xml.contains("EXISTS (SELECT 1 FROM \"MEMBERS\" q1"));
        assertTrue(xml, xml.contains("q2.\"EMAIL\" = #{value0}"));
        assertTrue(xml, xml.contains("resultMap=\"row\""));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            var test = out.resolve("src/test/java/com/servpp/generated/directory/QueryPathSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/QueryPathSpringTest.java"), test);
            SpringTargetTest.verify(out);
        }
        Path nest = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", SOURCE.toString(),
                "--environment", "testing", "--out", nest.toString()});
        String queries = Files.readString(nest.resolve("src/queries.ts"));
        assertTrue(queries, queries.contains("eb.exists(eb.selectFrom(\"MEMBERS as q1\")")
                && queries.contains("eb1.exists(eb1.selectFrom(\"PEOPLE as q2\")"));
    }
}
