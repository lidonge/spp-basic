package com.servpp.sdk.basic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Type-check both the generated application and its Vitest suites in a temporary project. */
final class TsGeneratedProject {
    private TsGeneratedProject() { }

    static void includeSuites(Path project) throws IOException {
        Path config = project.resolve("tsconfig.json");
        Path build = project.resolve("tsconfig.build.json");
        if (!Files.exists(build)) Files.move(config, build);
        // Vitest loads the suites as modules (database-case.ts uses import.meta.url).
        Files.writeString(config, """
                {
                  "extends": "./tsconfig.build.json",
                  "compilerOptions": { "rootDir": ".", "module": "Preserve", "noEmit": true },
                  "include": ["src", "test"]
                }
                """);
    }

    static List<String> typeCheck(Path project) throws IOException {
        includeSuites(project);
        return List.of("./node_modules/.bin/tsc", "--noEmit");
    }
}
