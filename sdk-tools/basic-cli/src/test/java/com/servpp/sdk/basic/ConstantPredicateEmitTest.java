package com.servpp.sdk.basic;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A named constant in an APP repository predicate (groupCode == HOME, returned == NOT_RETURNED) is emitted by the TS and Spring targets as a bound value, as native does. */
public class ConstantPredicateEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /** The native fixture plus a boolean column compared with a boolean constant. */
    private Path source() throws IOException {
        Path from = Path.of("src", "test", "resources", "demo-gaps-repo").toAbsolutePath();
        Path source = temporary.newFolder("src").toPath();
        for (String name : new String[]{"dgr.app", "dgr.phy", "model.spp"}) Files.copy(from.resolve(name), source.resolve(name));
        String model = Files.readString(source.resolve("model.spp"))
                .replace("const int FIRST = 2;", "const int FIRST = 2;\nconst boolean NOT_RETURNED = false;")
                .replace("String memo; }", "String memo; boolean returned; }")
                .replace("int sequence; }\ntake", "int sequence; boolean returned; }\ntake");
        Files.writeString(source.resolve("model.spp"), model);
        Files.writeString(source.resolve("dgr.app"), Files.readString(source.resolve("dgr.app"))
                .replace("index byGroup(Entry.groupCode, Entry.sequence);",
                        "index byGroup(Entry.groupCode, Entry.sequence);\n        index byOpen(Entry.groupCode, Entry.returned);")
                .replace("    listHome;", "    repository rows where (groupCode == HOME and returned == NOT_RETURNED) homeOpen;\n    listHome;")
                .replace("addEntry;", "listHomeOpen; addEntry;"));
        Files.writeString(source.resolve("model.spp"), Files.readString(source.resolve("model.spp"))
                .replace("atomic query homeFrom(Lookup, Row[]);", "atomic query homeFrom(Lookup, Row[]);\natomic query homeOpen(Lookup, Row[]);")
                .replace("Contract Stamp", "readonly Scenario listHomeOpen(Lookup, Row[]) { homeOpen; }\nContract Stamp"));
        return source;
    }

    private static String all(Path root) throws IOException {
        try (var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).filter(file -> !file.toString().contains("node_modules"))
                    .map(file -> { try { return Files.readString(file); } catch (IOException | RuntimeException e) { return ""; } })
                    .collect(Collectors.joining("\n"));
        }
    }

    @Test public void tsBindsTheConstantsAsValues() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--environment", "testing", "--source", source().toString(),
                "--out", out.toString()});
        String text = all(out.resolve("src"));
        assertTrue(text, text.contains("const $value0 = \"H\";"));
        assertTrue(text, text.contains("const $value1 = decimal(\"2\");"));
        assertTrue(text, text.contains("const $value1 = false;"));
        assertTrue(text, text.contains(".where((eb) => eb(\"RETURNED\", '=', $key1))"));
        assertFalse(text, text.contains("false ?? null"));
    }

    @Test public void springBindsTheConstantsAsParameters() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--environment", "testing", "--source", source().toString(),
                "--out", out.toString(), "--package", "example.client", "--group-id", "example.group"});
        String text = all(out.resolve("src/main"));
        assertTrue(text, text.contains("var queryKey0 = \"H\";"));
        assertTrue(text, text.contains("var queryKey1 = false;"));
        assertTrue(text, text.contains("var queryKey1 = 2;"));
        assertTrue(text, text.contains("r.\"RETURNED\" = #{value1}"));
        assertFalse(text, text.contains("NOT_RETURNED"));
    }
}
