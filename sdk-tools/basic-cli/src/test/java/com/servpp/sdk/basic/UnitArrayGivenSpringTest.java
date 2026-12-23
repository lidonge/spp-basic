package com.servpp.sdk.basic;

import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The unit-test array given on spring-mybatis (suite resources/unit-array). */
public class UnitArrayGivenSpringTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path build(String fixture, String suite) throws Exception {
        Path resources = Path.of("src", "test", "resources", fixture).toAbsolutePath();
        Path source = temporary.newFolder(suite.replace(".spptest", "")).toPath();
        try (var files = Files.list(resources)) {
            for (Path file : files.filter(path -> !path.toString().endsWith(".spptest")).toList())
                Files.copy(file, source.resolve(file.getFileName()));
        }
        Files.copy(resources.resolve(suite), source.resolve(suite));
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "testing", "--out", out.toString()});
        return out;
    }

    private void verify(Path out, String label) throws Exception {
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        SpringTargetTest.verify(out);
        Files.readString(out.resolve("verify.log")).lines()
                .filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                .forEach(line -> System.out.println("[" + label + " spring-mybatis] " + line));
    }

    @Test public void aGivenArrayReachesTheServiceOnSpring() throws Exception {
        Path out = build("unit-array", "array.spptest");
        boolean emitted;
        try (var files = Files.walk(out.resolve("src/test/java"))) {
            emitted = files.filter(path -> path.toString().endsWith("Test.java")).anyMatch(path -> {
                try { return Files.readString(path).contains(".add(json.readValue("); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
        }
        assertTrue("the emitted unit test adds the array elements", emitted);
        verify(out, "unit-array");
    }

    @Test public void aCheckSeesTheNumberOfGivenElementsOnSpring() throws Exception {
        verify(build("unit-array", "array-check.spptest"), "unit-array check");
    }

    @Test public void anObjectForACollectionParticipantAndAnArrayForAScalarOneAreRefusedOnSpring() throws Exception {
        var object = org.junit.Assert.assertThrows(Exception.class, () -> build("unit-array", "object-for-collection.spptest"));
        assertTrue(object.toString(), object.toString().contains("participant bands is a collection: use [ ... ]"));
        var scalar = org.junit.Assert.assertThrows(Exception.class, () -> build("unit-array", "array-for-scalar.spptest"));
        assertTrue(scalar.toString(), scalar.toString().contains("participant quote is not a collection"));
    }
}
