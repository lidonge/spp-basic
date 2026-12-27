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
 * Defect native-fail-restore: a plain transaction tallies a contract participant, then a check fails and the transaction
 * rolls back into its fail block. The fail block must see the contract participants as they were in the request
 * (LOCAL rollback = database rollback + request-object snapshot restore). Shared suite: resources/fail-restore.
 */
public class FailRestoreNativeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "fail-restore").toAbsolutePath(); }

    @Test public void failBlockSeesTheRequestValuesOnTheNativeTarget() throws Throwable {
        assertEquals(5, runNativeSuite(fixture(), fixture().resolve("shelves.spptest")));
    }

    /** Native-only probes (forms the other targets refuse): an ordered member rekeyed, a transaction of calculates only, a stored member collection. */
    @Test public void failBlockSeesTheEntryValuesInNativeOnlyForms() throws Throwable {
        Path native_ = Path.of("src", "test", "resources", "fail-restore-native").toAbsolutePath();
        assertEquals(3, runNativeSuite(native_, native_.resolve("racks.spptest")));
    }

    /** The stored-member suite: member writes rolled back into the fail block, then written again. */
    @Test public void failBlockOverStoredMemberWritesOnTheNativeTarget() throws Throwable {
        Path stored = Path.of("src", "test", "resources", "fail-restore-stored").toAbsolutePath();
        assertEquals(4, runNativeSuite(stored, stored.resolve("racks.spptest")));
    }

    /** Same expectations as the stored suite, with the rejection before any append or owner write-back.
     * The fail path must see 5 and the subsequent bump must store 105, even when the view was read by key. */
    static Path rejectBeforeWriteBack(TemporaryFolder temporary) throws Exception {
        Path source = Path.of("src", "test", "resources", "fail-restore-stored");
        Path copy = temporary.newFolder().toPath();
        for (String name : List.of("racks.app", "racks.phy", "racks.spptest"))
            Files.copy(source.resolve(name), copy.resolve(name));
        String program = Files.readString(source.resolve("racks.spp"));
        String changed = program.replace("stack; updateShelf; checkActive;", "bump; checkActive; updateShelf;");
        assertFalse(program.equals(changed));
        Files.writeString(copy.resolve("racks.spp"), changed);
        return copy;
    }

    @Test public void rejectedBumpBeforeOwnerWriteBackIsDiscarded() throws Throwable {
        Path source = rejectBeforeWriteBack(temporary);
        assertEquals(4, runNativeSuite(source, source.resolve("racks.spptest")));
    }

    /** Compare a keyed read after fail with the reply and a fresh request. */
    static Path bumpBeforeCheck(TemporaryFolder temporary) throws Exception {
        Path source = temporary.newFolder("racks").toPath();
        Path probe = MemberUpdateProbeNativeTest.fixture();
        Files.copy(probe.resolve("racks.spp"), source.resolve("racks.spp"));
        Files.copy(probe.resolve("racks.phy"), source.resolve("racks.phy"));
        Files.copy(probe.resolveSibling("fail-restore-entry/before-check.spp"), source.resolve("before-check.spp"));
        String app = Files.readString(probe.resolve("racks.app"));
        Files.writeString(source.resolve("racks.app"), app.replace("showShelf;", "bumpBeforeCheck; bumpAgain; staleAfterCheck; showShelf;"));
        Files.writeString(source.resolve("racks.spptest"), """
                domain racks;
                application racksApp;
                test "a member changed before a rejected transaction" scenario bumpBeforeCheck {
                    request openShelf { batch = { id = "B" }; shelf = { code = "S" } }
                    expect accepted;
                    request addBlock { batch = { id = "B" }; line = { shelf = "S" }; block = { blockNo = "1"; pos = 1; amount = 5 } }
                    expect accepted;
                    request bumpBeforeCheck { batch = { id = "B" }; line = { shelf = "S" }; account = { status = "F" } }
                    expect accepted;
                    expect reply.batch.total == 1;
                    expect reply.shelf.blocks[0].amount == 105;
                    expect reply.batch.seen == 105;
                    expect reply.shelf.revs == 1;
                    request showShelf { batch = { id = "B" }; line = { shelf = "S" } }
                    expect accepted;
                    expect reply.shelf.blocks[0].amount == 5;
                    expect reply.shelf.revs == 0;
                }
                test "only the two bumps outside the rejected transaction reach storage" scenario bumpAgain {
                    request openShelf { batch = { id = "B" }; shelf = { code = "S" } }
                    expect accepted;
                    request addBlock { batch = { id = "B" }; line = { shelf = "S" }; block = { blockNo = "1"; pos = 1; amount = 5 } }
                    expect accepted;
                    request bumpAgain { batch = { id = "B" }; line = { shelf = "S" }; account = { status = "F" } }
                    expect accepted;
                    expect reply.batch.total == 1;
                    expect reply.batch.seen == 105;
                    expect reply.shelf.blocks[0].amount == 205;
                    expect reply.shelf.revs == 2;
                    request showShelf { batch = { id = "B" }; line = { shelf = "S" } }
                    expect accepted;
                    expect reply.shelf.blocks[0].amount == 205;
                    expect reply.shelf.revs == 2;
                }
                test "a member commit after rejection conflicts with the restored shelf" scenario staleAfterCheck {
                    request openShelf { batch = { id = "B" }; shelf = { code = "S" } }
                    expect accepted;
                    request addBlock { batch = { id = "B" }; line = { shelf = "S" }; block = { blockNo = "1"; pos = 1; amount = 5 } }
                    expect accepted;
                    request staleAfterCheck { batch = { id = "B" }; line = { shelf = "S" }; account = { status = "F" }; tag = { no = "1" } }
                    expect rejected PERSISTENCE_VERSION_CONFLICT;
                    request showShelf { batch = { id = "B" }; line = { shelf = "S" } }
                    expect accepted;
                    expect reply.shelf.blocks[0].amount == 6;
                    expect reply.shelf.revs == 0;
                }
                """);
        return source;
    }

    @Test public void memberChangedBeforeRejectedTransactionOnNative() throws Throwable {
        Path source = bumpBeforeCheck(temporary);
        assertEquals(3, runNativeSuite(source, source.resolve("racks.spptest")));
    }

    private int runNativeSuite(Path source, Path suite) throws Throwable {
        return runNativeSuite(temporary, source, suite);
    }

    /** Generates the native project of {@code source}, compiles the spptest {@code suite} with it and runs every case. */
    static int runNativeSuite(TemporaryFolder temporary, Path source, Path suite) throws Throwable {
        return runNativeSuite(temporary, source, suite, null);
    }

    /**
     * As above; {@code afterCase}, when not null, is Java code run at the end of every case, inside it, while the case's
     * private database is still open (its URL is the system property the test application set).
     */
    static int runNativeSuite(TemporaryFolder temporary, Path source, Path suite, String afterCase) throws Throwable {
        var output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "develop"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
        String javaSource = generated.javaSource();
        if (afterCase != null) {
            assertTrue("the generated case ends with t.finish()", javaSource.contains("t.finish();"));
            javaSource = javaSource.replace("t.finish();", "t.finish(); " + afterCase);
        }
        Files.writeString(testJava, javaSource);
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
