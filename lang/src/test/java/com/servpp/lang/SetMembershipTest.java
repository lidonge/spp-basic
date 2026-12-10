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
            Role T { int n; String s; char c; boolean ok; Phase phase; BigDecimal(12,2) amount; String[] names; }
            """;

    private static java.util.List<String> body(String statements) throws Exception {
        return errors(TYPES + "atomic calculate c(T) { " + statements + " }");
    }

    @Test public void acceptsEnumStringNumberCharAndNamedConstantSets() throws Exception {
        for (String s : java.util.List.of(
                "T.ok = T.phase in {Phase.OPEN, Phase.SAVED};", "T.ok = T.phase not in {Phase.OPEN};", "T.ok = T.n in {1, 2, 3};",
                "T.ok = T.n in {LOW, 5};", "T.ok = T.s in {\"a\", \"b\", KIND};", "T.ok = T.s not in {\"a\"};",
                "T.ok = T.amount in {0.5, 1};", "T.ok = T.c in {'a', 'b'};",
                "if (T.phase in {Phase.OPEN, Phase.FAILED} && T.n > 0) { T.n = 1; }", "T.ok = !(T.n in {1, 2});",
                "T.ok = T.s in T.names;", "T.ok = T.s not in T.names;", "T.ok = T.s not in \"abc\";")) {
            assertEquals(s, java.util.List.of(), body(s));
        }
    }

    @Test public void rejectsMixedElementTypesAndNonConstants() throws Exception {
        var mixed = body("T.ok = T.s in {\"a\", 1};");
        assertTrue(mixed.toString(), mixed.stream().anyMatch(e -> e.contains("Set elements must all have the type of the left side")));
        var mixedNumber = body("T.ok = T.n in {1, \"x\"};");
        assertTrue(mixedNumber.toString(), mixedNumber.stream().anyMatch(e -> e.contains("Set elements must all have the type")));
        var variable = body("T.ok = T.n in {1, T.n};");
        assertTrue(variable.toString(), variable.stream().anyMatch(e -> e.contains("must be a constant")));
        var enumeration = body("T.ok = T.phase in {Phase.OPEN, \"NOPE\"};");
        assertTrue(enumeration.toString(), !enumeration.isEmpty());
        var array = body("T.ok = T.names in {\"a\"};");
        assertTrue(array.toString(), array.stream().anyMatch(e -> e.contains("scalar")));
    }
}
