package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

public class UnitInsertUowSpringTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void anInsertOnlyStoreInjectsItsVariantIntoTheUnit() throws Exception {
        assertStoreDependency(build("unit-insert-uow"), "InsertCounterUnit", "CounterStoreWithProviderOverrides", "counterStore");
    }

    @Test public void aCachedInsertOnlyStoreInjectsItsVariantIntoTheUnit() throws Exception {
        assertStoreDependency(build("cache-testoverride-unit"), "InsertCounterUnit", "CounterStoreWithProviderOverrides", "counterStore");
    }

    @Test public void anInsertUnitKeepsTheProductionTypeWhenTheStoreHasNoVariant() throws Exception {
        Path output = build("cache-testoverride-single");
        assertFalse(Files.exists(testSource(output, "EventStoreWithProviderOverrides")));
        assertStoreDependency(output, "InsertEventUnit", "EventStore", "eventStore");
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verifyProject(output);
    }

    @Test public void aUnitInsertCanBeReadBackByKey() throws Exception {
        verify("unit-insert-uow");
    }

    @Test public void aCachedUnitInsertCanBeReadBackByKey() throws Exception {
        verify("cache-testoverride-unit");
    }

    private Path build(String fixture) throws Exception {
        Path source = Path.of("src/test/resources", fixture).toAbsolutePath();
        Path output = temporary.getRoot().toPath().resolve(fixture);
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        return output;
    }

    private void verify(String fixture) throws Exception {
        assumeTrue(Boolean.getBoolean("spp.spring.verifyGeneratedProjects"));
        SpringTargetTest.verifyProject(build(fixture));
    }

    private static Path testSource(Path output, String name) {
        return output.resolve("src/test/java/com/servpp/generated/tally/" + name + ".java");
    }

    private static void assertStoreDependency(Path output, String unit, String type, String field) throws Exception {
        String source = Files.readString(testSource(output, unit));
        assertTrue(source, source.contains("private final " + type + " " + field + ";"));
        Pattern constructor = Pattern.compile("public " + unit + "\\s*\\([^)]*\\b" + type + "\\s+" + field + "\\b[^)]*\\)");
        assertTrue(source, constructor.matcher(source).find());
    }
}
