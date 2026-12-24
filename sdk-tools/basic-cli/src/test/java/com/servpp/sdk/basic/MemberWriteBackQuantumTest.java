package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * Defect member-writeback (L-1223-member-writeback), T8: a member with a quantum fact. The owner's update writes back the
 * changed ordinary fact; the quantum position stays what the transfer made it (quantum columns are never in the write).
 * Suite resources/member-update-quantum on native, spring-mybatis (verified project) and ts-nest (PostgreSQL when
 * SPP_TS_TEST_DATABASE_URL is set). A direct assignment to a member's quantum fact in a calculate stays a compile error.
 */
public class MemberWriteBackQuantumTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-update-quantum").toAbsolutePath(); }

    @Test public void quantumMemberOrdinaryFactIsWrittenBackOnNative() throws Throwable {
        assertEquals(1, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("hold.spptest")));
    }

    @Test public void quantumMemberOrdinaryFactIsWrittenBackOnSpring() throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--tests", fixture().toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            SpringTargetTest.verify(out);
            Files.readString(out.resolve("verify.log")).lines()
                    .filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                    .forEach(line -> System.out.println("[member-update-quantum spring-mybatis] " + line));
        }
    }

    @Test public void quantumMemberOrdinaryFactIsWrittenBackOnTypeScript() throws Exception {
        var source = temporary.newFolder("member-update-quantum").toPath();
        try (var files = Files.list(fixture())) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve("member-update-quantum-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "member-update-quantum", 1);
    }

    @Test public void assigningAMemberQuantumFactInACalculateIsStillRejected() throws Exception {
        var source = temporary.newFolder("assign").toPath();
        for (String name : new String[]{"hold.app", "hold.phy"}) Files.copy(fixture().resolve(name), source.resolve(name));
        Files.writeString(source.resolve("hold.spp"), Files.readString(fixture().resolve("hold.spp"))
                .replace("h.note = request.note;", "h.reserved = request.note;"));
        var output = temporary.getRoot().toPath().resolve("assign-native");
        // The unchanged fixture generates (the native case above); the one changed line is refused (P0-a, "Quantum
        // assignment is forbidden"), a compile error, not a write-back concern.
        assertThrows(Exception.class, () -> Main.run(new String[]{"generate", "--source", source.toString(),
                "--output", output.toString(), "--environment", "develop"}));
    }
}
