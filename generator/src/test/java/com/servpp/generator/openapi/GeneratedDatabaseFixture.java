package com.servpp.generator.openapi;

import com.servpp.generator.GeneratorUtil;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.openapitools.codegen.DefaultGenerator;
import org.openapitools.codegen.config.CodegenConfigurator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

final class GeneratedDatabaseFixture {
    static void run(Path root, Path source, String domain, Class<?> fixture, String variant) throws Exception {
        run(root, source, domain, fixture, variant, false);
    }

    static void run(Path root, Path source, String domain, Class<?> fixture, String variant, boolean exportClasspath)
            throws Exception {
        long start = System.nanoTime();
        Path yaml = root.resolve("yaml");
        Path services = root.resolve("java");
        GeneratorUtil.execute(source.toFile(), yaml.toFile(), services.toFile(), "generated");
        Path client = root.resolve("client");
        var config = new CodegenConfigurator().setGeneratorName("spring")
                .setInputSpec(yaml.resolve(domain + ".spp.yaml").toString()).setOutputDir(client.toString())
                .setModelPackage("generated." + domain + ".model").setTemplateDir(yaml.resolve("JavaSpring").toString())
                .setValidateSpec(false).addAdditionalProperty("useSpringBoot3", true)
                .addAdditionalProperty("useBeanValidation", false).addAdditionalProperty("annotationLibrary", "none")
                .addAdditionalProperty("documentationProvider", "none").addAdditionalProperty("openApiNullable", false)
                .setGlobalProperties(Map.of("models", "", "modelTests", "false", "modelDocs", "false"));
        new DefaultGenerator().opts(config.toClientOptInput()).generate();

        Path classes = Files.createDirectory(root.resolve("classes"));
        String classpath = System.getProperty("java.class.path");
        var args = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString()));
        for (Path generated : List.of(services, client.resolve("src/main/java"))) {
            try (var files = Files.walk(generated)) {
                files.filter(path -> path.toString().endsWith(".java")).forEach(path -> args.add(path.toString()));
            }
        }
        long compile = System.nanoTime();
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)));
        long compileMs = elapsedMs(compile);
        // Generated service registration uses Class.forName against the application classpath.
        String runtimeClasspath = String.join(java.io.File.pathSeparator, classpath, classes.toString(),
                root.resolve("resources").toString());
        if (exportClasspath) Files.writeString(root.resolve("replay-classpath.txt"), runtimeClasspath);
        runChild(root, runtimeClasspath, fixture, variant, TimeUnit.NANOSECONDS.toMillis(compile - start),
                compileMs, 120_000);
    }

    // Only set in the child. Direct replays of a fixture main need no parent or progress files.
    private static Path firstRowFile;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        firstRowFile = root.resolve("first-row");
        Files.createFile(root.resolve("jvm-ready"));
        Class.forName(args[1]).getMethod("main", String[].class).invoke(null, (Object) new String[]{args[2]});
    }

    static void firstRow() {
        if (firstRowFile != null) {
            try {
                Files.createFile(firstRowFile);
                firstRowFile = null;
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }
    }

    private static long elapsedMs(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    // A slow compilation or completed child phase signals a busy host. Grant time only
    // for a new milestone, never for log traffic, and always cap the whole child run.
    static long deadlineMs(long compileMs, long milestoneMs, long capMs) {
        return Math.min(capMs, milestoneMs + Math.clamp(4 * (compileMs + milestoneMs), 30_000L, 60_000L));
    }

    static void runChild(Path root, String classpath, Class<?> fixture, String variant,
                         long generateMs, long compileMs, long capMs) throws Exception {
        Path stdout = root.resolve("runtime.log");
        Path stderr = root.resolve("runtime.err");
        Path started = root.resolve("jvm-ready");
        Path firstRow = root.resolve("first-row");
        long launch = System.nanoTime();
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), "-cp", classpath,
                GeneratedDatabaseFixture.class.getName(), root.toString(), fixture.getName(), variant)
                .redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        long ready = -1, row = -1;
        long deadline = deadlineMs(compileMs, 0, capMs);
        try {
            while (process.isAlive()) {
                long elapsed = elapsedMs(launch);
                if (ready < 0 && Files.exists(started)) {
                    ready = elapsed;
                    deadline = deadlineMs(compileMs, ready, capMs);
                }
                if (ready >= 0 && row < 0 && Files.exists(firstRow)) {
                    row = elapsed;
                    deadline = deadlineMs(compileMs, row, capMs);
                }
                if (elapsed >= deadline) {
                    process.destroyForcibly();
                    long lastProgress = row >= 0 ? row : Math.max(0, ready);
                    fail("Generated H2 fixture timed out: " + fixture.getName() + " " + variant
                            + " generate=" + generateMs + "ms compile=" + compileMs + "ms"
                            + " JVM=" + (ready < 0 ? "pending" : ready + "ms")
                            + " firstRow=" + (row < 0 ? "pending" : (row - ready) + "ms")
                            + " exit=pending wait=" + (elapsed - lastProgress) + "ms"
                            + " child=" + elapsed + "ms limit=" + deadline + "ms"
                            + output(stdout, stderr));
                }
                long remaining = deadline - elapsed;
                process.waitFor(row >= 0 ? remaining : Math.min(100, remaining), TimeUnit.MILLISECONDS);
            }
            if (process.exitValue() != 0)
                fail("Generated H2 fixture " + fixture.getName() + " exited " + process.exitValue() + output(stdout, stderr));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }

    private static String output(Path stdout, Path stderr) throws java.io.IOException {
        return "\nstdout:\n" + Files.readString(stdout) + "\nstderr:\n" + Files.readString(stderr);
    }
}
