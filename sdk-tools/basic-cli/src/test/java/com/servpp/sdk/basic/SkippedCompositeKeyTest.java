package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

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

/**
 * A transfer in a skipped branch needs no complete composite key of its role player (native and Spring): the key
 * is read where the transfer executes, not where the position is declared. The second fixture guards the transfer on
 * a balance, which is known only after the lock. That guard reads a quantum position the update does not
 * transfer, so it compiles only under the migration flag (spp.rule.QUANTUM_AMOUNT_READS_POSITION=warning), which keeps
 * the generated code of ab58a59a; the guard tests run under it.
 */
public class SkippedCompositeKeyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private String fixtureName = "skipped-composite-key";

    private Path fixture() { return Path.of("src", "test", "resources", fixtureName).toAbsolutePath(); }

    @Test public void nativeSkippedTransferUnderABalanceGuard() throws Throwable {
        fixtureName = "skipped-quantum-guard";
        String previous = System.setProperty(FLAG, "warning");
        try { nativeSkippedTransferNeedsNoCompleteKey(); } finally { restore(previous); }
    }

    @Test public void springSkippedTransferUnderABalanceGuard() throws Exception {
        fixtureName = "skipped-quantum-guard";
        String previous = System.setProperty(FLAG, "warning");
        try { springSkippedTransferNeedsNoCompleteKey(); } finally { restore(previous); }
    }

    private static final String FLAG = "spp.rule.QUANTUM_AMOUNT_READS_POSITION";

    private static void restore(String previous) {
        if (previous == null) System.clearProperty(FLAG); else System.setProperty(FLAG, previous);
    }

    @Test public void nativeSkippedTransferNeedsNoCompleteKey() throws Throwable {
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", fixture().toString(), "--output", output.toString(),
                "--environment", "develop"});
        var suite = fixture().resolve("pool.spptest");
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
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var marker = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            int executed = 0;
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(marker)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                }
                executed++;
            }
            assertEquals(1, executed);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Test public void springSkippedTransferNeedsNoCompleteKey() throws Exception {
        var source = temporary.newFolder("source").toPath();
        for (String name : List.of("pool.spp", "pool.app", "pool.phy", "pool.spptest"))
            Files.copy(fixture().resolve(name), source.resolve(name));
        var output = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verifyProject(output);
    }
}
