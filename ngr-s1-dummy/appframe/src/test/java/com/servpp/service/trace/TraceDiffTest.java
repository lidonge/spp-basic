package com.servpp.service.trace;

import java.nio.file.Files;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class TraceDiffTest {
    @Test public void alignsStepsAndFindsTheFirstDifferentBusinessValue() throws Exception {
        var before = step("enter", "{\"account\":{\"balance\":100.00,\"id\":\"A1\"}}");
        var same = step("enter", "{\"account\":{\"id\":\"A1\",\"balance\":100}}");
        var passed = step("require", "{\"expression\":\"require(account.balance >= request.amount)\",\"passed\":true}");
        var failed = step("require", "{\"expression\":\"require(account.balance >= request.amount)\",\"passed\":false}");
        var expected = new SppTrace(1, "a", List.of(before, passed));
        var actual = new SppTrace(1, "b", List.of(same, failed, step("exit", "{}")));
        var difference = TraceDiff.first(expected, actual).orElseThrow();
        assertEquals(2, difference.step());
        assertEquals("passed", difference.field());
        assertEquals("true", difference.expected());
        assertEquals("false", difference.actual());
        assertTrue(difference.format().contains("atomic.spp:4"));

        var path = Files.createTempFile("spp-trace", ".spptrace.json");
        try {
            expected.write(path);
            assertTrue(TraceDiff.first(expected, SppTrace.read(path)).isEmpty());
        } finally { Files.delete(path); }
    }

    @Test public void reportsBranchFieldTransferQueryAndMissingSteps() throws Exception {
        assertDifference("branch", "{\"passed\":true}", "{\"passed\":false}", "passed");
        assertDifference("exit", "{\"account\":{\"balance\":20}}", "{\"account\":{\"balance\":17}}", "account.balance");
        assertDifference("transfer", "{\"amount\":1,\"toAfter\":3}", "{\"amount\":2,\"toAfter\":4}", "amount");
        assertDifference("query", "{\"keys\":[\"A1\"],\"rows\":1}", "{\"keys\":[\"A1\"],\"rows\":0}", "rows");
        assertDifference("query", "{\"keys\":[\"A1\"],\"rows\":1}", "{\"keys\":[\"A2\"],\"rows\":1}", "keys[0]");

        var enter = step("enter", "{}");
        var query = step("query", "{}");
        var exit = step("exit", "{}");
        var extra = TraceDiff.first(new SppTrace(1, "a", List.of(enter, exit)),
                new SppTrace(1, "b", List.of(enter, query, exit))).orElseThrow();
        assertEquals(2, extra.step());
        assertEquals("<no step>", extra.expected());
        assertEquals("query demo.atomic at atomic.spp:4", extra.actual());
    }

    private static void assertDifference(String type, String expected, String actual, String field) throws Exception {
        var left = new SppTrace(1, "a", List.of(step(type, expected)));
        var right = new SppTrace(1, "b", List.of(step(type, actual)));
        assertEquals(field, TraceDiff.first(left, right).orElseThrow().field());
    }

    private static SppTrace.Step step(String type, String facts) throws Exception {
        return new SppTrace.Step(type, "demo.atomic", "ATOMIC_CHECK", "atomic.spp:4", SppTrace.JSON.readTree(facts));
    }
}
