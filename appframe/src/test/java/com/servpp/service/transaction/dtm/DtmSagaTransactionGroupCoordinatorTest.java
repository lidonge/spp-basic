package com.servpp.service.transaction.dtm;

import static org.junit.Assert.*;

import com.servpp.service.scenario.IExecutor;
import com.servpp.service.transaction.SagaExecutionScope;
import com.servpp.service.transaction.SourceSagaStage;
import com.servpp.service.transaction.TransactionFailureHandling;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionOutcomes;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

/** Adapter tests against the official DTM server container (docker CLI); skipped when docker is unavailable. */
public class DtmSagaTransactionGroupCoordinatorTest {
    private static DtmServerFixture dtm;
    private static final SagaExecutionScope SCOPE = new SagaExecutionScope("settle", "serial-1");

    @BeforeClass public static void startDtm() throws Exception {
        Assume.assumeTrue("docker with the DTM image is required", DtmServerFixture.dockerAvailable());
        dtm = DtmServerFixture.start();
    }
    @AfterClass public static void stopDtm() { if (dtm != null) dtm.close(); }

    /** A source stage with observable forward and compensation effects. */
    static final class Stage implements SourceSagaStage {
        final String name; final TransactionMode mode; final boolean irreversible;
        final List<String> log;
        int failExecute, compensationFailures, executions, compensations, compensationAttempts;
        RuntimeException executeFailure;
        Runnable afterExecute = () -> { };
        Stage(String name, TransactionMode mode, boolean irreversible, List<String> log) {
            this.name = name; this.mode = mode; this.irreversible = irreversible; this.log = log;
        }
        public com.servpp.service.Service getService() { return null; }
        public TransactionMode getStageMode() { return mode; }
        public List<IExecutor> getStageCalls() { return List.of(); }
        public boolean isIrreversible() { return irreversible; }
        public void execute() {
            if (executeFailure != null) throw executeFailure;
            executions++; log.add("do:" + name); afterExecute.run();
        }
        public void compensate() {
            compensationAttempts++;
            if (compensationFailures-- > 0) throw new IllegalStateException("COMPENSATION_BUSY");
            compensations++; log.add("undo:" + name);
        }
        public String compensationEvidence() { return "stage:" + name; }
    }

    private Map<String, String> config(String callbackPort) {
        var config = new HashMap<String, String>();
        config.put("dtmServer", dtm.server());
        config.put("dtmCallbackHost", "host.docker.internal");
        config.put("dtmIngressPort", callbackPort);
        config.put("dtmRetryIntervalSeconds", "1");
        config.put("dtmRequestTimeoutSeconds", "10");
        config.put("dtmWaitMillis", "30000");
        return config;
    }

    private DtmSagaTransactionGroupCoordinator coordinator(DtmBranchStore store) {
        return new DtmSagaTransactionGroupCoordinator(config("0"), store);
    }

    @Test public void committedStagesRunOnceAndNothingIsCompensated() {
        var log = Collections.synchronizedList(new ArrayList<String>());
        var stages = List.<SourceSagaStage>of(new Stage("quantum", TransactionMode.QUANTUM, false, log),
                new Stage("rows", TransactionMode.SAGA, false, log), new Stage("notify", TransactionMode.SAGA, false, log));
        try (var coordinator = coordinator(new InMemoryDtmBranchStore())) {
            coordinator.executeSourceStages(SCOPE, stages);
        }
        assertEquals(List.of("do:quantum", "do:rows", "do:notify"), log);
    }

