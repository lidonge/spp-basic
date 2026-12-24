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
 * A single-valued participant that is not set, in the middle of a path read or written by a calculate or a check,
 * rejects PARTICIPANT_MISSING on native, Spring and TypeScript. One suite (src/test/resources/missing-participant,
 * parties.spptest) holds the cases: a path two or three participants deep, a read and a write, a check, a loop
 * variable; it also keeps what must not change: the last field of a path unset reads as no value, a != null test
 * guards a read, and a .first that selects nothing reads as no value. The generated code reads each middle link
 * through the helper and every other read (single field, test against null) as before.
 */
public class MissingParticipantTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static final Path FIXTURE = Path.of("src/test/resources/missing-participant").toAbsolutePath();
    static final int SUITE_TESTS = 12;

    private Path source() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("parties.spp", "parties.app", "parties.spptest")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        return source;
    }

    @Test public void nativeRejectsAMissingMiddleParticipant() throws Throwable {
        Path source = source();
        assertEquals(SUITE_TESTS, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("parties.spptest")));
    }

    @Test public void nativeReadsEachMiddleLinkThroughTheHelper() throws Exception {
        Path output = temporary.newFolder().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", source().toString(), "--output", output.toString(), "--environment", "testing"});
        Path services = output.resolve("src/main/java/com/servpp/generated/parties/service");
        String required = "com.servpp.service.runtime.ParticipantPaths.required";
        assertTrue(Files.readString(services.resolve("SimpleReadOwner.java")).contains(required + "(deal.getOwner()).getLevel()"));
        assertTrue(Files.readString(services.resolve("SimpleReadParent.java"))
                .contains(required + "(" + required + "(deal.getOwner()).getParent()).getLevel()"));
        String write = Files.readString(services.resolve("SimpleWriteParent.java"));
        assertTrue(write, write.contains(required + "(" + required + "(deal.getOwner()).getParent()).setLevel("));
        assertTrue(write, write.contains("beforeWrite(" + required + "(" + required + "(deal.getOwner()).getParent()), \"level\")"));
        // a single field, and a test against null, are read as before
        String guard = Files.readString(services.resolve("SimpleGuardOwner.java"));
        assertFalse(guard, guard.contains(required + "(deal)"));
        assertTrue(guard, guard.contains("(deal.getOwner() != null)"));
        // the loop variable's link and the .first chain
        assertTrue(Files.readString(services.resolve("SimpleLoopParent.java")).contains(required + "($sppLocal_o.getParent()).getLevel()"));
        assertFalse(Files.readString(services.resolve("SimpleFirstChain.java")).contains("ParticipantPaths"));
    }

    @Test public void springReadsEachMiddleLinkThroughTheHelper() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = source();
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        String rules = Files.readString(out.resolve("src/main/java/com/servpp/generated/parties/BusinessRules.java")).replaceAll("\\s+", "");
        assertTrue(rules, rules.contains("SppPaths.required(deal.getOwner()).getLevel()"));
        assertTrue(rules, rules.contains("SppPaths.required(SppPaths.required(deal.getOwner()).getParent()).getLevel()"));
        assertTrue(rules, rules.contains("SppPaths.required(SppPaths.required(deal.getOwner()).getParent()).setLevel("));
        assertTrue(rules, rules.contains("SppPaths.required(deal.getOwner()).setLevel("));
        assertTrue(rules, rules.contains("SppPaths.required(localO.getParent()).getLevel()"));
        assertFalse(rules, rules.contains("SppPaths.required(deal)"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            SpringTargetTest.verify(out);
            assertEquals(SUITE_TESTS, DateTimeTargetsTest.springSuiteTests(out, "parties"));
        }
    }

    @Test public void typeScriptReadsEachMiddleLinkThroughTheHelper() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source();
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        String rules = Files.readString(out.resolve("src/rules.ts")).replaceAll("\\s+", "");
        assertTrue(rules, rules.contains("requireParticipant(deal.owner).level"));
        assertTrue(rules, rules.contains("requireParticipant(requireParticipant(deal.owner).parent).level"));
        assertTrue(rules, rules.contains("requireParticipant(requireParticipant(deal.owner).parent).level="));
        assertTrue(rules, rules.contains("requireParticipant(deal.owner).level="));
        assertFalse(rules, rules.contains("deal.owner!."));
        assertFalse(rules, rules.contains("requireParticipant(deal)"));
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database == null) return;
        String log = DateTimeTargetsTest.runTs(out, "suite-parties", database, "UTC");
        assertTrue(log, log.replaceAll("\u001B\\[[0-9;]*m", "").matches("(?s).*Tests\\s+" + SUITE_TESTS + " passed.*"));
    }
}
