package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertTrue;

/** Date and text properties, enum attached comparisons and scalar array appends on the Spring and TypeScript targets. */
public class EmitGapsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path fixture() { return Path.of("src", "test", "resources", "emit-gaps").toAbsolutePath(); }

    @Test public void springEmitsDateTextMembersAndScalarAppends() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--out", output.toString(), "--package", "example.client"});
        String rules = Files.readString(output.resolve("src/main/java/example/client/gaps/BusinessRules.java"));
        for (String expected : List.of("SppDates.year(", "SppDates.dayOfYear(", "SppDates.yearEnd(", "SppText.length(",
                "SppText.isDigital(", "SppText.isAsciiDigits(", "SppCollections.insert("))
            assertTrue(expected + "\n" + rules, rules.contains(expected));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verifyProject(output);
    }

    @Test public void typeScriptEmitsEnumArrayPush() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", fixture().toString(), "--out", output.toString(),
                "--tests", fixture().toString()});
        String rules = Files.readString(output.resolve("src/rules.ts"));
        assertTrue(rules, rules.contains(".push("));
    }
}
