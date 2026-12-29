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

    @Test public void unitOnlyRulesBringTheirOwnHelpers() throws Exception {
        Path source = temporary.newFolder("clocks").toPath();
        Files.writeString(source.resolve("clocks.spp"), """
                domain clocks;
                Role Owner { long level; }
                Contract Stamp short stamp { String start; String finish; boolean before; Owner owner; }
                atomic calculate compare(Stamp) { stamp.before = DateTime(stamp.start) < DateTime(stamp.finish); }
                atomic calculate inspectOwner(Stamp) { stamp.before = stamp.owner.level > 0; }
                atomic calculate touch(Stamp) { stamp.before = false; }
                Scenario compareStamp(Stamp) { touch; }
                """);
        Files.writeString(source.resolve("clocks.app"), """
                domain clocks;
                application clocksApp { environment develop { deploy clocks; } }
                scope { local { compareStamp; } }
                """);
        Files.writeString(source.resolve("clocks.spptest"), """
                domain clocks;
                application clocksApp;
                unit test "compare two UTC instants" for compare {
                    given stamp { start = "2026-12-10T10:00:00Z"; finish = "2026-12-10T10:00:01Z" };
                    expect accepted;
                    expect stamp.before == true;
                }
                unit test "read a missing owner" for inspectOwner {
                    given stamp { before = false };
                    expect rejected PARTICIPANT_MISSING;
                }
                """);
        Path output = temporary.newFolder().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "clocks", 2);
        assertTrue(Files.exists(output.resolve("src/datetimes.ts")));
        assertTrue(Files.exists(output.resolve("src/paths.ts")));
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
