package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * An APP explicit {@code persist ... upsert} that hits an existing owner row writes
 * back the changed existing members exactly like the built-in update (same transaction, member row check) and stores
 * none of the members the request carries; one that inserts the owner stores the members the request carries like the
 * built-in insert. {@code insertIfAbsent} that hits an existing owner row writes nothing, members included. Shared suite:
 * resources/member-upsert (native, spring-mybatis, ts-nest).
 */
public class MemberWriteBackUpsertTest {
    /** The cases of resources/member-upsert/racks.spptest. */
    static final int CASES = 14;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-upsert").toAbsolutePath(); }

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
        var source = temporary.newFolder("member-upsert").toPath();
        try (var files = Files.list(fixture())) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve("member-upsert-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "member-upsert", CASES);
    }
}
