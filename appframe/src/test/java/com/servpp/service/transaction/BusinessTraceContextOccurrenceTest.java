package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Test;

/**
 * Occurrence markers of a request attempt: one root scope per attempt (a {@code BusinessTraceContext.execute} with a
 * serial), shared by nested entries of the same serial and by bound branches, which are numbered on the calling
 * thread in bind order, so the markers do not depend on how the branches are scheduled.
 */
public class BusinessTraceContextOccurrenceTest {
    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    @After public void stop() { pool.shutdownNow(); }

    private static String next() { return BusinessTraceContext.nextOccurrence("x"); }

    /** R-B1: one attempt counts on across a nested entry of the same serial. */
    @Test public void rB1NestedEntryOfTheSameSerialContinuesTheCount() {
        List<String> seen = BusinessTraceContext.execute("T", () -> {
            var list = new ArrayList<String>();
            list.add(next());
            list.add(next());
            BusinessTraceContext.execute("T", () -> list.add(next()));
            list.add(next());
            return list;
        });
        assertEquals(List.of("#0", "#1", "#2", "#3"), seen);
    }

    /** One run of two branches A and B bound in that order; {@code aFirst} decides which one finishes first. */
    private List<String> branches(boolean aFirst) throws Exception {
        return BusinessTraceContext.execute("T", () -> {
            var first = new CountDownLatch(1);
            String[] marks = new String[3];
            Runnable a = BusinessTraceContext.bind(() -> {
                if (!aFirst) await(first);
                marks[0] = next();
                // a nested parallel group inside branch A
                Runnable inner = BusinessTraceContext.bind(() -> marks[2] = next());
                inner.run();
                if (aFirst) first.countDown();
            });
            Runnable b = BusinessTraceContext.bind(() -> {
                if (aFirst) await(first);
                marks[1] = next();
                if (!aFirst) first.countDown();
            });
            try {
                Future<?> fa = pool.submit(a), fb = pool.submit(b);
                fa.get(5, TimeUnit.SECONDS);
                fb.get(5, TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
            return List.of(marks);
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    /** R-B2 (C1): branch markers follow bind order, not completion order; nested binds extend the path. */
    @Test public void rB2BranchMarkersFollowBindOrderNotCompletionOrder() throws Exception {
        List<String> aThenB = branches(true);
        List<String> bThenA = branches(false);
        assertEquals(List.of("0#0", "1#0", "0.0#0"), aThenB);
        assertEquals(aThenB, bThenA);
        assertNotEquals(aThenB.get(0), aThenB.get(1));
    }

    /** R-B3: every attempt (root scope) counts from zero. */
    @Test public void rB3EachRootAttemptStartsAtZero() {
        assertEquals("#0", BusinessTraceContext.execute("T", BusinessTraceContextOccurrenceTest::next));
        assertEquals("#0", BusinessTraceContext.execute("T", BusinessTraceContextOccurrenceTest::next));
    }

    /** R-B4: an entry with another serial has a scope of its own; leaving it resumes the outer count. */
    @Test public void rB4OtherSerialHasItsOwnScope() {
        List<String> seen = BusinessTraceContext.execute("T", () -> {
            var list = new ArrayList<String>();
            list.add(next());
            BusinessTraceContext.execute("U", () -> {
                list.add(next());
                list.add(BusinessTraceContext.currentGlobalSerialNumber().orElseThrow());
                return null;
            });
            list.add(next());
            list.add(BusinessTraceContext.currentGlobalSerialNumber().orElseThrow());
            return list;
        });
        assertEquals(List.of("#0", "#0", "U", "#1", "T"), seen);
    }

    /** R-B5 (C2): T, then U inside it, then T again inside U goes back to the outer T scope. */
    @Test public void rB5ReenteringAnOuterSerialReusesItsScope() {
        List<String> seen = BusinessTraceContext.execute("T", () -> {
            var list = new ArrayList<String>();
            list.add(next());
            BusinessTraceContext.execute("U", () -> BusinessTraceContext.execute("T", () -> list.add(next())));
            list.add(next());
            return list;
        });
        assertEquals(List.of("#0", "#1", "#2"), seen);
    }

    /** R-B6 (C8): a branch bound without a scope has none where it runs. */
    @Test public void rB6BranchBoundWithoutScopeHasNone() {
        String[] mark = {"unset"};
        boolean[] serial = {true};
        Runnable branch = BusinessTraceContext.bind(() -> {
            mark[0] = next();
            serial[0] = BusinessTraceContext.currentGlobalSerialNumber().isPresent();
        });
        // run where a scope is open (the calling thread of another request): the branch still has none
        String after = BusinessTraceContext.execute("T", () -> {
            branch.run();
            return next();
        });
        assertNull(mark[0]);
        assertTrue(!serial[0]);
        assertEquals("the scope of the running thread is restored", "#0", after);
    }

    /** R-B7 (C8): an empty serial clears the scope inside; leaving it restores the scope and its count. */
    @Test public void rB7EmptySerialClearsTheScopeAndRestoresIt() {
        for (String empty : new String[] {null, "", "  "}) {
            List<Object> seen = BusinessTraceContext.execute("T", () -> {
                var list = new ArrayList<Object>();
                list.add(next());
                BusinessTraceContext.execute(empty, () -> {
                    list.add(String.valueOf(next()));
                    list.add(BusinessTraceContext.currentGlobalSerialNumber().isPresent());
                    return null;
                });
                list.add(next());
                list.add(BusinessTraceContext.currentGlobalSerialNumber().orElseThrow());
                return list;
            });
            assertEquals(List.of("#0", "null", false, "#1", "T"), seen);
        }
    }

    /** R-B8: two branch lineages that reach the same position of an outer scope still count on one table. */
    @Test public void rB8BranchesShareTheCountersOfTheScope() {
        List<String> seen = new ArrayList<>();
        BusinessTraceContext.execute("T", () -> BusinessTraceContext.execute("U", () -> {
            BusinessTraceContext.bind(() -> {
                BusinessTraceContext.bind(() -> BusinessTraceContext.execute("T", () -> seen.add(next()))).run();
                BusinessTraceContext.execute("T", () -> { BusinessTraceContext.bind(() -> seen.add(next())).run(); return null; });
            }).run();
            return null;
        }));
        assertEquals(List.of(">0.0#0", ">0.0#1"), seen);
    }

    /** R-B9: branches of an inner serial that re-enter the outer one keep their own, bind-ordered position there. */
    @Test public void rB9BranchesOfAnInnerSerialKeepTheirPathInTheOuterScope() {
        Map<String, String> seen = new TreeMap<>();
        BusinessTraceContext.execute("T", () -> BusinessTraceContext.execute("U", () -> {
            Runnable a = BusinessTraceContext.bind(() -> BusinessTraceContext.execute("T", () -> seen.put("a", next())));
            Runnable b = BusinessTraceContext.bind(() -> BusinessTraceContext.execute("T", () -> seen.put("b", next())));
            b.run(); a.run();
            return null;
        }));
        assertEquals(Map.of("a", ">0#0", "b", ">1#0"), seen);
    }

    /** K-B1: no scope, no marker; the serial reads as before. */
    @Test public void kB1NoScopeNoMarker() {
        assertNull(next());
        assertTrue(BusinessTraceContext.currentGlobalSerialNumber().isEmpty());
        assertEquals("T", BusinessTraceContext.execute(" T ".trim(), () -> BusinessTraceContext.currentGlobalSerialNumber().orElseThrow()));
        assertTrue(BusinessTraceContext.currentGlobalSerialNumber().isEmpty());
    }

    @Test public void enteringAnotherSerialAndReturningToAnAncestorUseDistinctPaths() {
        var seen = new ArrayList<String>();
        for (boolean reenter : List.of(false, true)) {
            BusinessTraceContext.execute(reenter ? "INNER" : "OUTER", () -> {
                BusinessTraceContext.bind(() -> BusinessTraceContext.execute(reenter ? "OTHER" : "INNER", () -> {
                    BusinessTraceContext.bind(() -> BusinessTraceContext.execute("INNER", () -> seen.add(next()))).run();
                    return null;
                })).run();
                return null;
            });
        }
        assertEquals(List.of("0~0#0", "0>0#0"), seen);
    }

    /** Entries through different intermediate serials never share a marker, for calls as for settlements. */
    @Test public void intermediateSerialsNameTheirLevel() {
        var seen = new ArrayList<String>();
        BusinessTraceContext.execute("OUTER", () -> {
            for (String middle : List.of("MIDDLE", "OTHER", "A:B~C(1)#@/\\>%"))
                BusinessTraceContext.execute(middle, () -> BusinessTraceContext.execute("INNER", () -> seen.add(next())));
            BusinessTraceContext.execute("INNER", () -> seen.add(next()));
            BusinessTraceContext.execute("MIDDLE", () -> {
                BusinessTraceContext.bind(() -> BusinessTraceContext.execute("INNER", () -> seen.add(next()))).run();
                return null;
            });
            return null;
        });
        assertEquals(List.of("~(MIDDLE)~#0", "~(OTHER)~#0", "~(A%3AB%7EC%281%29%23%40%2F%5C%3E%25)~#0", "#0",
                "~(MIDDLE)0~#0"), seen);
        for (String marker : seen) assertTrue(marker, marker.indexOf(':') < 0);
    }

    /** An intermediate serial entered under another call prefix keeps that prefix in its level. */
    @Test public void anIntermediatePrefixIsKeptWhenAnEntryReplacesIt() {
        String marker = BusinessTraceContext.execute("OUTER", () -> BusinessTraceContext.execute("X",
                () -> BusinessTraceContext.execute("MIDDLE", "a.b/#0", () -> BusinessTraceContext.execute("INNER", "c.d/#1",
                        BusinessTraceContextOccurrenceTest::next))));
        assertEquals("c.d/#1@~(X@)~(MIDDLE@a.b%2F%230%40)~#0", marker);
    }
}
