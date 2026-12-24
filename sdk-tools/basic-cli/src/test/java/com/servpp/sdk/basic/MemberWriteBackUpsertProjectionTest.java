package com.servpp.sdk.basic;

import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * mwb-upsert A5: the projection branch of an explicit APP {@code persist ... upsert} of a role
 * played by an entity (projectRole copy, writeBack copy=true) writes back the changed member on native; Spring and TS
 * refuse the projected role write at build time with their codes. Suite resources/member-upsert-projection.
 */
public class MemberWriteBackUpsertProjectionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-upsert-projection").toAbsolutePath(); }

    @Test public void aMemberChangedThroughAProjectedRoleUpsertIsStoredOnNative() throws Throwable {
        assertEquals(3, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    @Test public void springAndTsRefuseTheProjectedRoleUpsertWithTheirCodes() throws Exception {
        for (String target : new String[]{"spring-mybatis", "ts-nest"}) {
            Path out = temporary.newFolder().toPath().resolve(target);
            Exception failure = assertThrows(Exception.class, () -> Main.run(new String[]{"build", "--target", target,
                    "--source", fixture().toString(), "--environment", "develop", "--out", out.toString()}));
            String expected = target.startsWith("spring") ? "SPRING_TARGET_UNSUPPORTED" : "TS_TARGET_UNSUPPORTED";
            assertTrue(String.valueOf(failure), failure instanceof com.servpp.sdk.CompilationException);
            assertEquals(String.valueOf(failure), expected, ((com.servpp.sdk.CompilationException) failure).code());
        }
    }
}
