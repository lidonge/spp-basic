package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A block-local variable of a participant type that is bound from a .first or .last and then dereferenced (read or
 * write) rejects PARTICIPANT_MISSING when the selection was empty, on native, Spring and TypeScript. Shared suite:
 * resources/empty-first-local. The helper is emitted statically: only for a local that is declared from, or assigned,
 * a .first / .last of a collection (whether or not it matched at run time); a loop variable, a chain
 * (....first.amount), a position, and a whole use of the local keep their generated code. The chain form is covered by
 * resources/empty-first-field, not here.
 */
public class EmptyFirstLocalTest {
    /** The cases of resources/empty-first-local/racks.spptest. */
    static final int CASES = 13;
    /** Calculates and checks that dereference a local bound from a .first / .last (read, write, guarded or not). */
    static final List<String> WITH_HELPER = List.of("readLocal", "readLocalLast", "readMatched", "readCheck", "writeLocal",
            "writeMatched", "readAssigned", "readGuarded", "readEquals");
    /** The others: a loop variable, a chain, a position, a whole use of the local, or no local at all. */
    static final List<String> WITHOUT_HELPER = List.of("readLoop", "readChain", "readAt", "readWhole", "putBlock", "markChecked");

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "empty-first-local").toAbsolutePath(); }

    @Test public void onNative() throws Throwable {
        assertEquals(CASES, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    @Test public void nativeEmitsTheHelperOnlyForALocalBoundFromAFirstOrLast() throws Exception {
        Path output = temporary.newFolder().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", fixture().toString(), "--output", output.toString(), "--environment", "develop"});
        Path services = output.resolve("src/main/java/com/servpp/generated/racks/service");
        for (String name : WITH_HELPER)
            assertTrue(name, Files.readString(services.resolve("Simple" + upper(name) + ".java"))
                    .contains("com.servpp.service.runtime.ParticipantPaths.required($sppLocal_b)"));
        for (String name : WITHOUT_HELPER)
            assertFalse(name, Files.readString(services.resolve("Simple" + upper(name) + ".java")).contains("ParticipantPaths"));
        // the write goes through the helper too, and so does the receiver the retirement hook reads
        String write = Files.readString(services.resolve("SimpleWriteLocal.java"));
        assertTrue(write, write.contains("com.servpp.service.runtime.ParticipantPaths.required($sppLocal_b).setAmount("));
        assertTrue(write, write.contains("beforeWrite(com.servpp.service.runtime.ParticipantPaths.required($sppLocal_b), \"amount\")"));
    }

    @Test public void onSpring() throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--tests", fixture().toString(), "--environment", "develop", "--out", out.toString()});
        String rules = Files.readString(out.resolve("src/main/java/com/servpp/generated/racks/BusinessRules.java"));
        for (String name : WITH_HELPER)
            assertTrue(name, method(rules, "  static void " + name + "(", "\n  }\n").replaceAll("\\s+", "").contains("SppPaths.required(localB)"));
        for (String name : WITHOUT_HELPER)
            assertFalse(name, method(rules, "  static void " + name + "(", "\n  }\n").contains("SppPaths"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            SpringTargetTest.verify(out);
            assertEquals(CASES, DateTimeTargetsTest.springSuiteTests(out, "racks"));
        }
    }

    @Test public void onTs() throws Exception {
        var source = temporary.newFolder("empty-first-local").toPath();
        try (var files = Files.list(fixture())) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve("empty-first-local-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String rules = Files.readString(output.resolve("src/rules.ts"));
        for (String name : WITH_HELPER)
            assertTrue(name, method(rules, "export function " + name + "(", "\n}\n").contains("requireParticipant($local_b)"));
        for (String name : WITHOUT_HELPER) {
            if (name.equals("putBlock")) continue; // a two-participant calculate is emitted inline in its scenario, not in rules.ts
            assertFalse(name, method(rules, "export function " + name + "(", "\n}\n").contains("requireParticipant"));
        }
        assertFalse(rules, rules.contains("$local_b!"));
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "empty-first-local", CASES);
    }

    /** A local bound through a projection (....tag.first) is not checked; a local bound from a plain .first of the same collection is. */
    @Test public void nativeDoesNotCheckALocalBoundThroughAProjection() throws Exception {
        Path source = Path.of("src", "test", "resources", "empty-first-projected").toAbsolutePath();
        Path output = temporary.newFolder().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "develop"});
        Path services = output.resolve("src/main/java/com/servpp/generated/racks/service");
        String first = Files.readString(services.resolve("SimpleReadFirst.java"));
        assertTrue(first, first.contains("com.servpp.service.runtime.ParticipantPaths.required($sppLocal_b)"));
        String projected = Files.readString(services.resolve("SimpleReadProjected.java"));
        assertTrue(projected, projected.contains("$sppLocal_t.getWeight()"));
        assertFalse(projected, projected.contains("ParticipantPaths"));
    }

    private static String upper(String name) { return Character.toUpperCase(name.charAt(0)) + name.substring(1); }

    /** The text of one generated function: from its signature to its closing line. */
    static String method(String text, String signature, String end) {
        int start = text.indexOf(signature);
        assertTrue(signature, start >= 0);
        int stop = text.indexOf(end, start);
        return text.substring(start, stop < 0 ? text.length() : stop);
    }
}
