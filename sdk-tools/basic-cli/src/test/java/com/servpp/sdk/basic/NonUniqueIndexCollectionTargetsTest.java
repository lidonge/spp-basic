package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * An index (unique or not) over a path that passes through, or ends in, an array is refused in the semantic phase,
 * before any generation, with the same message on native, Spring and TypeScript: the failure is neither the late
 * native DDL error nor a target limit.
 */
public class NonUniqueIndexCollectionTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static final Path FIXTURE = Path.of("src/test/resources/datetime-nested").toAbsolutePath();

    private Path source(String indexPath, boolean unique) throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("crew.spp", "crew.app")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        String app = Files.readString(source.resolve("crew.app"));
        String declaration = "index byStarts(Roster.starts);";
        assertTrue(app, app.contains(declaration));
        Files.writeString(source.resolve("crew.app"), app.replace(declaration,
                declaration + " " + (unique ? "unique index" : "index") + " k(" + indexPath + ");"));
        Files.writeString(source.resolve("crew.phy"), """
                domain crew;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:crew;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend crewDb { adapter localJdbc; at crewResource; repository records;
                        config datasourceUrl = "jdbc:h2:mem:crew;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; }
                } }
                """);
        return source;
    }

    /**
     * Runs one target. A semantic failure surfaces as the compiler's generic "Check local compiler diagnostics" error
     * (the worker has refused the source before any generation); a target limit would be a CompilationException with
     * its own code, and a late DDL failure an IllegalStateException.
     */
    private void expectSemanticRefusal(Path source, String target) throws Exception {
        Path out = temporary.newFolder().toPath().resolve("out");
        String[] arguments = target.equals("native")
                ? new String[]{"generate", "--source", source.toString(), "--output", out.toString(), "--environment", "testing"}
                : new String[]{"build", "--target", target, "--source", source.toString(), "--out", out.toString(), "--environment", "testing"};
        Throwable failure = null;
        try {
            Main.run(arguments);
        } catch (Throwable thrown) {
            failure = thrown;
        }
        assertTrue(target + ": the build must fail", failure != null);
        assertTrue(target + ": " + failure, failure instanceof org.apache.maven.plugin.MojoExecutionException
                && String.valueOf(failure.getMessage()).contains("Check local compiler diagnostics"));
        assertFalse(target + ": nothing may be generated before the diagnostic", Files.exists(out.resolve("src")));
    }

    /** The semantic diagnostics of one source, as the check command reports them. */
    private List<String> diagnostics(Path source) throws Exception {
        var report = Main.run(new String[]{"check", "--source", source.toString(), "--format", "json", "--environment", "testing"});
        var messages = new ArrayList<String>();
        for (var d : (com.fasterxml.jackson.databind.JsonNode) report.get("diagnostics")) messages.add(d.path("message").asText());
        return messages;
    }

    @Test public void everyShapeIsRefusedBeforeGenerationWithOneMessageOnAllThreeTargets() throws Exception {
        String[][] shapes = {
                {"Roster.legs.code", "uses Roster.legs.code, which passes through the collection legs: %1$s over a to-many path is not defined; if Leg has its own table, declare the %2$s there."},
                {"Roster.legs", "uses Roster.legs, the collection legs: %1$s over a to-many path is not defined; if Leg has its own table, declare the %2$s there."},
                {"Roster.marks", "uses Roster.marks, the collection marks: %1$s over a to-many path is not defined."}};
        for (boolean unique : new boolean[]{false, true}) {
            String kind = unique ? "unique index" : "index";
            String head = unique ? "Unique index k on table ROSTERS " : "Index k on table ROSTERS ";
            for (String[] shape : shapes) {
                String expectedFixed = head + shape[1].formatted(unique ? "a unique index" : "an index", kind);
                Path source = source(shape[0], unique);
                var messages = diagnostics(source);
                assertEquals(shape[0] + " unique=" + unique + " -> " + messages, 1, messages.stream().filter(m -> m.equals(expectedFixed)).count());
                for (String target : List.of("native", "spring-mybatis", "ts-nest")) expectSemanticRefusal(source, target);
            }
        }
    }
}
