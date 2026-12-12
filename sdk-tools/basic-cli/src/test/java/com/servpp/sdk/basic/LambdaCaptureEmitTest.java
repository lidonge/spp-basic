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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A filter over a local array that reads several locals, some reassigned in a loop, must not make the generated lambda
 * capture a variable that is not effectively final (native, Spring Boot + MyBatis and TypeScript targets).
 */
public class LambdaCaptureEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path fixture() { return Path.of("src", "test", "resources", "lambda-capture").toAbsolutePath(); }

    @Test public void nativeCompilesAndRunsAFilterOverReassignedLocals() throws Throwable {
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", fixture().toString(), "--output", output.toString(),
                "--environment", "testing"});
        var suite = fixture().resolve("walk.spptest");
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
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertEquals(diagnostics.toString(), 0, compiled);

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
                try { method.invoke(test); } catch (InvocationTargetException failure) { throw failure.getCause(); }
                executed++;
            }
            assertEquals(1, executed);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Test public void springPassesAllLocalsInOneCall() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--out", output.toString(), "--package", "example.client"});
        String rules = Files.readString(output.resolve("src/main/java/example/client/walk/BusinessRules.java"));
        String flat = rules.replaceAll("\\s+", "");
        assertFalse(rules, flat.contains("let(localCursor,cap"));
        assertTrue(rules, flat.contains("SppCollections.let(localRows,localCursor,(capLocalRows,capLocalCursor)->"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verifyProject(output);
    }

    @Test public void typeScriptReadsLocalsDirectly() throws Exception {
        Path output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", fixture().toString(), "--out", output.toString(),
                "--tests", fixture().toString()});
        String rules = Files.readString(output.resolve("src/rules.ts"));
        assertTrue(rules, rules.contains("collect.first(rows, ") || rules.contains("collect.first("));
        assertFalse(rules, rules.contains("let("));
    }
}
