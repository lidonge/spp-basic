package com.servpp.sdk.basic;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Verifies the generated TypeScript project is type-checked before its Vitest suite runs. */
public class GeneratedTsTypeCheckTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void anIllTypedGeneratedFileFailsWithTheCompilerDiagnostic() throws Exception {
        try {
            Assume.assumeTrue("npm is unavailable", new ProcessBuilder("npm", "--version").start().waitFor() == 0);
        } catch (java.io.IOException unavailable) {
            Assume.assumeTrue("npm could not start", false);
        }
        Path output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"build", "--target", "ts-nest", "--environment", "develop", "--source",
                Path.of("src/test/resources/ts-local-application/source").toAbsolutePath().toString(), "--out", output.toString()});
        assertTrue(run(output, List.of("npm", "ci", "--no-audit", "--no-fund")));
        assertTrue(run(output, List.of("npm", "run", "build")));
        assertTrue(Files.exists(output.resolve("dist/main.js")));

        var invalid = Path.of("src/test/resources/ts-typecheck/ill-typed.ts");
        Files.copy(invalid, output.resolve("src/ill-typed.ts"));
        Files.createDirectories(output.resolve("test"));
        Files.copy(invalid, output.resolve("test/ill-typed.test.ts"));
        assertFalse("type check unexpectedly succeeded", run(output, TsGeneratedProject.typeCheck(output)));
        String diagnostics = Files.readString(output.resolve("typecheck.log"));
        for (String file : List.of("src/ill-typed.ts", "test/ill-typed.test.ts"))
            assertTrue(diagnostics, diagnostics.lines().anyMatch(line -> line.contains(file) && line.contains("TS2322")));
    }

    private static boolean run(Path project, List<String> command) throws Exception {
        Path log = project.resolve("typecheck.log");
        var process = new ProcessBuilder(command).directory(project.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(5, TimeUnit.MINUTES)) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            throw new AssertionError(command + " timed out");
        }
        if (process.exitValue() != 0 && command.getFirst().equals("npm"))
            throw new AssertionError(command + " failed: " + Files.readString(log));
        return process.exitValue() == 0;
    }
}
