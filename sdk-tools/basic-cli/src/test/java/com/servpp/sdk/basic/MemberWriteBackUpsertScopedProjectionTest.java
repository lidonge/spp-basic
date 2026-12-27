package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The projection upsert of MemberWriteBackUpsertProjectionTest on the default member table (row keyed by owner and member
 * key): the copy's changed member is found by its owner-scoped identity and written back on native. Suite
 * resources/member-upsert-scoped-projection.
 */
public class MemberWriteBackUpsertScopedProjectionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-upsert-scoped-projection").toAbsolutePath(); }

    @Test public void projectedInsertIfAbsentRefusesRequestMembersOnEveryTarget() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String file : new String[]{"racks.spp", "racks.phy"}) Files.copy(fixture().resolve(file), source.resolve(file));
        Files.writeString(source.resolve("racks.app"), Files.readString(fixture().resolve("racks.app"))
                .replace("persist slot upsert", "persist slot insertIfAbsent"));
        MemberWriteBackUpsertProjectionTest.assertRequestMembersRefused(temporary, source, "insertIfAbsent");
    }

    @Test public void projectedUpsertRefusesRequestMembersOnEveryTarget() throws Exception {
        MemberWriteBackUpsertProjectionTest.assertRequestMembersRefused(temporary, fixture(), "upsert");
    }

    @Test public void aMemberChangedThroughAProjectedRoleUpsertIsStoredOnNative() throws Throwable {
        Path source = MemberWriteBackUpsertProjectionTest.loadedOnly(temporary, fixture());
        assertEquals(1, FailRestoreNativeTest.runNativeSuite(temporary, source, fixture().resolve("racks.spptest")));
    }

    @Test public void springAndTsRefuseTheProjectedRoleUpsertWithTheirCodes() throws Exception {
        Path source = MemberWriteBackUpsertProjectionTest.loadedOnly(temporary, fixture());
        for (String target : new String[]{"spring-mybatis", "ts-nest"}) {
            Path out = temporary.newFolder().toPath().resolve(target);
            Exception failure = assertThrows(Exception.class, () -> Main.run(new String[]{"build", "--target", target,
                    "--source", source.toString(), "--environment", "develop", "--out", out.toString()}));
            String expected = target.startsWith("spring") ? "SPRING_TARGET_UNSUPPORTED" : "TS_TARGET_UNSUPPORTED";
            assertTrue(String.valueOf(failure), failure instanceof com.servpp.sdk.CompilationException);
            assertEquals(String.valueOf(failure), expected, ((com.servpp.sdk.CompilationException) failure).code());
        }
    }
}
