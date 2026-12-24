package com.servpp.service.transaction;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** Measured evidence for a failed boundary; earlier independent transactions are outside it. */
public final class TransactionOutcomes {
    public enum Outcome { UNREPORTED, ROLLED_BACK, COMMITTED, UNKNOWN }

    private static final ReferenceQueue<Throwable> QUEUE = new ReferenceQueue<>();
    private static final Map<Key, Outcome> FAILURES = new HashMap<>();
    private static final ThreadLocal<Observation> CURRENT = new ThreadLocal<>();

    private TransactionOutcomes() { }

    /** Exceptions may override equals; evidence belongs to the exact original failure. */
    private static final class Key extends WeakReference<Throwable> {
        private final int hash;

        Key(Throwable value, ReferenceQueue<Throwable> queue) {
            super(value, queue);
            hash = System.identityHashCode(value);
        }

        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object value) {
            return this == value || value instanceof Key other && get() != null && get() == other.get();
        }
    }

    private static final class Observation {
        private final Observation parent;
        private final Map<Object, Outcome> resources = new IdentityHashMap<>();
        Observation(Observation parent) { this.parent = parent; }
    }

    private static Outcome merge(Outcome left, Outcome right) {
        if (left == Outcome.UNREPORTED) return right;
        if (right == Outcome.UNREPORTED || left == right) return left;
        return Outcome.UNKNOWN;
    }

    private static void drainStaleFailures() {
        Key stale;
        while ((stale = (Key) QUEUE.poll()) != null) { FAILURES.remove(stale); DEFINITIVE.remove(stale); }
    }

    private static final Map<Key, Boolean> DEFINITIVE = new HashMap<>();

    /**
     * The failure is a definitive refusal by a service that applies its command atomically (for example a quantum
     * service rejecting a bounded settlement): nothing of the boundary was applied, whatever inner resources reported.
     */
    public static synchronized void recordDefinitiveRollback(Throwable failure) {
        drainStaleFailures();
        DEFINITIVE.put(new Key(failure, QUEUE), Boolean.TRUE);
        FAILURES.put(new Key(failure, QUEUE), Outcome.ROLLED_BACK);
    }

    /**
     * The failed boundary left an effect no reversal undoes (a hosted push QService committed on its own): the failure
     * is UNKNOWN even where a definitive refusal marked the failure or one of its causes as a clean rollback, since
     * that refusal covers only the command it refused.
     */
    public static synchronized void recordUnreversed(Throwable failure) {
        drainStaleFailures();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> pending = new ArrayDeque<>();
        pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable item = pending.removeFirst();
            if (!visited.add(item)) continue;
            DEFINITIVE.remove(new Key(item, null));
            if (item.getCause() != null) pending.add(item.getCause());
            Collections.addAll(pending, item.getSuppressed());
        }
        record(failure, Outcome.UNKNOWN);
    }

    public static synchronized void record(Throwable failure, Outcome outcome) {
        if (DEFINITIVE.containsKey(new Key(failure, null))) return;
        drainStaleFailures();
        Key key = new Key(failure, QUEUE);
        FAILURES.put(key, merge(FAILURES.getOrDefault(key, Outcome.UNREPORTED), outcome));
    }

    public static void recordResource(Object resource, Outcome outcome) {
        for (Observation observation = CURRENT.get(); observation != null; observation = observation.parent) {
            observation.resources.merge(resource, outcome, TransactionOutcomes::merge);
        }
    }

    public static Outcome outcome(Throwable failure) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> pending = new ArrayDeque<>();
        pending.add(failure);
        Outcome result = Outcome.UNREPORTED;
        synchronized (TransactionOutcomes.class) {
            drainStaleFailures();
            while (!pending.isEmpty()) {
                Throwable item = pending.removeFirst();
                if (!visited.add(item)) continue;
                if (DEFINITIVE.containsKey(new Key(item, null))) return Outcome.ROLLED_BACK;
                result = merge(result, FAILURES.getOrDefault(new Key(item, null), Outcome.UNREPORTED));
                if (item.getCause() != null) pending.add(item.getCause());
                Collections.addAll(pending, item.getSuppressed());
            }
        }
        return result;
    }

    /** Independently committed Saga stages must not merge into the failed stage's outcome. */
    public static void observeIndependent(Runnable action) {
        Observation previous = CURRENT.get(); CURRENT.remove();
        try { observe(action); }
        finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
    }

    public static void observe(Runnable action) {
        Observation previous = CURRENT.get();
        Observation observation = new Observation(previous);
        CURRENT.set(observation);
        try {
            action.run();
        } catch (RuntimeException | Error failure) {
            Outcome result = Outcome.UNREPORTED;
            for (Outcome outcome : observation.resources.values()) result = merge(result, outcome);
            // An earlier successful inner commit does not prove a later unmeasured operation committed.
            if (result == Outcome.COMMITTED && outcome(failure) == Outcome.UNREPORTED) result = Outcome.UNKNOWN;
            record(failure, result);
            throw failure;
        } finally {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }
}
