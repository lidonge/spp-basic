package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** x in {A, B, C} and x not in {...}: constant-set membership, desugared to an equality chain. */
public class SetMembershipTest {
    private static java.util.List<String> errors(String source) throws Exception {
        Path file = Files.createTempFile("spp-set", ".spp");
        Files.writeString(file, source);
        var all = new java.util.ArrayList<String>();
        try {
            SppProject project = new SppProject();
            new SppCompiler(file.toFile(), project).compile();
            SppDomain domain = project.getSppDomainMap().get("sets");
            domain.dealEntityToRoleMaps();
            all.addAll(DomainDeploymentValidator.validate(project));
            all.addAll(domain.validateAppDeclarations());
        } catch (RuntimeException e) { all.add(String.valueOf(e.getMessage())); }
        return all;
    }

    private static final String TYPES = """
            domain sets;
            const int LOW = 1;
            const String KIND = "k";
            Enum Phase { OPEN, SAVED, FAILED:"F1" }
            Role T { int n; String s; String c; boolean ok; Phase phase; decimal(12,2) amount; String[] names; }
            """;

    private static java.util.List<String> body(String statements) throws Exception {
        return errors(TYPES + "atomic calculate c(T) { " + statements + " }");
    }

    @Test public void acceptsEnumStringNumberCharAndNamedConstantSets() throws Exception {
        for (String s : java.util.List.of(
                "t.ok = t.phase in {Phase.OPEN, Phase.SAVED};", "t.ok = t.phase not in {Phase.OPEN};", "t.ok = t.n in {1, 2, 3};",
                "t.ok = t.n in {LOW, 5};", "t.ok = t.s in {\"a\", \"b\", KIND};", "t.ok = t.s not in {\"a\"};",
                "t.ok = t.amount in {0.5, 1};",
                "if (t.phase in {Phase.OPEN, Phase.FAILED} && t.n > 0) { t.n = 1; }", "t.ok = !(t.n in {1, 2});",
                "t.ok = t.s in t.names;", "t.ok = t.s not in t.names;", "t.ok = t.s not in \"abc\";")) {
            assertEquals(s, java.util.List.of(), body(s));
        }
    }

    @Test public void rejectsMixedElementTypesAndNonConstants() throws Exception {
        var mixed = body("t.ok = t.s in {\"a\", 1};");
        assertTrue(mixed.toString(), mixed.stream().anyMatch(e -> e.contains("Set elements must all have the type of the left side")));
        var mixedNumber = body("t.ok = t.n in {1, \"x\"};");
        assertTrue(mixedNumber.toString(), mixedNumber.stream().anyMatch(e -> e.contains("Set elements must all have the type")));
        var variable = body("t.ok = t.n in {1, t.n};");
        assertTrue(variable.toString(), variable.stream().anyMatch(e -> e.contains("must be a constant")));
        var enumeration = body("t.ok = t.phase in {Phase.OPEN, \"NOPE\"};");
        assertTrue(enumeration.toString(), !enumeration.isEmpty());
        var array = body("t.ok = t.names in {\"a\"};");
        assertTrue(array.toString(), array.stream().anyMatch(e -> e.contains("scalar")));
    }
}
