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

/**
 * The unit-test keys of quantum participants on native (the reference), for the shop of resources/unit-techkey
 * whose merchants and partners are played by registered people: the same suites run on Spring
 * ({@link UnitTechKeySpringTest}) and TypeScript ({@link UnitTechKeyTsTest}).
 */
public class UnitTechKeyNativeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "unit-techkey").toAbsolutePath(); }

    @Test public void theTestKeysNameTheKeyedParticipants() throws Throwable {
        assertEquals(8, runNativeSuite("keys.spptest"));
    }

    @Test public void namingAMerchantByAnIdentityTheTestNeverGaveFails() {
        assertKeyFailure(assertThrows(Throwable.class, () -> runNativeSuite("identity-key.spptest")));
    }

    @Test public void namingAMerchantByTheIdentityTheTestGivesFails() {
        assertKeyFailure(assertThrows(Throwable.class, () -> runNativeSuite("identity-explicit.spptest")));
    }

    @Test public void theIdentityFieldStaysAsTheTestGivesIt() throws Throwable {
        assertEquals(2, runNativeSuite("reads-identity.spptest"));
    }

    @Test public void aServiceThatReadsTheIdentityFieldSeesItAsTheTestGivesIt() throws Throwable {
        assertEquals(2, runNativeSuite("service-reads.spptest"));
    }

    @Test public void aCalculationKeysNoParticipant() throws Throwable {
        assertEquals(1, runNativeSuite("calculation.spptest"));
    }

    static void assertKeyFailure(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) text.append(t).append('\n');
        System.out.println("native runner failure: " + text);
        assertTrue(text.toString(), text.toString().contains("Merchant") && text.toString().contains("M-1")
                && text.toString().contains("T1"));
    }

    private int runNativeSuite(String suiteName) throws Throwable {
        var outcomes = runNative(temporary, fixture(), suiteName);
        for (var failure : outcomes.values()) if (failure != null) throw failure;
        return outcomes.size();
    }

    /**
     * Generates the native project of {@code fixture}, compiles the suite against it and runs every test of the suite:
     * display name to failure (null when the test passed), in the order the tests ran.
     */
    static java.util.Map<String, Throwable> runNative(TemporaryFolder temporary, Path fixture, String suiteName) throws Throwable {
        Path suite = fixture.resolve(suiteName);
        var output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", fixture.toString(), "--output", output.toString(),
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
            var displayName = loader.loadClass("org.junit.jupiter.api.DisplayName").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            var outcomes = new java.util.LinkedHashMap<String, Throwable>();
            var methods = new ArrayList<>(List.of(testClass.getDeclaredMethods()));
            methods.sort(java.util.Comparator.comparing(java.lang.reflect.Method::getName));
            for (var method : methods) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                var annotation = method.getAnnotation(displayName);
                String name = annotation == null ? method.getName()
                        : (String) displayName.getMethod("value").invoke(annotation);
                Throwable failure = null;
                try {
                    method.invoke(test);
                } catch (InvocationTargetException thrown) {
                    failure = thrown.getCause();
                }
                outcomes.put(outcomes.containsKey(name) ? name + " #" + method.getName() : name, failure);
            }
            return outcomes;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
