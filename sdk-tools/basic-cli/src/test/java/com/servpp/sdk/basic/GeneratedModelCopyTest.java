package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * D-NGR-NOGENERIC: participant and mapper copies are generated per model, no bean reflection on the read path; the
 * generated deep copy equals the former reflective one on random instances (golden test inside the generated project).
 */
public class GeneratedModelCopyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void copiesAreGeneratedAndEqualTheReflectiveCopy() throws Exception {
        // Properties named like the generated copy's parameters and locals (target, copies, out) must still compile.
        var from = Path.of("src/test/resources/demo-gaps").toAbsolutePath();
        var source = temporary.newFolder("src").toPath();
        for (String name : new String[]{"dg.app", "dg.spptest"}) Files.copy(from.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("model.spp"), Files.readString(from.resolve("model.spp"))
                .replace("Role Detail short detail { Kind kind;", "Role Detail short detail { Kind kind; Kind target; String copies; int out;"));
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString()});
        try (var walk = Files.walk(output.resolve("src/main/java"))) {
            for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file);
                assertFalse(file.toString(), text.contains("BeanUtils.copyProperties"));
                if (file.endsWith("SppParticipants.java")) {
                    String copy = text.substring(text.indexOf("private static Object copy("), text.indexOf("private static List<Object> copyList("));
                    assertFalse(copy, copy.contains("BeanWrapperImpl") || copy.contains("instantiateClass") || copy.contains("Array.newInstance"));
                    assertFalse(text, text.contains("type.cast("));
                }
            }
        }
        String cart = Files.readString(output.resolve("src/main/java/com/servpp/generated/dg/Cart.java"));
        assertTrue(cart, cart.contains("SppParticipants.Copyable") && cart.contains("public Object sppCopyInto(")
                && cart.contains("public Cart sppShallowCopy()"));
        String detail = Files.readString(output.resolve("src/main/java/com/servpp/generated/dg/Detail.java"));
        assertTrue(detail, detail.contains("sppOut.target = this.target;") && detail.contains("sppOut.copies = this.copies;")
                && detail.contains("sppOut.out = this.out;"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            // The fixture's scenario tests are native-only (they fail on the Spring target before this change): run the golden test.
            try (var walk = Files.walk(output.resolve("src/test/java"))) {
                for (Path file : walk.filter(path -> path.getFileName().toString().matches("Dg.*Test\\.java")).toList()) Files.delete(file);
            }
            var test = output.resolve("src/test/java/GeneratedCopyGoldenTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/GeneratedCopyGoldenTest.java"), test);
            SpringTargetTest.verify(output);
        }
    }
}
