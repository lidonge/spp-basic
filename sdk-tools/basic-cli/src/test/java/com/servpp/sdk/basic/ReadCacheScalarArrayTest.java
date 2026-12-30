package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A declared APP readCache on a table with a stored array of plain values is kept (the cached copy owns its arrays).
 * A table the Spring target still cannot cache is named in a compile warning and never dropped silently.
 */
public class ReadCacheScalarArrayTest {
    @ClassRule public static final TemporaryFolder TEMPORARY = new TemporaryFolder();

    private static final Path FIXTURE = Path.of("src/test/resources/readcache-scalar-array").toAbsolutePath();

    private static Path output;
    private static String warnings;

    /**
     * The compiler runs in a worker process whose stderr is the process's own, so the build is a child JVM of the CLI and
     * its output is read back; the fixture is built once for the class.
     */
    private static void build() throws Exception {
        if (output != null) return;
        var out = TEMPORARY.getRoot().toPath().resolve("out");
        var log = TEMPORARY.getRoot().toPath().resolve("build.log");
        var jvm = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var process = new ProcessBuilder(jvm, "-cp", System.getProperty("java.class.path"), "com.servpp.sdk.basic.Main",
                "build", "--target", "spring-mybatis", "--source", FIXTURE.toString(), "--environment", "testing",
                "--out", out.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue("the build timed out", process.waitFor(10, java.util.concurrent.TimeUnit.MINUTES));
        warnings = Files.readString(log);
        assertEquals(warnings, 0, process.exitValue());
        output = out;
    }

    private static Path generated(String name) {
        return output.resolve("src/main/java/com/servpp/generated/shelf/" + name + ".java");
    }

    @Test public void aStoredArrayOfPlainValuesKeepsTheDeclaredReadCache() throws Exception {
        build();
        var plan = Files.readString(generated("PlanReadCacheInterception"));
        assertTrue(plan, plan.contains("SppReadCache"));
        var bin = Files.readString(generated("BinReadCacheInterception"));
        assertTrue(bin, bin.contains("SppQuantumReadCache"));
        var mapper = Files.readString(generated("PlanMapper")).replaceAll("\\s+", "");
        assertTrue(mapper, mapper.contains("copy.setLabels(copy.getLabels().clone());"));
        assertTrue(mapper, mapper.contains("copy.setSizes(copy.getSizes().clone());"));
        var binMapper = Files.readString(generated("BinMapper")).replaceAll("\\s+", "");
        assertTrue(binMapper, binMapper.contains("copy.setMarks(copy.getMarks().clone());"));
        assertFalse(warnings, warnings.contains("shelf.PLAN") || warnings.contains("shelf.BIN"));
    }

    @Test public void aShapeThatCannotBeCachedIsNamedInACompileWarning() throws Exception {
        build();
        assertFalse(Files.exists(generated("ParcelReadCacheInterception")));
        assertFalse(Files.exists(generated("SlipReadCacheInterception")));
        var lines = warnings.lines().filter(line -> line.contains("APP readCache")).toList();
        assertEquals(warnings, 2, lines.size());
        assertTrue(lines.toString(), lines.contains("warning: shelf.PARCEL: APP readCache: caffeine is ignored on the Spring target: "
                + "participant snapshot column tags"));
        assertTrue(lines.toString(), lines.contains("warning: shelf.SLIP: APP readCache: invocation is ignored on the Spring target: "
                + "invocation read cache needs a quantum column and the table has none"));
    }

    @Test public void theGeneratedProjectServesTheCachedRowWithoutSharingItsArrays() throws Exception {
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        build();
        var test = output.resolve("src/test/java/com/servpp/generated/shelf/ReadCacheScalarArraySpringTest.java");
        Files.createDirectories(test.getParent());
        Files.copy(Path.of("src/test/resources/spring-mybatis/ReadCacheScalarArraySpringTest.java"), test);
        SpringTargetTest.verify(output);
    }
}
