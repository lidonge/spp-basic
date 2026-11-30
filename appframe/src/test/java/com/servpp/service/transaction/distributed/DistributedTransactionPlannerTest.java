package com.servpp.service.transaction.distributed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.distributed.DistributedTransactionCoordinator.Recovery;
import com.servpp.service.transaction.distributed.DistributedTransactionCoordinator.DistributedTransactionFailed;
import com.servpp.service.transaction.distributed.TransactionEngineProvider.CommitOutcomeUnknownException;
import com.servpp.service.transaction.distributed.DistributedTransactionPlanner.Shape;
import com.servpp.service.transaction.distributed.DistributedTransactionPlanner.Topology;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class DistributedTransactionPlannerTest {
    /** Stand-in for Seata's TM API: just enough for the reflective adapter. */
    public static class FakeGlobalTransactionContext {
        public static final List<String> LOG = new ArrayList<>();
        public static boolean commitFails;
        public static FakeGlobalTransactionContext getCurrentOrCreate() { return new FakeGlobalTransactionContext(); }
        public void begin(int timeout, String name) { LOG.add("begin:" + name); }
        public String getXid() { return "xid-1"; }
        public void commit() { LOG.add("commit"); if (commitFails) throw new IllegalStateException("tc unreachable"); }
        public void rollback() { LOG.add("rollback"); }
    }

    private final List<String> events = new ArrayList<>();
    private boolean engineBeginFails, rollbackFails;

    private final TransactionEngineProvider engine = new TransactionEngineProvider() {
        public String name() { return "stub"; }
        public Set<Capability> capabilities() { return Set.of(Capability.AT); }
        public GlobalTransaction beginAt(String key, long timeout) {
            if (engineBeginFails) throw new IllegalStateException("TC_DOWN");
            events.add("begin");
            return new GlobalTransaction() {
                public String xid() { return "x"; }
                public void commit() { events.add("commit"); }
                public void rollback() { events.add("rollback"); if (rollbackFails) throw new IllegalStateException("ROLLBACK_FAILED"); }
            };
        }
    };
    private final List<String> recovery = new ArrayList<>();

    private void run(Runnable rows) {
        DistributedTransactionCoordinator.run("K-1", engine, 1000, () -> events.add("settle"), () -> events.add("reverse"), rows,
                (key, reason, cause) -> recovery.add(reason));
    }

    @Test public void planChoosesTheShapeFromModeAndTopology() {
        assertEquals(Shape.ONE_LOCAL_TRANSACTION, DistributedTransactionPlanner.plan(new Topology(TransactionMode.LOCAL, true, true, false)));
        assertEquals(Shape.WRITES_ONLY_LOCAL, DistributedTransactionPlanner.plan(new Topology(TransactionMode.LOCAL, false, true, false)));
        assertEquals(Shape.QUANTUM_THEN_WRITES, DistributedTransactionPlanner.plan(new Topology(TransactionMode.SAGA, true, true, false)));
        assertEquals(Shape.QUANTUM_THEN_AT_WRITES, DistributedTransactionPlanner.plan(new Topology(TransactionMode.SAGA, true, false, true)));
        assertEquals(Shape.WRITES_ONLY_AT, DistributedTransactionPlanner.plan(new Topology(TransactionMode.SAGA, false, false, true)));
        assertEquals("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE", assertThrows(IllegalStateException.class,
                () -> DistributedTransactionPlanner.plan(new Topology(TransactionMode.LOCAL, true, false, true))).getMessage());
        assertEquals("DISTRIBUTED_REQUIRES_AT_ENGINE", assertThrows(IllegalStateException.class,
                () -> DistributedTransactionPlanner.plan(new Topology(TransactionMode.SAGA, true, false, false))).getMessage());
        assertEquals("DISTRIBUTED_MODE_UNSUPPORTED: TCC", assertThrows(IllegalStateException.class,
                () -> DistributedTransactionPlanner.plan(new Topology(TransactionMode.TCC, true, true, true))).getMessage());
    }

    @Test public void quantumSettlesFirstThenTheRowsCommitAsOneGlobalTransaction() {
        run(() -> events.add("rows"));
        assertEquals(List.of("settle", "begin", "rows", "commit"), events);
        assertTrue(recovery.isEmpty());
    }

    @Test public void aRowFailureRollsTheGlobalTransactionBackAndReversesTheQuantum() {
        var failure = assertThrows(DistributedTransactionFailed.class, () -> run(() -> { throw new IllegalStateException("ROW_FAILED"); }));
        assertEquals(Recovery.REVERSED, failure.recovery());
        assertEquals("ROW_FAILED", failure.getCause().getMessage());
        assertEquals(List.of("settle", "begin", "rollback", "reverse"), events);
    }

    @Test public void aQuantumRefusalLeavesNothingToUndo() {
        var refused = assertThrows(IllegalStateException.class, () -> DistributedTransactionCoordinator.run("K-1", engine, 1000,
                () -> { throw new IllegalStateException("QUANTUM_BOUND_REJECTED"); }, () -> events.add("reverse"),
                () -> events.add("rows"), (k, r, c) -> recovery.add(r)));
        assertEquals("QUANTUM_BOUND_REJECTED", refused.getMessage());
        assertEquals(List.of(), events);
    }

    @Test public void anEngineThatCannotBeginStillReversesTheQuantum() {
        engineBeginFails = true;
        var failure = assertThrows(DistributedTransactionFailed.class, () -> run(() -> events.add("rows")));
        assertEquals(Recovery.REVERSED, failure.recovery());
        assertEquals(List.of("settle", "reverse"), events);
    }

    @Test public void anUnknownCommitOutcomeNeverReversesTheQuantum() {
        var unknown = new TransactionEngineProvider() {
            public String name() { return "unknown"; }
            public Set<Capability> capabilities() { return Set.of(Capability.AT); }
            public GlobalTransaction beginAt(String key, long timeout) {
                return new GlobalTransaction() {
                    public String xid() { return "x"; }
                    public void commit() { throw new CommitOutcomeUnknownException("lost", null); }
                    public void rollback() { events.add("rollback"); }
                };
            }
        };
        var result = assertThrows(DistributedTransactionFailed.class, () -> DistributedTransactionCoordinator.run("K-2", unknown, 1000,
                () -> events.add("settle"), () -> events.add("reverse"), () -> events.add("rows"), (k, r, c) -> recovery.add(r)));
        assertEquals(Recovery.RECOVERY_REQUIRED, result.recovery());
        assertEquals(List.of("settle", "rows"), events);
        assertEquals(List.of("AT_COMMIT_OUTCOME_UNKNOWN"), recovery);
    }

    @Test public void aFailedRollbackOrReversalStopsForRecovery() {
        rollbackFails = true;
        var failure = assertThrows(DistributedTransactionFailed.class, () -> run(() -> { throw new IllegalStateException("ROW_FAILED"); }));
        assertEquals(Recovery.RECOVERY_REQUIRED, failure.recovery());
        assertEquals(List.of("AT_ROLLBACK_FAILED"), recovery);
        assertEquals(List.of("settle", "begin", "rollback"), events);
        events.clear(); recovery.clear(); rollbackFails = false;
        var reversal = assertThrows(DistributedTransactionFailed.class, () -> DistributedTransactionCoordinator.run("K-3", engine, 1000,
                () -> events.add("settle"), () -> { throw new IllegalStateException("QSERVICE_DOWN"); },
                () -> { throw new IllegalStateException("ROW_FAILED"); }, (k, r, c) -> recovery.add(r)));
        assertEquals(Recovery.RECOVERY_REQUIRED, reversal.recovery());
        assertEquals(List.of("QUANTUM_REVERSAL_FAILED"), recovery);
    }

    @Test public void theSeataSkeletonOpensCommitsAndRollsBackThroughTheTmApi() {
        var seata = new SeataAtTransactionEngine(FakeGlobalTransactionContext.class.getName());
        assertEquals(Set.of(TransactionEngineProvider.Capability.AT), seata.capabilities());
        FakeGlobalTransactionContext.LOG.clear(); FakeGlobalTransactionContext.commitFails = false;
        var global = seata.beginAt("K-9", 5000);
        assertEquals("xid-1", global.xid());
        global.commit();
        global.rollback();
        assertEquals(List.of("begin:K-9", "commit", "rollback"), FakeGlobalTransactionContext.LOG);
        FakeGlobalTransactionContext.commitFails = true;
        assertThrows(CommitOutcomeUnknownException.class, () -> seata.beginAt("K-10", 5000).commit());
        FakeGlobalTransactionContext.commitFails = false;
        assertThrows(IllegalStateException.class, () -> new SeataAtTransactionEngine("no.such.Context").beginAt("K", 1));
    }
}
