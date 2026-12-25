package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * The same cases as MemberWriteBackUpsertTest on the default member table (no APP member table, so the row is
 * keyed by owner and member key): an upsert that hits an existing owner writes back the changed members loaded in the
 * call, one that inserts the owner stores the members the request carries. Shared suite resources/member-upsert-scoped (native, spring-mybatis, ts-nest).
 */
public class MemberWriteBackUpsertScopedTest {
    /** The cases of resources/member-upsert-scoped/racks.spptest. */
    static final int CASES = 13;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-upsert-scoped").toAbsolutePath(); }

    @Test public void upsertOnAnExistingOwnerWritesBackChangedMembersOnNative() throws Throwable {
        assertEquals(CASES, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    @Test public void upsertOnAnExistingOwnerWritesBackChangedMembersOnSpring() throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--tests", fixture().toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
    }

    @Test public void upsertOnAnExistingOwnerWritesBackChangedMembersOnTs() throws Exception {
        var source = temporary.newFolder("member-upsert-scoped").toPath();
        try (var files = Files.list(fixture())) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve("member-upsert-scoped-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "member-upsert-scoped", CASES);
    }
}
