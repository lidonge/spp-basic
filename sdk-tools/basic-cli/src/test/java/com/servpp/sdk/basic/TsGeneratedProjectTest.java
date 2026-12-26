package com.servpp.sdk.basic;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

/** Shared process helpers for generated TypeScript projects exercised by the CLI tests. */
final class TsGeneratedProjectTest {
    private TsGeneratedProjectTest() { }

    record TypeCheckResult(boolean success, String output) { }

    static TypeCheckResult typeCheck(Path project) throws Exception {
        Path log = project.resolve("typecheck.log");
        var process = new ProcessBuilder("./node_modules/.bin/tsc", "--noEmit", "--rootDir", ".")
                .directory(project.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(5, TimeUnit.MINUTES)) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            throw new AssertionError("TypeScript type check timed out\n" + Files.readString(log));
        }
        return new TypeCheckResult(process.exitValue() == 0, Files.readString(log));
    }
}
