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
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** A unit test can give a collection participant an array: {@code given xs [ { .. }, { .. } ]}. */
public class UnitArrayGivenNativeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path fixture() { return Path.of("src", "test", "resources", "unit-array").toAbsolutePath(); }

    @Test public void anArrayReachesTheServiceInOrderEmptyAndWithCaseValues() throws Throwable {
        assertEquals(4, runNativeSuite(fixture(), fixture().resolve("array.spptest"), "testing"));
    }

    @Test public void anElementFieldLeftOutTakesTheUnitDefault() throws Throwable {
        assertEquals(1, runNativeSuite(fixture(), fixture().resolve("defaults.spptest"), "testing"));
    }

    @Test public void aCheckSeesTheNumberOfGivenElements() throws Throwable {
        assertEquals(3, runNativeSuite(fixture(), fixture().resolve("array-check.spptest"), "testing"));
    }

    @Test public void anObjectForACollectionParticipantIsRefused() throws Throwable {
        var failure = assertThrows(Throwable.class,
                () -> runNativeSuite(fixture(), fixture().resolve("object-for-collection.spptest"), "testing"));
        assertTrue(failure.toString(), failure.toString().contains("participant bands is a collection: use [ ... ]"));
    }

    @Test public void anArrayForAScalarParticipantIsRefused() throws Throwable {
        var failure = assertThrows(Throwable.class,
                () -> runNativeSuite(fixture(), fixture().resolve("array-for-scalar.spptest"), "testing"));
        assertTrue(failure.toString(), failure.toString().contains("participant quote is not a collection"));
    }

    @Test public void aRepeatedArrayGivenIsAnErrorAndNotMerged() throws Throwable {
        var failure = assertThrows(IllegalArgumentException.class,
                () -> runNativeSuite(fixture(), fixture().resolve("repeated-array.spptest"), "testing"));
        assertTrue(failure.toString(), failure.getMessage().contains("repeated given bands"));
    }

    private int runNativeSuite(java.nio.file.Path source, java.nio.file.Path suite, String environment) throws Throwable {
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", environment});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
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
