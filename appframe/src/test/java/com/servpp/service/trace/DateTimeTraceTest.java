package com.servpp.service.trace;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DateTimeTraceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void M23_traceWritesCanonicalDateTimeFacts() throws Exception {
        var path = temporary.newFile().toPath();
        var facts = SppTrace.JSON.valueToTree(Map.of("times", Arrays.asList(
                Instant.parse("2026-12-10T09:00:00.125Z"), Instant.parse("2026-12-10T09:00:00Z"),
                Instant.parse("1969-12-31T23:59:58.875Z"), null)));
        new SppTrace(1, "snapshot", List.of(new SppTrace.Step("reply", "read", "scenario", "", facts))).write(path);
        var times = SppTrace.read(path).steps().getFirst().facts().path("times");
        assertEquals("2026-12-10T09:00:00.125Z", times.get(0).textValue());
        assertEquals("2026-12-10T09:00:00.000Z", times.get(1).textValue());
        assertEquals("1969-12-31T23:59:58.875Z", times.get(2).textValue());
        assertTrue(times.get(3).isNull());
    }

    @Test public void M23_traceReadsTheOldIsoTextWithoutChangingTheRecordedFacts() throws Exception {
        var path = temporary.newFile().toPath();
        java.nio.file.Files.writeString(path, """
                {"version":1,"id":"old","steps":[{"type":"reply","service":"read","kind":"scenario",
                  "location":"","facts":{"at":"2026-12-10T09:00:00Z"}}]}
                """);
        assertEquals("2026-12-10T09:00:00Z", SppTrace.read(path).steps().getFirst().facts().path("at").textValue());
    }
}
