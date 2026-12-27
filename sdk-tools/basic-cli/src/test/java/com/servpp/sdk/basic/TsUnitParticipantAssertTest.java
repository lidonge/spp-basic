package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A unit-test assertion on a field of a participant (expect quote.total == 2.85) builds and runs on ts-nest. */
public class TsUnitParticipantAssertTest {
    private static final String CASE = "A calculate leaves its totals in the output participant";

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path build() throws Exception {
        return build("unit-array", "bands.spp", "bands.app", "participant-assert.spptest");
    }

    private Path build(String directory, String... files) throws Exception {
        Path resources = Path.of("src", "test", "resources", directory).toAbsolutePath();
        Path source = temporary.newFolder("source").toPath();
        for (String name : files)
            Files.copy(resources.resolve(name), source.resolve(name));
        Path output = temporary.newFolder().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "testing"});
        return output;
    }

    @Test public void theAssertionReadsTheParticipantAfterTheRuleRan() throws Exception {
        Path output = build();
        String suite = Files.readString(Files.list(output.resolve("test")).filter(file -> file.getFileName().toString().endsWith(".test.ts"))
                .findFirst().orElseThrow());
        assertTrue(suite, suite.contains("t.participant($p1, \"total\")"));
        assertTrue(suite, suite.contains("t.participant($p0, \"size\")"));
    }

    @Test public void theAssertionPassesOnPostgres() throws Exception {
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        var results = UnitTechKeyTsTest.run(build(), url);
        assertEquals(results.toString(), Map.of(CASE, new UnitTechKeyTsTest.Outcome("passed", "")), results);
    }

    @Test public void aDateTimeFieldIsComparedAsTextAndAMissingPathReadsNullOnPostgres() throws Exception {
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        Path output = build("unit-participant", "stamps.spp", "stamps.app", "participant-datetime.spptest");
        String suite = Files.readString(Files.list(output.resolve("test")).filter(file -> file.getFileName().toString().endsWith(".test.ts"))
                .findFirst().orElseThrow());
        assertTrue(suite, suite.contains("instantText(value as number))(t.participant($p1, \"at\"))"));
        assertTrue(suite, suite.contains("instantText(value as number))(t.participant($p1, \"times[0]\"))"));
        assertTrue(suite, suite.contains("t.participant($p1, \"inner.when\")"));
        if (url == null) return;
        var results = UnitTechKeyTsTest.run(output, url);
        assertEquals(results.toString(), 6, results.size());
        results.forEach((name, outcome) -> {
            boolean red = name.startsWith("Different from its own text");
            assertEquals(name + ": " + outcome, red ? "failed" : "passed", outcome.status());
        });
    }
}
