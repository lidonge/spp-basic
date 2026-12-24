package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * Defect member-writeback (L-1223-member-writeback), T9: the member suites rerun with the APP read-cache key on the member
 * table give the same results (S3: APP optimisations never change SPP results). A member write-back is a write exit of the
 * member table's cache (A-591, A-594): the read after commit sees the written value, and the written image is not cached.
 */
public class MemberWriteBackReadCacheTest {
    /** The provider: the shared caffeine cache on the generated targets; native here has the invocation cache (A-450, no appframe-cache on this classpath). */
    private static String cachedMembers(String provider) {
        return "\ntables roles { table SPP_BLOCK(Block) { readCache: " + provider + "; primarykey(Block.blockNo); } }\n";
    }
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path cached(String fixture) throws Exception {
        return cached(fixture, "caffeine");
    }

    private Path cached(String fixture, String provider) throws Exception {
        var source = temporary.newFolder(fixture).toPath();
        try (var files = Files.list(Path.of("src", "test", "resources", fixture).toAbsolutePath())) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        // A fixture that already declares the member table gets the key on that declaration.
        var app = source.resolve("racks.app");
        String declared = "table SPP_BLOCK(Block) {";
        String text = Files.readString(app);
        if (text.contains(declared)) Files.writeString(app, text.replace(declared, declared + " readCache: " + provider + ";"));
        else Files.writeString(app, cachedMembers(provider), StandardOpenOption.APPEND);
        return source;
    }

    private void spring(Path source, String label) throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            SpringTargetTest.verify(out);
            Files.readString(out.resolve("verify.log")).lines()
                    .filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                    .forEach(line -> System.out.println("[" + label + " read-cached spring-mybatis] " + line));
        }
    }

    @Test public void probeWithCachedMembersOnNative() throws Throwable {
        var source = cached("member-update-probe", "invocation");
        assertEquals(MemberUpdateProbeSpringTest.CASES, FailRestoreNativeTest.runNativeSuite(temporary, source, source.resolve("racks.spptest")));
    }

    @Test public void probeWithCachedMembersOnSpring() throws Exception {
        spring(cached("member-update-probe"), "member-update-probe");
    }

    @Test public void probeWithCachedMembersOnTypeScript() throws Exception {
        var source = cached("member-update-probe");
        var output = temporary.getRoot().toPath().resolve("member-update-probe-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "member-update-probe read-cached", MemberUpdateProbeSpringTest.CASES);
    }

    @Test public void failBlockOverCachedMembersOnNative() throws Throwable {
        var source = cached("fail-restore-stored", "invocation");
        assertEquals(4, FailRestoreNativeTest.runNativeSuite(temporary, source, source.resolve("racks.spptest")));
    }

    @Test public void failBlockOverCachedMembersOnSpring() throws Exception {
        spring(cached("fail-restore-stored"), "fail-restore-stored");
    }
}
