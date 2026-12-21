package com.servpp.generator;

import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * PHY environment inheritance: an environment declared once with {@code shared environment} is inherited by the
 * environments of several domains, which override single items explicitly. The generated physical.properties is the same
 * as for the repeated per-domain form.
 */
public class PhyEnvironmentInheritanceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String STORE_URL = "jdbc:h2:mem:inherited";
    /** The environment items every domain of the application repeats today. */
    private static String items(String url) {
        return "repository data { adapter jdbcObjectRepository; config default = true; config appDdlTables = true; "
                + "config datasourceUrl = \"" + url + "\"; config driverClassName = \"org.h2.Driver\"; config table = \"records\"; } "
                + "backend database { adapter localJdbc; repository data; "
                + "config datasourceUrl = \"" + url + "\"; config driverClassName = \"org.h2.Driver\"; } ";
    }
    private static final String ITEMS = items(STORE_URL);

    private Path root;
    private Path source;
    private void start(String... domains) throws Exception {
        root = temporary.newFolder().toPath();
        source = Files.createDirectory(root.resolve("source"));
        var deploy = new StringBuilder();
        for (String domain : domains) deploy.append("deploy ").append(domain).append("; ");
        for (int i = 0; i < domains.length; i++) {
            String d = domains[i];
            String entity = Character.toUpperCase(d.charAt(0)) + d.substring(1) + "Item";
            write(d + ".spp", "domain " + d + "; Role " + entity + " { String code; String title; } "
                    + "Scenario read" + entity + "(" + entity + ") { find" + entity + " by " + Character.toLowerCase(entity.charAt(0)) + entity.substring(1) + ".code = \"sample\"; }");
            write(d + ".app", "domain " + d + "; tables roles { table T_" + d.toUpperCase() + "(" + entity + ") { primarykey(" + entity + ".code); } } "
                    + "scope { local { repository(" + entity + ") using data find" + entity + "; } } "
                    + (i == 0 ? "application composed { environment develop { " + deploy
                    + "transactions { mode: LOCAL; resource: records; } } } " : ""));
        }
    }
    private void write(String name, String text) throws Exception { Files.writeString(source.resolve(name), text); }
    private void flat(String domain, String phyItems) throws Exception {
        write(domain + ".phy", "domain " + domain + "; phy { environment develop { " + phyItems + "} } ");
    }
    private void inherit(String domain, String clause, String own) throws Exception {
        write(domain + ".phy", "domain " + domain + "; phy { environment develop " + clause + " { " + own + "} } ");
    }

    /** physical.properties without the line naming the source files, which differs by the shared file. */
    private String generate() throws Exception {
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "example");
        String text = Files.readString(found());
        return Arrays.stream(text.split("\n")).filter(line -> !line.startsWith("physicalSourceFiles=")).collect(Collectors.joining("\n"));
    }
    private Path found() throws Exception {
        try (var walk = Files.walk(root)) {
            return walk.filter(path -> path.getFileName().toString().equals("physical.properties")).findFirst().orElseThrow();
        }
    }
    private String generationError() throws Exception {
        try { generate(); fail("accepted"); return null; }
        catch (org.apache.maven.plugin.MojoFailureException | org.apache.maven.plugin.MojoExecutionException failure) {
            return String.valueOf(failure.getMessage()) + (failure.getCause() == null ? "" : failure.getCause().getMessage());
        }
    }

    private String flatOutput(String... domains) throws Exception {
        start(domains);
        for (String domain : domains) flat(domain, ITEMS);
        return generate();
    }

    @Test public void inheritedEnvironmentGeneratesTheSameAsTheRepeatedForm() throws Exception {
        String expected = flatOutput("first", "second");
        assertTrue(expected, expected.contains("jdbc:h2:mem:inherited"));
        start("first", "second");
        write("app.phy", "domain first; phy { shared environment bank { " + ITEMS + "} }");
        inherit("first", "inherits bank", "");
        inherit("second", "inherits bank", "");
        assertEquals(expected, generate());
    }

    /** The shared environment may sort before or after the files that inherit it. */
    @Test public void sharedEnvironmentSortingBeforeTheInheritingFiles() throws Exception {
        String expected = flatOutput("first", "second");
        start("first", "second");
        write("0-shared.phy", "domain first; phy { shared environment bank { " + ITEMS + "} }");
        write("first.phy", "domain first; phy { environment develop inherits bank; }");
        write("second.phy", "domain second; phy { environment develop inherits bank; }");
        assertEquals(expected, generate());
    }

    @Test public void composedApplicationDeclaresTheQuantumAndStoreSettingsOnce() throws Exception {
        String expected = flatOutput("first", "second", "third");
        start("first", "second", "third");
        write("application.phy", "domain first; phy { shared environment bank { " + ITEMS + "} }");
        for (String domain : List.of("first", "second", "third")) write(domain + ".phy", "domain " + domain + "; phy { environment develop inherits bank; }");
        assertEquals(expected, generate());
    }

    @Test public void domainOverridesOneItemVisibly() throws Exception {
        String repository = "repository data { adapter jdbcObjectRepository; config default = true; config appDdlTables = true; "
                + "config datasourceUrl = \"" + STORE_URL + "\"; config driverClassName = \"org.h2.Driver\"; config table = \"own_records\"; } ";
        // Flat reference: the domain repeats everything, with its own repository table.
        start("first");
        flat("first", repository + ITEMS.substring(ITEMS.indexOf("backend database")));
        String expected = generate();
        assertTrue(expected, expected.contains("own_records") && !expected.contains("table=records"));

        start("first");
        write("app.phy", "domain first; phy { shared environment bank { " + ITEMS + "} }");
        write("first.phy", "domain first; phy { environment develop inherits bank { " + repository + "} }");
        assertEquals(expected, generate());
    }

    /** A block the environment names again is merged by inner key: only the restated inner items change. */
    @Test public void blockOverrideRestatesOnlyTheChangedInnerItems() throws Exception {
        start("first");
        flat("first", ITEMS.replace("config table = \"records\"", "config table = \"own_records\""));
        String expected = generate();
        assertTrue(expected, expected.contains("own_records") && !expected.contains("table=records"));
        start("first");
        write("app.phy", "domain first; phy { shared environment bank { " + ITEMS + "} }");
        write("first.phy", "domain first; phy { environment develop inherits bank { repository data { config table = \"own_records\"; } } }");
        assertEquals(expected, generate());
    }

    /** Parents contribute different inner items of one block; the same inner item in two parents is the conflict. */
    @Test public void parentsMayContributeDifferentInnerItemsOfOneBlock() throws Exception {
        String expected = flatOutput("first");
        start("first");
        write("app.phy", "domain first; phy { shared environment records { "
                + ITEMS.substring(0, ITEMS.indexOf("backend database")) + "} "
                + "shared environment engine { backend database { adapter localJdbc; repository data; } } "
                + "shared environment url { backend database { config datasourceUrl = \"" + STORE_URL + "\"; config driverClassName = \"org.h2.Driver\"; } } }");
        write("first.phy", "domain first; phy { environment develop inherits records, engine, url; }");
        assertEquals(expected, generate());
        write("app.phy", Files.readString(source.resolve("app.phy")).replace("shared environment url {",
                "shared environment url { backend database { adapter localJdbc; } "));
        assertNotNull(generationError()); // names backend database / adapter, engine and url in the compiler log
    }

    @Test public void ownItemsAreAddedToTheInheritedOnes() throws Exception {
        start("first");
        flat("first", ITEMS + "repository audit { adapter jdbcObjectRepository; config appDdlTables = true; config datasourceUrl = \"" + STORE_URL + "\"; config driverClassName = \"org.h2.Driver\"; config table = \"audit\"; } ");
        String expected = generate();
        start("first");
        write("app.phy", "domain first; phy { shared environment bank { " + ITEMS + "} }");
        write("first.phy", "domain first; phy { environment develop inherits bank { repository audit { adapter jdbcObjectRepository; config appDdlTables = true; config datasourceUrl = \"" + STORE_URL + "\"; config driverClassName = \"org.h2.Driver\"; config table = \"audit\"; } } }");
        assertEquals(expected, generate());
    }

    @Test public void sharedEnvironmentsMayInheritAndSeveralParentsCombine() throws Exception {
        String expected = flatOutput("first");
        start("first");
        write("app.phy", "domain first; phy { shared environment records { "
                + "repository data { adapter jdbcObjectRepository; config default = true; config appDdlTables = true; config datasourceUrl = \""
                + STORE_URL + "\"; config driverClassName = \"org.h2.Driver\"; config table = \"records\"; } } "
                + "shared environment backends { backend database { adapter localJdbc; repository data; config datasourceUrl = \""
                + STORE_URL + "\"; config driverClassName = \"org.h2.Driver\"; } } shared environment bank inherits records, backends { } }");
        write("first.phy", "domain first; phy { environment develop inherits bank; }");
        assertEquals(expected, generate());
    }

    @Test public void twoParentsDefiningTheSameKeyIsAnErrorNamingBoth() throws Exception {
        start("first");
        write("app.phy", "domain first; phy { shared environment bankA { " + ITEMS + "} shared environment bankB { " + items("jdbc:h2:mem:b") + "} }");
        write("first.phy", "domain first; phy { environment develop inherits bankA, bankB; }");
        String error = generationError();
        assertTrue(error, error.contains("backend database /") && error.contains("bankA") && error.contains("bankB"));
    }

    @Test public void theEnvironmentMayResolveAConflictByDeclaringTheItem() throws Exception {
        start("first");
        write("app.phy", "domain first; phy { shared environment bankA { " + ITEMS + "} shared environment bankB { " + items("jdbc:h2:mem:b") + "} }");
        write("first.phy", "domain first; phy { environment develop inherits bankA, bankB { " + items("jdbc:h2:mem:chosen") + "} }");
        String text = generate();
        assertTrue(text, text.contains("jdbc:h2:mem:chosen") && !text.contains("jdbc:h2:mem:b") && !text.contains("jdbc:h2:mem:inherited"));
    }

    @Test public void unknownParentDuplicateDeclarationAndCycleAreErrors() throws Exception {
        start("first");
        write("first.phy", "domain first; phy { environment develop inherits missing { " + ITEMS + "} }");
        String unknown = generationError(); assertTrue(unknown, unknown.contains("unknown shared environment missing"));

        start("first");
        write("app.phy", "domain first; phy { shared environment bank { " + ITEMS + "} }");
        write("other.phy", "domain first; phy { shared environment bank { " + ITEMS + "} }");
        write("first.phy", "domain first; phy { environment develop inherits bank; }");
        String duplicate = generationError();
        assertTrue(duplicate, duplicate.contains("Duplicate shared environment bank") && duplicate.contains("app.phy") && duplicate.contains("other.phy"));

        start("first");
        write("app.phy", "domain first; phy { shared environment a inherits b { } shared environment b inherits a { } }");
        write("first.phy", "domain first; phy { environment develop inherits a { " + ITEMS + "} }");
        String cycle = generationError(); assertTrue(cycle, cycle.contains("inheritance cycle"));
    }

    /** The adapter became optional in the grammar so that a block can be restated partially; a plain block still needs one. */
    @Test public void aBlockWithoutAdapterThatNothingCompletesIsStillAnError() throws Exception {
        start("first");
        flat("first", ITEMS + "repository audit { config table = \"audit\"; } ");
        assertNotNull(generationError()); // the missing adapter is a compile error (the validator may report an earlier one first)
    }

    @Test public void sharedEnvironmentIsNotAppliedWhereNothingInheritsIt() throws Exception {
        String expected = flatOutput("first");
        start("first");
        write("app.phy", "domain first; phy { shared environment unused { backend unused { adapter localJdbc; } } }");
        flat("first", ITEMS);
        assertEquals(expected, generate());
    }

    /** Audit gate P23 (A-573): two PHY resources of one key must not both be accepted silently. */

    @Test public void twoResourcesWithTheSameKeyInOneEnvironmentAreRejected() throws Exception {
        start("first");
        flat("first", ITEMS + ITEMS.substring(0, ITEMS.indexOf("backend database")));
        String error = generationError();
        assertTrue(error, error.contains("adapter data is declared multiple times"));
    }

    /** Audit gate P23: the same key in two parents is rejected for a resource key too, not only for the backend. */
    @Test public void twoParentsDefiningTheSameRepositoryKeyAreRejected() throws Exception {
        start("first");
        String repository = items("jdbc:h2:mem:b");
        write("app.phy", "domain first; phy { shared environment bankA { " + ITEMS.substring(0, ITEMS.indexOf("backend database"))
                + "} shared environment bankB { " + repository.substring(0, repository.indexOf("backend database")) + "} }");
        write("first.phy", "domain first; phy { environment develop inherits bankA, bankB { " + ITEMS.substring(ITEMS.indexOf("backend database")) + "} }");
        String error = generationError();
        assertTrue(error, error.contains("repository data") && error.contains("bankA") && error.contains("bankB"));
    }
}
