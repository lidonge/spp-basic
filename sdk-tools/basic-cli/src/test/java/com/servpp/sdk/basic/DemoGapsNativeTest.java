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

/** Gaps found porting open-source demos: null tests in filters, missing nested lists, calculates called per element, nested projections, constants in repository predicates, quantum reads. */
public class DemoGapsNativeTest {
    /** A-546: these fixtures read balances inside updates on purpose (snapshot semantics), so the rule is a warning here. */
    @org.junit.BeforeClass public static void amountReadsAreWarnings() { System.setProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION", "warning"); }
    @org.junit.AfterClass public static void amountReadsAreErrorsAgain() { System.clearProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION"); }
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void demoGaps() throws Throwable {
        assertEquals(8, runNativeSuite(fixture(), fixture().resolve("dg.spptest"), "develop"));
    }

    @Test public void constantsInRepositoryPredicates() throws Throwable {
        var source = Path.of("src", "test", "resources", "demo-gaps-repo").toAbsolutePath();
        assertEquals(2, runNativeSuite(source, source.resolve("dgr.spptest"), "testing"));
    }

    @Test public void aQuantumReadInsideAnUpdateSeesTheValueBeforeTheUpdate() throws Throwable {
        var source = Path.of("src", "test", "resources", "demo-gaps-quantum").toAbsolutePath();
        assertEquals(1, runNativeSuite(source, source.resolve("ledger.spptest"), "testing"));
    }

    private Path fixture() { return Path.of("src", "test", "resources", "demo-gaps").toAbsolutePath(); }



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
