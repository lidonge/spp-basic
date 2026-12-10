package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A-371: Scenario s = calc; generates exactly the code of the explicit wrapper scenario, on both targets. */
public class ScenarioAliasEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String TYPES = """
            domain alias;
            Role Row short row { int n; }
            Role Page { int out; }
            atomic calculate tally(Page, Row[]) { page.out = rows.n.sum; }
            """;
    private static final String APP = """
            domain alias;
            application aliasApp { environment develop { deploy alias; } }
            scope { local { tally; go; } }
            """;

    private Path source(String name, String scenario) throws Exception {
        Path dir = temporary.newFolder(name).toPath();
        Files.writeString(dir.resolve("alias.spp"), TYPES + scenario);
        Files.writeString(dir.resolve("alias.app"), APP);
        return dir;
    }

    private static String tree(Path root) throws Exception {
        try (Stream<Path> files = Files.walk(root)) {
            var out = new StringBuilder();
            for (Path file : files.filter(Files::isRegularFile).sorted().toList())
                out.append("== ").append(root.relativize(file)).append('\n').append(Files.readString(file)).append('\n');
            return out.toString();
        }
    }

    private void same(String target) throws Exception {
        Path explicit = source("explicit-" + target, "Scenario go(Page, Row[]) {\n    tally;\n}\n");
        Path alias = source("alias-" + target, "Scenario go = tally;\n");
        Path first = temporary.getRoot().toPath().resolve("out-explicit-" + target);
        Path second = temporary.getRoot().toPath().resolve("out-alias-" + target);
        for (var run : List.of(List.of(explicit, first), List.of(alias, second)))
            Main.run(new String[]{"build", "--target", target, "--source", run.get(0).toString(), "--out", run.get(1).toString(),
                    "--package", "example.client"});
        String expected = tree(first);
        assertTrue(expected.contains("go"));
        assertEquals(expected, tree(second));
    }

    @Test public void springAliasGeneratesTheWrapperCode() throws Exception { same("spring-mybatis"); }

    @Test public void typeScriptAliasGeneratesTheWrapperCode() throws Exception { same("ts-nest"); }
}
