package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The unit-test array given on ts-nest (PostgreSQL via SPP_TS_TEST_DATABASE_URL; suite resources/unit-array). */
public class UnitArrayGivenTsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path build(String suite) throws Exception {
        Path resources = Path.of("src", "test", "resources", "unit-array").toAbsolutePath();
        Path source = temporary.newFolder(suite.replace(".spptest", "")).toPath();
        for (String name : List.of("bands.spp", "bands.app", suite)) Files.copy(resources.resolve(name), source.resolve(name));
        Path output = temporary.newFolder().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "testing"});
        return output;
    }

    @Test public void aCheckSeesTheNumberOfGivenElementsOnTypeScript() throws Exception {
        Path project = build("array-check.spptest");
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        var matcher = Pattern.compile("from '\\.\\./([A-Za-z0-9_]+)/model'").matcher(Files.readString(project.resolve("src/service.ts")));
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
        String text = Files.readString(log);
        text.lines().filter(line -> line.contains("Tests") && line.contains("passed"))
                .forEach(line -> System.out.println("[unit-array ts-nest on PostgreSQL] " + line.replaceAll("\u001B\\[[0-9;]*m", "").strip()));
        assertTrue(text, text.contains("3 passed"));
    }

    @Test public void anObjectForACollectionParticipantAndAnArrayForAScalarOneAreRefusedOnTypeScript() {
        var object = assertThrows(Exception.class, () -> build("object-for-collection.spptest"));
        assertTrue(object.toString(), object.toString().contains("participant bands is a collection: use [ ... ]"));
        var scalar = assertThrows(Exception.class, () -> build("array-for-scalar.spptest"));
        assertTrue(scalar.toString(), scalar.toString().contains("participant quote is not a collection"));
    }
}
