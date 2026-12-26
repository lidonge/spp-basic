package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * ts-nest: a leg joins the lock only under the guards of the transfers that use it, so a skipped transfer needs no
 * identified player. The emitted code is always checked; the emitted project's suites run against PostgreSQL when
 * SPP_TS_TEST_DATABASE_URL names a database (Node 22 or later on the PATH).
 */
public class TsSkippedTransferTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path emit(String fixture, String... files) throws Exception {
        var source = temporary.newFolder(fixture).toPath();
        var resources = Path.of("src", "test", "resources", fixture).toAbsolutePath();
        for (String name : files) Files.copy(resources.resolve(name), source.resolve(name));
        var output = temporary.getRoot().toPath().resolve(fixture + "-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) run(output, url);
        return output;
    }

    private static String service(Path output) throws Exception {
        return Files.readString(output.resolve("src/service.ts"));
    }

    @Test public void skippedTransferNeedsNoIdentifiedPlayer() throws Exception {
        var output = emit("take-quantum-skip", "model.spp", "ledger.app", "ledger.phy", "ledger.spptest");
        String code = service(output);
        assertTrue(code, code.contains("$legs.push($leg0);") && code.contains("$legs.push($leg1);"));
        assertTrue(code, Pattern.compile("if \\(.*\\) \\$legs\\.push\\(\\$leg2\\);").matcher(code).find());
        assertTrue(Files.readString(output.resolve("src/rules.ts")).contains("\"cash\": $source.cash"));
    }

    /** The guard reads a quantum position the update does not transfer; it compiles only under the migration flag. */
    @Test public void guardOnABalanceDecidesAfterTheLock() throws Exception {
        String flag = "spp.rule.QUANTUM_AMOUNT_READS_POSITION", previous = System.setProperty(flag, "warning");
        try {
            var code = service(emit("skipped-quantum-guard", "pool.spp", "pool.app", "pool.phy", "pool.spptest"));
            assertTrue(code, code.contains("identified($leg"));
        } finally {
            if (previous == null) System.clearProperty(flag); else System.setProperty(flag, previous);
        }
    }

    @Test public void compositeKeyPlayersLookLockAndSettle() throws Exception {
        var code = service(emit("skipped-composite-key", "pool.spp", "pool.app", "pool.phy", "pool.spptest", "settle.spptest"));
        assertTrue(code, code.contains("keyColumns: [\"UID\", \"SLOT\"]") && code.contains("key: [side.uid, side.slot]"));
        assertTrue(code, Pattern.compile("if \\(.*\\) \\$legs\\.push\\(\\$leg2\\);").matcher(code).find());
    }

    private void run(Path project, String url) throws Exception {
        // The emitted modules import ../<domain>/..., so a folder of the domain's name sits beside src.
        var matcher = Pattern.compile("from '\\.\\./([A-Za-z0-9_]+)/model'").matcher(service(project));
        if (matcher.find()) {
            Path domain = project.resolve(matcher.group(1));
            if (!Files.exists(domain)) Files.createSymbolicLink(domain, Path.of("src"));
        }
        Path log = project.resolve("run.log");
        for (var command : List.of(List.of("npm", "install", "--no-audit", "--no-fund"),
                List.of("./node_modules/.bin/tsc", "--noEmit", "--rootDir", "."), List.of("npx", "vitest", "run"))) {
            var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            builder.environment().put("DATABASE_URL", url);
            var process = builder.start();
            assertTrue("timed out: " + command, process.waitFor(5, TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
    }
}
