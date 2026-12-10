package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Golden emit of set membership and array chains on the Spring Boot + MyBatis and TypeScript targets. */
public class CollectionOperatorsEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path fixture() { return Path.of("src", "test", "resources", "collection-operators").toAbsolutePath(); }

    @Test public void springEmitsOneLoopHelpersAndEqualityChains() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--out", output.toString(), "--package", "example.client"});
        String rules = Files.readString(output.resolve("src/main/java/example/client/ops/BusinessRules.java"));
        for (String expected : List.of("SppCollections.sum(", "SppCollections.max(", "SppCollections.count(", "SppCollections.exists(",
                "SppCollections.first(", "SppCollections.last(", "SppCollections.sum(lines, null,"))
            assertTrue(expected + "\n" + rules, rules.contains(expected));
        assertFalse(rules.contains(".stream()"));
        assertTrue(rules.contains("=="));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verifyProject(output);
    }

    @Test public void typeScriptEmitsCollectionHelperCallsAndEqualityChains() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", fixture().toString(), "--out", output.toString(),
                "--tests", fixture().toString()});
        String rules = Files.readString(output.resolve("src/rules.ts"));
        for (String expected : List.of("collect.sum(", "collect.max(", "collect.count(", "collect.exists(", "collect.first(", "collect.last("))
            assertTrue(expected + "\n" + rules, rules.contains(expected));
        assertFalse(rules.contains("reduce("));
        assertTrue(Files.exists(output.resolve("src/collections.ts")));
    }
}
