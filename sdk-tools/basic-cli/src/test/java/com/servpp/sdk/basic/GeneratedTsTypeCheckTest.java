package com.servpp.sdk.basic;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Verifies the generated TypeScript project is type-checked before its Vitest suite runs. */
public class GeneratedTsTypeCheckTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void anIllTypedGeneratedFileFailsWithTheCompilerDiagnostic() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"build", "--target", "ts-nest", "--environment", "develop", "--source",
                Path.of("src/test/resources/ts-local-application/source").toAbsolutePath().toString(), "--out", output.toString()});
        Path file = output.resolve("src/ill-typed.ts");
        Files.copy(Path.of("src/test/resources/ts-typecheck/ill-typed.ts"), file);
        var install = new ProcessBuilder("npm", "ci", "--no-audit", "--no-fund").directory(output.toFile())
                .redirectErrorStream(true).start();
        assertTrue("npm ci timed out", install.waitFor(5, TimeUnit.MINUTES));
        assertTrue("npm ci failed", install.exitValue() == 0);

        var result = TsGeneratedProjectTest.typeCheck(output);
        assertFalse("type check unexpectedly succeeded", result.success());
        assertTrue(result.output(), result.output().contains("ill-typed.ts"));
        assertTrue(result.output(), result.output().contains("TS2322"));
    }
}
