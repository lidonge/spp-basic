package com.servpp.sdk.basic;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class SppRunCommandTest {
    private static final String OPTIONAL_ENHANCEMENT = "SPP_OPTIONAL_ENHANCEMENT_UNAVAILABLE";

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void runsAppScenariosFromTheDefaultSourceDirectory() throws Exception {
        Path project = tutorialProject();
        Result result = cli(project, "run");
        assertEquals(result.output(), 0, result.status());
        assertTrue(result.output(), result.output().contains("PASS preview"));
        assertTrue(result.output(), result.output().contains("APP examples: 1 passed, 0 failed"));
        assertTrue(result.output(), result.output().endsWith("PASS" + System.lineSeparator()));
        assertFalse(result.output(), result.output().contains(OPTIONAL_ENHANCEMENT));
        assertFalse(result.output(), result.output().contains("opencollective.com/openapi_generator/donate"));
        assertFalse(Files.exists(project.resolve("target")));
    }

    @Test
    public void keepsCheckJsonAndShowsOptionalEnhancementsOnRequest() throws Exception {
        Path project = tutorialProject();
        Result defaultCheck = cli(project, "check");
        assertEquals(defaultCheck.output(), 0, defaultCheck.status());
        assertTrue(defaultCheck.output(), defaultCheck.output().contains("\"checked\":true"));
        assertFalse(defaultCheck.output(), defaultCheck.output().contains("SPP_MISSING_READONLY"));
        assertFalse(defaultCheck.output(), defaultCheck.output().contains("[warn]"));
        assertFalse(defaultCheck.output(), defaultCheck.output().contains(OPTIONAL_ENHANCEMENT));

        Result verboseCheck = cli(project, "check", "--verbose");
        assertEquals(verboseCheck.output(), 0, verboseCheck.status());
        assertTrue(verboseCheck.output(), verboseCheck.output().contains("[warn] " + OPTIONAL_ENHANCEMENT));

        Result jsonCheck = cli(project, "check", "--format", "json");
        assertEquals(jsonCheck.output(), 0, jsonCheck.status());
        assertTrue(jsonCheck.output(), jsonCheck.output().contains("\"code\":\"" + OPTIONAL_ENHANCEMENT + "\""));
        assertFalse(jsonCheck.output(), jsonCheck.output().contains("[warn] " + OPTIONAL_ENHANCEMENT));

        Result verboseRun = cli(project, "run", "--verbose");
        assertEquals(verboseRun.output(), 0, verboseRun.status());
        assertTrue(verboseRun.output(), verboseRun.output().contains("[warn] " + OPTIONAL_ENHANCEMENT));
        assertFalse(verboseRun.output(), verboseRun.output().contains("opencollective.com/openapi_generator/donate"));
    }

    @Test
    public void runsTheExampleVerifierAndPropagatesItsFailure() throws Exception {
        Path project = tutorialProject();
        Path verifier = project.resolve("VerifyTutorial.java");
        Files.copy(Path.of("../samples/tutorial/VerifyTutorial.java"), verifier);
        Result pass = cli(project, "run", "--verifier", verifier.getFileName().toString());
        assertEquals(pass.output(), 0, pass.status());
        assertTrue(pass.output(), pass.output().contains("BUSINESS PASS preview"));

        Files.writeString(project.resolve("Verify.java"), """
                public class Verify {
                    public static void main(String[] args) {
                        throw new AssertionError("Verifier failure");
                    }
                }
                """);
        Result failure = cli(project, "run");
        assertNotEquals(failure.output(), 0, failure.status());
        assertTrue(failure.output(), failure.output().contains("Verifier failure"));
        assertTrue(failure.output(), failure.output().contains("FAIL Example runner exited"));
    }

    @Test
    public void reportsGenerationFailure() throws Exception {
        Result result = cli(temporary.newFolder().toPath(), "run", "--source", ".");
        assertNotEquals(result.output(), 0, result.status());
        assertTrue(result.output(), result.output().contains("FAIL Source contains no .spp files."));
    }

    private Path tutorialProject() throws Exception {
        Path project = temporary.newFolder("hello project").toPath();
        Path source = Files.createDirectories(project.resolve("src/main/spp"));
        for (String file : List.of("ledger.spp", "ledger.app")) {
            Files.copy(Path.of("../samples/tutorial/src/main/spp").resolve(file), source.resolve(file));
        }
        return project;
    }

    private Result cli(Path project, String... args) throws Exception {
        String launcher = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = String.join(File.pathSeparator, java.util.Arrays.stream(
                System.getProperty("java.class.path").split(java.util.regex.Pattern.quote(File.pathSeparator)))
                .map(entry -> Path.of(entry).toAbsolutePath().toString()).toList());
        var command = new ArrayList<>(List.of(launcher, "-cp", classpath, Main.class.getName()));
        command.addAll(List.of(args));
        Path output = temporary.newFile().toPath();
        var process = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(output.toFile()).start();
        try {
            assertTrue("CLI timed out", process.waitFor(60, TimeUnit.SECONDS));
            return new Result(process.exitValue(), Files.readString(output));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private record Result(int status, String output) {}
}
