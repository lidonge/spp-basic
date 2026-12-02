package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.repository.RepositoryPredicate.Condition;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class GeneratedAppRepositoryQueryTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void generatedLocalQueryExecutesAgainstTheDeclaredKeys() throws Exception {
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("records.spp"), """
                domain records;
                Role Entry short entry, rows { String groupCode; int sequence; String label; }
                Role Cursor short start { String groupCode; int sequence; }
                atomic query page(Cursor, Entry[]);
                Role Selection short selection { String[] groups; }
                atomic query membership(String[] groups, Entry[]);
                readonly Scenario serial readPage(Cursor, Entry[]) { page; }
                readonly Scenario serial readMembership(Selection, Entry[]) { membership(selection.groups, rows); }
                """);
        Files.writeString(input.resolve("records.app"), """
                domain records;
                tables roles {
                    table ENTRIES(Entry) { primarykey(Entry.groupCode, Entry.sequence); }
                }
                scope { local {
                    repository rows where (groupCode == start.groupCode and sequence > start.sequence)
                        first 2 using records page;
                    repository rows where (groupCode in groups) first 3 using records membership;
                } }
                """);
        String url = "jdbc:h2:mem:generated_predicate_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        Files.writeString(input.resolve("records.phy"), """
                domain records;
                phy { environment develop {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "%s";
                        config driverClassName = "org.h2.Driver";
                    }
                } }
                """.formatted(url));
        var output = temporary.getRoot().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", input.toString(), "--output", output.toString()});
        var classes = temporary.newFolder().toPath();
        var arguments = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));

        var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, getClass().getClassLoader())) {
            var raw = (Service) loader.loadClass("com.servpp.generated.records.service.SimplePage").getConstructor().newInstance();
            var cursorClass = loader.loadClass("com.servpp.generated.records.model.Cursor");
            var cursor = cursorClass.getConstructor().newInstance();
            cursorClass.getMethod("setGroupCode", String.class).invoke(cursor, "A");
            cursorClass.getMethod("setSequence", Integer.class).invoke(cursor, 1);
            var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, new ObjectMapper(), ignored -> null);
            var resources = output.resolve("src/main/resources/META-INF/spp");
            try (var catalog = Files.newInputStream(resources.resolve("app-ddl.properties"))) {
                runtime.loadAppDdlCatalog(catalog);
            }
            try (var physical = Files.newInputStream(resources.resolve("physical.properties"))) {
                runtime.loadPhysicalRuntimeCatalog(physical);
            }
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                statement.executeUpdate("insert into ENTRIES (groupCode, sequence, label) values "
                        + "('A', 4, 'fourth'), ('B', 2, 'other group'), ('A', 2, 'second'), ('A', 3, 'third')");
            }
            var plan = runtime.catalogGeneratedServices(List.of(raw)).repositoryQueryPlans().getFirst();
            assertEquals(2, plan.limit());
            assertEquals(List.of(Condition.EQ, Condition.GT), plan.keyPlans().stream().map(key -> key.condition()).toList());
            assertTrue(plan.appDdlColumnPushdown());
            var services = DefaultServiceContainer.getInstance();
            var generated = runtime.getGeneratedServiceRuntime();
            generated.register(services, raw);
            generated.register(services, service(loader, "ReadPage"));
            generated.register(services, service(loader, "Membership"));
            generated.register(services, service(loader, "ReadMembership"));

            var pageType = loader.loadClass("com.servpp.generated.records.model.ReadPageRequest");
            var request = pageType.getConstructor().newInstance();
            pageType.getMethod("setStart", cursorClass).invoke(request, cursor);
            pageType.getMethod("setRows", List.class).invoke(request, new ArrayList<>());
            runtime.executeGeneratedService("readPage", request);
            var rows = (List<?>) pageType.getMethod("getRows").invoke(request);
            assertEquals(2, rows.size());
            var label = rows.getFirst().getClass().getMethod("getLabel");
            assertEquals("second", label.invoke(rows.getFirst()));
            assertEquals("third", label.invoke(rows.getLast()));
            cursorClass.getMethod("setGroupCode", String.class).invoke(cursor, "  ");
            runtime.executeGeneratedService("readPage", request);
            assertTrue(rows.isEmpty());

            var selectionType = loader.loadClass("com.servpp.generated.records.model.Selection");
            var selection = selectionType.getConstructor().newInstance();
            selectionType.getMethod("setGroups", List.class).invoke(selection, List.of("B", "A"));
            var membershipType = loader.loadClass("com.servpp.generated.records.model.ReadMembershipRequest");
            var membership = membershipType.getConstructor().newInstance();
            membershipType.getMethod("setSelection", selectionType).invoke(membership, selection);
            membershipType.getMethod("setRows", List.class).invoke(membership, new ArrayList<>());
            runtime.executeGeneratedService("readMembership", membership);
            var matches = (List<?>) membershipType.getMethod("getRows").invoke(membership);
            assertEquals(3, matches.size());
            assertEquals("second", label.invoke(matches.getFirst()));
            assertEquals("fourth", label.invoke(matches.getLast()));
        }
    }

    private static Service service(ClassLoader loader, String name) throws ReflectiveOperationException {
        return (Service) loader.loadClass("com.servpp.generated.records.service.Simple" + name)
                .getConstructor().newInstance();
    }
}
