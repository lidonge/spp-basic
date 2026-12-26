package com.servpp.sdk.basic;

import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * Defect member-writeback on the same-domain played-role update: the role's built-in
 * update writes a copy of its player, and the copy's changed members reach the player's member views. Spring and TS refuse this program at build time (an error, not a lost write). Suite: resources/member-update-role.
 */
public class MemberWriteBackRoleTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture() { return Path.of("src", "test", "resources", "member-update-role").toAbsolutePath(); }

    @Test public void aMemberChangedThroughAPlayedRoleIsStoredOnTheNativeTarget() throws Throwable {
        assertEquals(2, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    /** The played-role write-back on a member table with APP concurrency: snapshot leaves no stale mirror row (alternating with repository updates). */
    @Test public void aPlayedRoleWriteBackOnASnapshotMemberTableAlternatesWithRepositoryUpdatesOnNative() throws Throwable {
        Path snapshot = Path.of("src", "test", "resources", "member-update-role-snapshot").toAbsolutePath();
        assertEquals(1, FailRestoreNativeTest.runNativeSuite(temporary, snapshot, snapshot.resolve("racks.spptest")));
    }

    @Test public void springAndTsRefuseThePlayedRoleUpdateAtBuildTime() throws Throwable {
        for (String target : new String[]{"spring-mybatis", "ts-nest"}) {
            var out = temporary.newFolder().toPath().resolve(target);
            Exception failure = assertThrows(target, Exception.class, () -> Main.run(new String[]{"build", "--target", target,
                    "--source", fixture().toString(), "--out", out.toString(), "--environment", "develop"}));
            assertEquals(String.valueOf(failure), target.startsWith("spring") ? "SPRING_TARGET_UNSUPPORTED" : "TS_TARGET_UNSUPPORTED",
                    ((com.servpp.sdk.CompilationException) failure).code());
        }
    }
}
