package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class NativeScenarioRequestTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void nativeRequestsFollowTheScenarioInputHeaderBinding() throws Throwable {
        var source = temporary.newFolder().toPath();
        Files.writeString(source.resolve("quota.spp"), """
                domain quota;
                Role Quota { int capacity; int remaining; }
                atomic calculate assess(Quota) { Quota.remaining = Quota.capacity; }
                readonly Scenario serial preview(Quota) { assess; }
                Scenario serial assessQuota(Quota) { assess; }
                readonly Scenario serial previewWithHeader(Quota) { assess; }
                Scenario serial assessWithHeader(Quota) { assess; }
                """);
        Files.writeString(source.resolve("quota.app"), """
                domain quota;
                application testApp { environment testing { deploy quota; } }
                header requestContext { unique String globalSerialNumber; }
                header responseContext { String status; }
                scope {
                    local { assess; preview; assessQuota; }
                    local(in requestContext, out responseContext) { previewWithHeader; assessWithHeader; }
                }
                """);
        var suite = temporary.newFile("quota.spptest").toPath();
        Files.writeString(suite, """
                domain quota;
                application testApp;

                test "Readonly without input header" scenario preview {
                    request { quota = { capacity = 1 } }
                    expect accepted;
                    expect reply.quota.remaining == 1;
                }
                test "Ordinary without input header" scenario assessQuota {
                    request { quota = { capacity = 2 } }
                    expect accepted;
                    expect reply.quota.remaining == 2;
                }
                test "Readonly with explicit input header" scenario previewWithHeader {
                    request { appHeader = { globalSerialNumber = "preview-3" }; quota = { capacity = 3 } }
                    expect accepted;
                    expect reply.quota.remaining == 3;
                    expect reply.AppHeader.globalSerialNumber == "preview-3";
                }
                test "Ordinary with automatic input header" scenario assessWithHeader {
                    request { quota = { capacity = 4 } }
                    expect accepted;
                    expect reply.quota.remaining == 4;
                    expect reply.AppHeader.globalSerialNumber != null;
                }
                """);
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "testing"});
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
            assertEquals(4, executed);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
