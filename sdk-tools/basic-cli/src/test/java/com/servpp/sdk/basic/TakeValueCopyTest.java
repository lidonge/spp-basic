package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A take copies its array, list and model facts by value, as native {@code SppRoleMapper.getValueMappings} does
 * ({@code ParticipantCopies.copyFacts}): changing the taken copy, in place or by appending, never changes its source,
 * and a later find of the source never changes the copy. Single enums and scalars are set as they are.
 * Each fixture runs on native (the reference), Spring (generated project, when spp.spring.verifyGeneratedProjects is
 * set) and ts-nest (generated suites, when SPP_TS_TEST_DATABASE_URL names a PostgreSQL database).
 */
public class TakeValueCopyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture(String name) { return Path.of("src", "test", "resources", name).toAbsolutePath(); }

    private static String compact(Path file) throws Exception { return Files.readString(file).replaceAll("\\s+", ""); }

    private Path spring(String fixture) throws Exception {
        var output = temporary.getRoot().toPath().resolve(fixture + "-spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture(fixture).toString(),
                "--tests", fixture(fixture).toString(), "--environment", "testing", "--out", output.toString()});
        return output;
    }

    private static void verifySpring(Path output) throws Exception {
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(output);
    }

    private Path ts(String fixture) throws Exception {
        var output = temporary.getRoot().toPath().resolve(fixture + "-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", fixture(fixture).toString(),
                "--tests", fixture(fixture).toString(), "--environment", "testing", "--out", output.toString()});
        return output;
    }

    @Test public void nativeTakeCopiesByValue() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("take-value-copy"), "share.spptest"));
    }

    @Test public void nativeFindDoesNotLeakIntoATakenCopy() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("take-read-no-alias"), "share.spptest"));
    }

    @Test public void nativeSeveralTakesCopyTheirLists() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("take-union"), "pair.spptest"));
    }

    @Test public void springTakeCopiesArrayListAndModelFacts() throws Exception {
        var output = spring("take-value-copy");
        var rules = compact(output.resolve("src/main/java/com/servpp/generated/share/BusinessRules.java"));
        for (String fact : List.of("Stamp", "Tags", "Marks", "Kinds"))
            assertTrue(fact + ": " + rules, rules.contains("sppTakeTarget.set" + fact
                    + "(SppParticipants.hydrateCopy(null,sppTakeSource.get" + fact + "()));"));
        assertTrue(rules, rules.contains("sppTakeTarget.setCode(sppTakeSource.getCode());"));
        assertFalse(rules, rules.contains("sppTakeTarget.setTags(sppTakeSource.getTags());"));
        verifySpring(output);
    }

    @Test public void springFindDoesNotLeakIntoATakenCopy() throws Exception {
        var output = spring("take-read-no-alias");
        var rules = compact(output.resolve("src/main/java/com/servpp/generated/share/BusinessRules.java"));
        assertTrue(rules, rules.contains("sppTakeTarget.setTags(SppParticipants.hydrateCopy(null,sppTakeSource.getTags()));"));
        assertTrue(rules, rules.contains("sppTakeTarget.setMarks(SppParticipants.hydrateCopy(null,sppTakeSource.getMarks()));"));
        verifySpring(output);
    }

    @Test public void springSeveralTakesCopyTheirLists() throws Exception {
        verifySpring(spring("take-union"));
    }

    @Test public void tsTakeCopiesArrayListAndModelFacts() throws Exception {
        var output = ts("take-value-copy");
        var rules = Files.readString(output.resolve("src/rules.ts"));
        for (String fact : List.of("stamp", "tags", "marks", "kinds"))
            assertTrue(fact + ": " + rules, rules.contains("\"" + fact + "\": copyFacts($source." + fact + ")"));
        assertTrue(rules, rules.contains("\"code\": $source.code"));
        runTs(output);
    }

    @Test public void tsFindDoesNotLeakIntoATakenCopy() throws Exception {
        var output = ts("take-read-no-alias");
        var rules = Files.readString(output.resolve("src/rules.ts"));
        assertTrue(rules, rules.contains("\"tags\": copyFacts($source.tags)"));
        runTs(output);
    }

    @Test public void tsSeveralTakesCopyTheirLists() throws Exception {
        runTs(ts("take-union"));
    }

    static void runTs(Path project) throws Exception {
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        Path log = project.resolve("run.log");
        for (var command : List.of(List.of("npm", "install", "--no-audit", "--no-fund"),
                List.of("./node_modules/.bin/tsc", "--noEmit", "--rootDir", "."), List.of("npx", "vitest", "run"))) {
            var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            builder.environment().put("DATABASE_URL", url);
            var process = builder.start();
            assertTrue("timed out: " + command, process.waitFor(5, TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
    }

    int runNativeSuite(Path source, String suiteName) throws Throwable {
        return runNativeSuite(temporary, source, source.resolve(suiteName));
    }

    static int runNativeSuite(TemporaryFolder temporary, Path source, Path suite) throws Throwable {
        var output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "testing"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFolder().toPath().resolve(generated.className() + ".java");
        Files.writeString(testJava, generated.javaSource());

        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertEquals(diagnostics.toString(), 0, compiled);

        // The native runner loads generated catalogues from its own classloader.
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var nativeTest = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            int executed = 0;
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                }
                executed++;
            }
            return executed;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
