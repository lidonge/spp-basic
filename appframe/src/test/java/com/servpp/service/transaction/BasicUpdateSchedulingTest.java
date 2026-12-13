package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.scenario.*;
import org.junit.Test;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class BasicUpdateSchedulingTest {
    @Test public void officialSchedulerIsTheDefaultProvider() {
        assertEquals(OfficialUpdateScheduling.class, UpdateScheduling.provider().getClass());
    }
    /** Distinct objects that write the same stored row (delete, then re-insert of a copy) must not run concurrently. */
    @Test public void updatesWritingTheSameStoredRowNeverRunInParallel() throws Exception {
        var running = new java.util.concurrent.atomic.AtomicInteger(); var overlap = new java.util.concurrent.atomic.AtomicBoolean();
        var order = Collections.synchronizedList(new ArrayList<String>());
        java.util.function.BiFunction<String, Set<String>, UpdateSchedulingProvider.Work> work = (name, rows) ->
                new UpdateSchedulingProvider.Work(new Object[]{new Object()}, () -> { }, () -> () -> {
                    if (running.incrementAndGet() > 1) overlap.set(true);
                    try { Thread.sleep(30); } catch (InterruptedException e) { throw new IllegalStateException(e); }
                    order.add(name); running.decrementAndGet();
                }, rows);
        new OfficialUpdateScheduling().executePrepared(List.of(work.apply("delete", Set.of("CartLine#a")), work.apply("insert", Set.of("CartLine#a"))));
        assertFalse("same row written concurrently", overlap.get());
        assertEquals(List.of("delete", "insert"), order);
        overlap.set(false);
        new OfficialUpdateScheduling().executePrepared(List.of(work.apply("x", Set.of("CartLine#a")), work.apply("y", Set.of("CartLine#b"))));
        assertTrue("different rows still run in parallel", overlap.get());
    }
    @Test public void explicitParallelGroupExecutesConcurrentlyWithoutTheAppRequest() {
        var entered = new CountDownLatch(2);
        var threads = ConcurrentHashMap.<Thread>newKeySet();
        IExecutor call = new IExecutor() {
            public Service getService() { return null; }
            public void execute() {
                threads.add(Thread.currentThread()); entered.countDown();
                try { assertTrue(entered.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
            }
        };
        new IParallelExecuteGroup() { public IExecutor[] getServices() { return new IExecutor[]{call, call}; } }.execute();
        assertEquals(2, threads.size());
    }
}
