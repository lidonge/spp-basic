package com.servpp.service.runtime;

import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** One bounded cross-thread rendezvous, enabled only for a declared example. */
public final class ExampleServiceBarrier {
    private static final AtomicReference<Plan> ACTIVE = new AtomicReference<>();
    private ExampleServiceBarrier() {}
    public static Scope activate(String service, int parties) { return activate(service, parties, 30_000); }
    static Scope activate(String service, int parties, long timeoutMillis) {
        if (service == null) {
            if (parties != 0) throw new IllegalArgumentException("Example barrier parties require a service");
            return new Scope(null);
        }
        if (service.isBlank() || parties < 2 || parties > 64 || timeoutMillis <= 0) {
            throw new IllegalArgumentException("Invalid example service barrier");
        }
        Plan plan = new Plan(service, parties, timeoutMillis);
        if (!ACTIVE.compareAndSet(null, plan)) throw new IllegalStateException("EXAMPLE_BARRIER_ALREADY_ACTIVE");
        return new Scope(plan);
    }
    /**
     * Hold the first call of {@code service} at its entry until {@link Gate#release()}; the test waits for the call to
     * arrive with {@link Gate#awaitReached(long)}.
     */
    public static Gate gate(String service) {
        var gate = new Gate(service);
        if (!GATE.compareAndSet(null, gate)) throw new IllegalStateException("EXAMPLE_GATE_ALREADY_ACTIVE");
        return gate;
    }
    private static final AtomicReference<Gate> GATE = new AtomicReference<>();
    public static final class Gate implements AutoCloseable {
        private final String service;
        private final java.util.concurrent.CountDownLatch reached = new java.util.concurrent.CountDownLatch(1);
        private final java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        private final java.util.concurrent.atomic.AtomicBoolean armed = new java.util.concurrent.atomic.AtomicBoolean(true);
        private Gate(String service) { this.service = service; }
        public boolean awaitReached(long timeoutMillis) throws InterruptedException {
            return reached.await(timeoutMillis, TimeUnit.MILLISECONDS);
        }
        public void release() { released.countDown(); }
        @Override public void close() { released.countDown(); GATE.compareAndSet(this, null); }
        private void pass() {
            if (!armed.compareAndSet(true, false)) return;
            reached.countDown();
            try { if (!released.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("EXAMPLE_GATE_TIMEOUT"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
        }
    }
    public static void before(String service) {
        Gate gate = GATE.get();
        if (gate != null && gate.service.equals(service)) gate.pass();
        Plan plan = ACTIVE.get();
        if (plan == null || !plan.service.equals(service) || plan.claims.getAndIncrement() >= plan.parties) return;
        try { plan.barrier.await(plan.timeoutMillis, TimeUnit.MILLISECONDS); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("EXAMPLE_BARRIER_INTERRUPTED", interrupted);
        } catch (TimeoutException | BrokenBarrierException failure) {
            throw new IllegalStateException("EXAMPLE_BARRIER_NOT_REACHED", failure);
        }
    }
    private static final class Plan {
        final String service;
        final int parties;
        final long timeoutMillis;
        final AtomicInteger claims = new AtomicInteger();
        final CyclicBarrier barrier;
        volatile boolean reached;
        Plan(String service, int parties, long timeoutMillis) {
            this.service = service; this.parties = parties; this.timeoutMillis = timeoutMillis;
            barrier = new CyclicBarrier(parties, () -> reached = true);
        }
    }
    public static final class Scope implements AutoCloseable {
        private final Plan plan;
        private Scope(Plan plan) { this.plan = plan; }
        public void verifyReached() {
            if (plan != null && !plan.reached) throw new IllegalStateException("EXAMPLE_BARRIER_NOT_REACHED: " + plan.service);
        }
        @Override public void close() { if (plan != null) ACTIVE.compareAndSet(plan, null); }
    }
}
