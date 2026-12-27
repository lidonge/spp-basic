package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * Generates the native sources of a fixture, compiles them together with its .spptest, runs the suite (which also
 * initialises the runtime), starts the generated application's HTTP server on a free port and hands an HTTP client and
 * the port to a body. The generated classes live in their own class loader.
 */
final class NativeHttpApp {
    @FunctionalInterface interface Body { void accept(java.net.http.HttpClient client, int port, ClassLoader generated) throws Exception; }

    private NativeHttpApp() { }

    static Path run(TemporaryFolder temporary, Path source, String spptest, String applicationClass, Body body) throws Exception {
        return run(temporary, source, spptest, applicationClass, null, body);
    }

    /** A stored collection and its owner must join the same JDBC transaction on one DataSource instance. */
    static Path run(TemporaryFolder temporary, Path source, String spptest, String applicationClass,
                    javax.sql.DataSource database, Body body) throws Exception {
        Path output = temporary.newFolder().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        Path classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var generated = SppTestCompiler.compile(spptest, Files.readString(source.resolve(spptest)));
        var testJava = temporary.newFolder().toPath().resolve(generated.className() + ".java");
        Files.writeString(testJava, generated.javaSource());
        arguments.add(testJava.toString());
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), NativeHttpApp.class.getClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var nativeTest = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var suite = testClass.getConstructor().newInstance();
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try { method.invoke(suite); } catch (java.lang.reflect.InvocationTargetException failure) {
                    if (failure.getCause() instanceof Exception exception) throw exception;
                    if (failure.getCause() instanceof Error error) throw error;
                    throw failure;
                }
            }
            var application = loader.loadClass(applicationClass);
            // an application that persists is booted like its main(): runtime host, local application on its resources
            java.lang.reflect.Method create = null, local = null;
            for (var method : application.getDeclaredMethods()) {
                method.setAccessible(true);
                if (method.getName().equals("createRuntime") && method.getParameterCount() == 0) create = method;
                if (method.getName().equals("local") && method.getParameterCount() == 1) local = method;
            }
            Object host = database != null
                    ? new com.servpp.service.test.GeneratedApp(com.servpp.service.runtime.LocalResources.forLocalTests(
                            database, new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules()))
                    : create == null ? null : create.invoke(null);
            Object instance;
            if (host == null) instance = application.getConstructor().newInstance();
            else {
                instance = local.invoke(null, host.getClass().getMethod("resources").invoke(host));
                for (var method : host.getClass().getMethods())
                    if (method.getName().equals("install") && method.getParameterCount() == 1
                            && method.getParameterTypes()[0].isInstance(instance)) method.invoke(host, instance);
            }
            try (var app = (AutoCloseable) instance;
                 var server = (AutoCloseable) application.getMethod("serve", java.net.InetSocketAddress.class)
                         .invoke(instance, new java.net.InetSocketAddress("127.0.0.1", 0));
                 var client = java.net.http.HttpClient.newHttpClient()) {
                body.accept(client, (int) server.getClass().getMethod("port").invoke(server), loader);
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
        return output;
    }
}
