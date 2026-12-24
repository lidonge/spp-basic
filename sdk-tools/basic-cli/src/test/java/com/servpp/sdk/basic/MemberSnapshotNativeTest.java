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
import static org.junit.Assert.assertTrue;

/**
 * Defect member-snapshot: a stored member collection whose member table has APP {@code concurrency: snapshot}
 * (A-370, explicit key) is unusable on native: JdbcMembers attached the member table as its own snapshot table, so the
 * first read or += failed with "Cannot query APP DDL table" (no revision_token column). Suite resources/member-snapshot.
 */
public class MemberSnapshotNativeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /** A member updated through its table, removed and added again under the same key: no mirror row of the old row survives. */
    @Test public void removedAndAddedAgainSnapshotMemberIsUpdatedOnNative() throws Throwable {
        Path fixture = Path.of("src", "test", "resources", "member-snapshot-remove").toAbsolutePath();
        assertEquals(1, runNativeSuite(temporary, fixture, fixture.resolve("racks.spptest")));
    }

    /**
     * Fable snapmembers review M1 (L-1223-member-writeback): a snapshot member changed alternately through the owner's
     * built-in update (write-back) and through its own repository update; the write-back leaves no stale mirror row, so
     * the next repository update is not taken for a conflict. Suite resources/member-snapshot-writeback.
     */
    @Test public void writeBackAndRepositoryUpdateOfASnapshotMemberAlternateOnNative() throws Throwable {
        Path fixture = Path.of("src", "test", "resources", "member-snapshot-writeback").toAbsolutePath();
        assertEquals(1, runNativeSuite(temporary, fixture, fixture.resolve("racks.spptest")));
    }

    @Test public void snapshotMemberTableIsReadAndAppendedOnNative() throws Throwable {
        Path fixture = Path.of("src", "test", "resources", "member-snapshot").toAbsolutePath();
        assertEquals(1, runNativeSuite(temporary, fixture, fixture.resolve("racks.spptest")));
    }

    /**
     * A DateTime in a snapshot member row and in a top-level snapshot table (datetime-snapshot): updated twice (the
     * second update checks the stored image), removed, added again and updated, it reads back as the canonical text.
     */
    @Test public void snapshotRowsKeepTheirDateTimeOnNative() throws Throwable {
        Path fixture = Path.of("src", "test", "resources", "datetime-snapshot").toAbsolutePath();
        assertEquals(2, runNativeSuite(temporary, fixture, fixture.resolve("racks.spptest")));
    }

    static int runNativeSuite(TemporaryFolder temporary, Path source, Path suite) throws Throwable {
        var output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "develop"});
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
            var failures = new ArrayList<String>();
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    failures.add(method.getName() + ": " + failure.getCause());
                }
                executed++;
            }
            assertTrue(String.join("\n", failures), failures.isEmpty());
            return executed;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
