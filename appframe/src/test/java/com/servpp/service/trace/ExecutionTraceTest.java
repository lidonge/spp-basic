package com.servpp.service.trace;

import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.GeneratedServiceKind;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.Test;
import static org.junit.Assert.*;

public class ExecutionTraceTest {
    private static final TraceSite.Provider SCENARIO = () -> new TraceSite("demo.scenario",
            GeneratedServiceKind.SCENARIO, "c2NlbmFyaW8uc3Bw 10 1", List.of(), false, ExecutionTraceTest.class);

    @Test public void disabledProductionTraceLogsOneLineForRejections() {
        var logger = Logger.getLogger("spp.invocations");
        var log = new ArrayList<String>();
        var handler = new Handler() {
            @Override public void publish(LogRecord record) { log.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        try {
            ExecutionTrace.scenario(SCENARIO, new Object[0], () -> {
                assertFalse(ExecutionTrace.enabled());
                assertNotNull(ExecutionTrace.id());
                BusinessChecks.recordRejection("MISSING_ACCOUNT");
                return null;
            });
            assertNull(ExecutionTrace.id());
            assertEquals(1, log.size());
            assertTrue(log.getFirst(), log.getFirst().startsWith("S++ failure: rejected MISSING_ACCOUNT  (trace "));
            assertFalse(log.getFirst(), log.getFirst().contains("\n"));
        } finally {
            BusinessChecks.restoreScenarioResult(null);
            logger.removeHandler(handler);
        }
    }

    @Test public void repeatedParticipantSnapshotsHaveBoundedRetention() {
        var participant = java.util.Collections.nCopies(8192, 1000L);
        try (var capture = ExecutionTrace.captureForTest()) {
            for (int i = 0; i < 64; i++) {
                try (var scope = ExecutionTrace.enter(SCENARIO.sppTraceSite(), new Object[]{participant})) {
                    // Each service sees the same collection at entry and exit.
                }
            }
            var trace = capture.trace();
            long retained = trace.steps().stream()
                    .filter(step -> step.facts().path("argument1").isArray()).count();
            assertTrue("retained snapshots: " + retained, retained <= 32);
            assertTrue(trace.truncated());
            assertEquals("truncated", trace.steps().getLast().type());
        }
    }

    @Test public void boundWorkersKeepTheirParentIdAndSubmissionOrder() throws Exception {
        try (var trace = ExecutionTrace.capture()) {
            ExecutionTrace.scenario(SCENARIO, new Object[0], () -> {
                Runnable first = ExecutionTrace.bind(() -> {
                    assertEquals(trace.trace().id(), ExecutionTrace.id());
                    ExecutionTrace.decision(true, "c2NlbmFyaW8uc3Bw 11 1", "branch", "first");
                });
                Runnable second = ExecutionTrace.bind(() ->
                        ExecutionTrace.decision(false, "c2NlbmFyaW8uc3Bw 12 1", "branch", "second"));
                try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
                    worker.submit(second).get();
                    worker.submit(first).get();
                    assertNull(worker.submit(ExecutionTrace::id).get());
                } catch (Exception failure) { throw new AssertionError(failure); }
                return null;
            });
            assertEquals(List.of("first", "second"), trace.trace().steps().stream()
                    .filter(step -> step.type().equals("branch")).map(step -> step.facts().path("expression").asText()).toList());
        }
        assertNull(ExecutionTrace.id());
    }
}
