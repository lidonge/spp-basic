package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/**
 * NGR LocalTx b2: {@link LocalBlocks#parallel}, the generated form of prepared-update batching (APP
 * {@code ordinaryUpdates: PARALLEL}). Disjoint updates really run concurrently, all of them finish before it returns
 * (also after a failure), updates of the same object run apart, numbering runs on the caller's thread first, workers
 * see the caller's declared mode, and restores registered by the workers belong to the block's LocalTx.
 */
public class LocalBlocksParallelTest {
    private static LocalBlocks.Update update(Object argument, Runnable body) {
        return new LocalBlocks.Update(null, new Object[]{argument}, null, body);
    }

    @Test
    public void disjointUpdatesRunConcurrently() {
        var both = new CountDownLatch(2);
        var met = new AtomicInteger();
        Runnable member = () -> {
            both.countDown();
            try { if (both.await(10, TimeUnit.SECONDS)) met.incrementAndGet(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        };
        LocalBlocks.parallel(null, update(new Object(), member), update(new Object(), member));
        assertEquals("each update saw the other one in flight", 2, met.get());
    }

    @Test
    public void failureWaitsForEveryUpdateThenFailsTheBlock() {
        var slowFinished = new AtomicBoolean();
        var failure = assertThrows(IllegalStateException.class, () -> LocalBlocks.parallel(null,
                update(new Object(), () -> { throw new IllegalStateException("BAD"); }),
                update(new Object(), () -> {
                    try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    slowFinished.set(true);
                })));
        assertEquals("BAD", failure.getMessage());
        assertTrue("the block fails only after all updates finished", slowFinished.get());
    }

    @Test
    public void updatesOfTheSameObjectRunApart() {
        Object shared = new Object();
        var inFlight = new AtomicInteger();
        var overlap = new AtomicBoolean();
        Runnable member = () -> {
            if (inFlight.incrementAndGet() > 1) overlap.set(true);
            try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            inFlight.decrementAndGet();
        };
        LocalBlocks.parallel(null, update(shared, member), update(shared, member), update(shared, member));
        assertTrue("updates of one object never overlap", !overlap.get());
    }

    @Test
    public void numberingRunsOnTheCallerFirstAndWorkersSeeTheDeclaredMode() {
        Thread caller = Thread.currentThread();
        List<Thread> prepared = new CopyOnWriteArrayList<>();
        List<TransactionMode> modes = new CopyOnWriteArrayList<>();
        var numbered = new AtomicInteger();
        DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> LocalBlocks.parallel(null,
                new LocalBlocks.Update(null, new Object[]{new Object()}, () -> { prepared.add(Thread.currentThread()); numbered.incrementAndGet(); },
                        () -> { assertEquals(2, numbered.get()); modes.add(DeclaredTransactionContext.currentMode()); }),
                new LocalBlocks.Update(null, new Object[]{new Object()}, () -> { prepared.add(Thread.currentThread()); numbered.incrementAndGet(); },
                        () -> { assertEquals(2, numbered.get()); modes.add(DeclaredTransactionContext.currentMode()); })));
        assertEquals(List.of(caller, caller), prepared);
        assertEquals(List.of(TransactionMode.LOCAL, TransactionMode.LOCAL), modes);
    }

    @Test
    public void restoresRegisteredByWorkersRunWhenTheBlockFails() throws Exception {
        var first = new int[]{1};
        var second = new int[]{2};
        var cause = new IllegalStateException("LATER");
        try (LocalTx tx = LocalTx.detached()) {
            LocalBlocks.parallel(null,
                    update(first, () -> { int before = first[0]; tx.onRollback(() -> first[0] = before); first[0] = 10; }),
                    update(second, () -> { int before = second[0]; tx.onRollback(() -> second[0] = before); second[0] = 20; }));
            assertEquals(10, first[0]);
            assertEquals(20, second[0]);
            tx.fail(cause);
        }
        assertEquals(1, first[0]);
        assertEquals(2, second[0]);
    }

    @Test
    public void workersRunOnOtherThreads() {
        Thread caller = Thread.currentThread();
        List<Thread> threads = new CopyOnWriteArrayList<>();
        LocalBlocks.parallel(null, update(new Object(), () -> threads.add(Thread.currentThread())),
                update(new Object(), () -> threads.add(Thread.currentThread())));
        assertEquals(2, threads.size());
        for (Thread thread : threads) assertTrue(thread != caller);
        assertSame(caller, Thread.currentThread());
    }
}
