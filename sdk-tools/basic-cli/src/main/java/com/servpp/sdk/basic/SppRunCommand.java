package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import com.servpp.sdk.SourceSnapshot;
import com.servpp.service.runtime.GeneratedExampleRunner;
import java.io.File;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;

final class SppRunCommand {
    @FunctionalInterface
    interface Generator {
        void generate(Path output) throws Exception;
    }

    static void run(String verifierOption, Generator generator) throws Exception {
        var javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            throw new CompilationException("JDK_REQUIRED", "Run spp with JDK 25 or newer.");
        }
        Path verifier = Path.of(verifierOption == null ? "Verify.java" : verifierOption);
        if ((verifierOption != null || Files.exists(verifier))
                && (!Files.isRegularFile(verifier) || !verifier.toString().endsWith(".java"))) {
            throw new CompilationException("INVALID_ARGUMENT", "Choose an existing Java source file for --verifier.");
        }
        Path work = Files.createTempDirectory("spp-run-");
        try {
            Path output = work.resolve("generated");
            generator.generate(output);
            Path classes = Files.createDirectory(work.resolve("classes"));
            Path javaSources = output.resolve("src/main/java");
            List<Path> sources;
            try (var files = Files.walk(javaSources)) {
                sources = files.filter(file -> file.toString().endsWith(".java")).sorted().toList();
            }
            var classpath = new ArrayList<>(List.of(System.getProperty("java.class.path")));
            Path lib = Path.of("lib").toAbsolutePath();
            if (Files.isDirectory(lib)) {
                try (var files = Files.list(lib)) {
                    files.filter(file -> Files.isRegularFile(file) && file.toString().endsWith(".jar"))
                            .sorted().map(Path::toString).forEach(classpath::add);
                }
            }
            try (var manager = javac.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
                var options = List.of("-proc:none", "-classpath", String.join(File.pathSeparator, classpath),
                        "-d", classes.toString());
                var task = javac.getTask(new PrintWriter(System.err, true), manager, null, options, null,
                        manager.getJavaFileObjectsFromPaths(sources));
                if (!task.call()) {
                    throw new CompilationException("JAVA_COMPILATION_FAILED", "Generated Java failed to compile.");
                }
            }

            classpath.addFirst(output.resolve("src/main/resources").toString());
            classpath.addFirst(classes.toString());
            String entry = Files.isRegularFile(verifier) ? verifier.toAbsolutePath().toString()
                    : GeneratedExampleRunner.class.getName();
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            var process = new ProcessBuilder(java, "-classpath", String.join(File.pathSeparator, classpath), entry)
                    .inheritIO().start();
            try {
                int status = process.waitFor();
                if (status != 0) {
                    throw new CompilationException("EXAMPLE_FAILED", "Example runner exited with status " + status + ".");
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
        } finally {
            SourceSnapshot.remove(work);
        }
    }
}
