package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A-369: a[i] (integer position) next to a[cond] (filter) on the Spring Boot + MyBatis and TypeScript targets. */
public class PositionalIndexEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path fixture() { return Path.of("src", "test", "resources", "positional-index").toAbsolutePath(); }

    @Test public void springEmitsPositionHelpers() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--out", output.toString(), "--package", "example.client"});
        String rules = Files.readString(output.resolve("src/main/java/example/client/idx/BusinessRules.java"));
        for (String expected : List.of("SppCollections.at(", "SppCollections.atOf(", "SppCollections.count("))
            assertTrue(expected + "\n" + rules, rules.contains(expected));
        String helpers = Files.readString(output.resolve("src/main/java/example/client/SppCollections.java"));
        assertTrue(helpers.contains("SPP_ARRAY_RANGE"));
    }

    @Test public void typeScriptEmitsPositionHelpers() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", fixture().toString(), "--out", output.toString()});
        String rules = Files.readString(output.resolve("src/rules.ts"));
        for (String expected : List.of("collect.at(", "collect.atOf(", "collect.count("))
            assertTrue(expected + "\n" + rules, rules.contains(expected));
        assertTrue(Files.readString(output.resolve("src/collections.ts")).contains("SPP_ARRAY_RANGE"));
    }
}