    @Test public void aRefusedStageCompensatesTheCommittedOnesInReverseAndRethrowsTheOriginalFailure() {
        var log = Collections.synchronizedList(new ArrayList<String>());
        var quantum = new Stage("quantum", TransactionMode.QUANTUM, false, log);
        var rows = new Stage("rows", TransactionMode.SAGA, false, log);
        var refused = new Stage("refused", TransactionMode.SAGA, false, log);
        var failure = new IllegalStateException("BOUND_REJECTED");
        refused.executeFailure = failure;
        try (var coordinator = coordinator(new InMemoryDtmBranchStore())) {
            var thrown = assertThrows(IllegalStateException.class,
                    () -> coordinator.executeSourceStages(SCOPE, List.of(quantum, rows, refused)));
            assertSame(failure, thrown);
        }
        assertEquals(List.of("do:quantum", "do:rows", "undo:rows", "undo:quantum"), log);
        assertEquals("a failed stage has nothing to undo", 0, refused.compensations);
        assertEquals(TransactionOutcomes.Outcome.UNREPORTED, TransactionOutcomes.outcome(failure));
    }

    @Test public void theFirstStageRefusedIsACleanRollback() {
        var log = Collections.synchronizedList(new ArrayList<String>());
        var first = new Stage("quantum", TransactionMode.QUANTUM, false, log);
        var failure = new IllegalStateException("QUANTUM_BOUND_REJECTED");
        first.executeFailure = failure;
        try (var coordinator = coordinator(new InMemoryDtmBranchStore())) {
            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> coordinator.executeSourceStages(SCOPE, List.of(first, new Stage("rows", TransactionMode.SAGA, false, log)))));
        }
        assertEquals(List.of(), log);
        assertEquals(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    @Test public void anIrreversibleStageIsNeverCompensated() {
        var log = Collections.synchronizedList(new ArrayList<String>());
        var local = new Stage("rows", TransactionMode.SAGA, false, log);
        var external = new Stage("vendor", TransactionMode.SAGA, true, log);
        var failing = new Stage("booking", TransactionMode.SAGA, false, log);
        failing.executeFailure = new IllegalStateException("BOOKING_REJECTED");
        try (var coordinator = coordinator(new InMemoryDtmBranchStore())) {
            assertThrows(IllegalStateException.class, () -> coordinator.executeSourceStages(SCOPE, List.of(local, external, failing)));
        }
        assertEquals(List.of("do:rows", "do:vendor", "undo:rows"), log);
        assertEquals(0, external.compensations);
        assertEquals(0, external.compensationAttempts);
    }

    @Test public void aCompensationThatFailsIsRetriedByDtmUntilItSucceedsAndRunsOnce() {
        var log = Collections.synchronizedList(new ArrayList<String>());
        var rows = new Stage("rows", TransactionMode.SAGA, false, log);
        rows.compensationFailures = 2;
        var failing = new Stage("booking", TransactionMode.SAGA, false, log);
        failing.executeFailure = new IllegalStateException("BOOKING_REJECTED");
        try (var coordinator = coordinator(new InMemoryDtmBranchStore())) {
            var thrown = assertThrows(IllegalStateException.class, () -> coordinator.executeSourceStages(SCOPE, List.of(rows, failing)));
            assertEquals("BOOKING_REJECTED", thrown.getMessage());
        }
        assertEquals(3, rows.compensationAttempts);
        assertEquals(1, rows.compensations);
        assertEquals(List.of("do:rows", "undo:rows"), log);
    }

    @Test public void replayedBranchCallsAreIdempotentThroughTheBarrier() throws Exception {
        var log = Collections.synchronizedList(new ArrayList<String>());
        var rows = new Stage("rows", TransactionMode.SAGA, false, log);
        var failing = new Stage("booking", TransactionMode.SAGA, false, log);
        failing.executeFailure = new IllegalStateException("BOOKING_REJECTED");
        try (var coordinator = coordinator(new InMemoryDtmBranchStore())) {
            assertThrows(IllegalStateException.class, () -> coordinator.executeSourceStages(SCOPE, List.of(rows, failing)));
            String gid = coordinator.lastGid();
            // The request is gone; DTM (or an operator) calls the branches again.
            assertEquals(200, call(coordinator, gid, 0, "compensate"));
            assertEquals(200, call(coordinator, gid, 0, "compensate"));
            assertEquals(200, call(coordinator, gid, 0, "action"));   // replay of a finished action
            assertEquals(409, call(coordinator, gid, 1, "action"));   // the failed action is not re-run
            assertEquals(200, call(coordinator, gid, 1, "compensate"));
        }
        assertEquals(1, rows.executions);
        assertEquals(1, rows.compensations);
        assertEquals(0, failing.executions);
    }

    @Test public void aLateActionAfterAnEmptyCompensationIsRefused() throws Exception {
        try (var coordinator = coordinator(new InMemoryDtmBranchStore())) {
            // compensation arrives for a branch whose action never ran: empty compensation, then the action is suspended
            assertEquals(200, call(coordinator, "unknown-gid", 3, "compensate"));
            assertEquals(409, call(coordinator, "unknown-gid", 3, "action"));
        }
    }

    @Test public void aCrashedRequestIsResumedByAnotherNodeFromThePersistedEvidence() throws Exception {
        String url = "jdbc:h2:mem:dtmresume" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        var store = new JdbcDtmBranchStore(url, "", "", "spp_dtm_branch", "CLOB");
        String port = Integer.toString(DtmServerFixture.freePort());
        var log = Collections.synchronizedList(new ArrayList<String>());
        var quantum = new Stage("quantum", TransactionMode.QUANTUM, false, log);
        var rows = new Stage("rows", TransactionMode.SAGA, false, log);
        var never = new Stage("never", TransactionMode.SAGA, false, log);
        var config = config(port);
        config.put("dtmWaitMillis", "1500");
        var first = new DtmSagaTransactionGroupCoordinator(config, store, evidence -> fail("first node must not compensate"));
        // The node dies once the second stage committed: its ingress disappears, its request gives up.
        rows.afterExecute = first::close;
        assertThrows(RuntimeException.class, () -> first.executeSourceStages(SCOPE, List.of(quantum, rows, never)));
        String gid = first.lastGid();
        var recovered = Collections.synchronizedList(new ArrayList<String>());
        try (var second = new DtmSagaTransactionGroupCoordinator(config(port), store, recovered::add)) {
            long deadline = System.currentTimeMillis() + 60_000;
            while (recovered.size() < 2 && System.currentTimeMillis() < deadline) Thread.sleep(200);
            assertEquals("DTM resumed the saga on the new node, newest stage first",
                    List.of("stage:rows", "stage:quantum"), List.copyOf(recovered));
            Thread.sleep(2500);
            assertEquals("no duplicate compensation", 2, recovered.size());
        }
        assertEquals(0, never.executions);
        assertEquals(0, quantum.compensations + rows.compensations);
        assertEquals(DtmBranchStore.DONE, store.state(gid, "0", "compensate").orElseThrow());
        assertEquals(DtmBranchStore.DONE, store.state(gid, "1", "compensate").orElseThrow());
    }

    @Test public void anUnknownOutcomeStopsTheSagaWithoutCompensatingAnything() throws Exception {
        var log = Collections.synchronizedList(new ArrayList<String>());
        var rows = new Stage("rows", TransactionMode.SAGA, false, log);
        var uncertain = new Stage("quantum-service", TransactionMode.SAGA, false, log);
        var failure = new IllegalStateException("QSERVICE_TIMEOUT");
        TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.UNKNOWN);
        uncertain.executeFailure = failure;
        var config = config("0");
        config.put("dtmWaitMillis", "8000");
        try (var coordinator = new DtmSagaTransactionGroupCoordinator(config, new InMemoryDtmBranchStore())) {
            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> coordinator.executeSourceStages(SCOPE, List.of(rows, uncertain))));
            Thread.sleep(3000);
        }
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals(List.of("do:rows"), log);
    }

    private static int call(DtmSagaTransactionGroupCoordinator coordinator, String gid, int stage, String op) throws Exception {
        String base = coordinator.callbackBase().replace("host.docker.internal", "127.0.0.1");
        var request = HttpRequest.newBuilder(URI.create(base + stage + "?gid=" + gid + "&branch_id=0" + stage + "&op=" + op + "&trans_type=saga"))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
