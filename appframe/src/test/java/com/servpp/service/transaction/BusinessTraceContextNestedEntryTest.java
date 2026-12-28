package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * Entries with another serial nested in a request attempt. A second entry of the same inner serial from the same
 * outer position continues the inner count. A different outer branch has its own path and count.
 */
public class BusinessTraceContextNestedEntryTest {
    private static String next() { return BusinessTraceContext.nextOccurrence("x"); }

    private static List<String> innerTwice() {
        return BusinessTraceContext.execute("OUTER", () -> {
            var seen = new ArrayList<String>();
            BusinessTraceContext.execute("INNER", () -> seen.add(next()));
            BusinessTraceContext.execute("INNER", () -> seen.add(next()));
            return seen;
        });
    }

    /** Red before the fix: both entries of INNER answer "#0". */
    @Test public void aSecondEntryOfAnInnerSerialDoesNotRepeatTheFirstEntrysMarker() {
        List<String> seen = innerTwice();
        assertNotEquals("the second entry of INNER restarted the count", seen.get(0), seen.get(1));
    }

    /** Guard: the first entry keeps its marker; the repeated attempt derives the same sequence. */
    @Test public void theFirstEntryKeepsItsMarkerAndARetryRepeatsTheSequence() {
        List<String> seen = innerTwice();
        assertEquals("#0", seen.get(0));
        assertEquals(seen, innerTwice());
    }

    @Test public void outerBranchQualifiesTheFirstInnerEntry() {
        List<String> seen = new ArrayList<>();
        BusinessTraceContext.execute("OUTER", () -> {
            BusinessTraceContext.bind(() -> BusinessTraceContext.execute("INNER", () -> seen.add(next()))).run();
            BusinessTraceContext.execute("INNER", () -> seen.add(next()));
            return null;
        });
        assertEquals(List.of("0~#0", "#0"), seen);
    }

    /** Guard: the outer count is untouched by inner entries. */
    @Test public void theOuterCountIsUntouched() {
        List<String> seen = BusinessTraceContext.execute("OUTER", () -> {
            var list = new ArrayList<String>();
            list.add(next());
            BusinessTraceContext.execute("INNER", () -> list.add(next()));
            list.add(next());
            BusinessTraceContext.execute("INNER", () -> list.add(next()));
            list.add(next());
            return list;
        });
        assertEquals("#0", seen.get(0));
        assertEquals("#1", seen.get(2));
        assertEquals("#2", seen.get(4));
        assertEquals("#0", seen.get(1));
    }

    /** One inbound call as a peer runs it: a fresh scope of its own, then the request serial under the caller's entry marker. */
    private static List<String> inbound(String entry) {
        return BusinessTraceContext.execute("invocation:" + java.util.UUID.randomUUID(), () ->
                BusinessTraceContext.execute("REQ", entry, () -> {
                    var seen = new ArrayList<String>();
                    seen.add(next());
                    seen.add(next());
                    BusinessTraceContext.execute("INNER", () -> seen.add(next()));
                    BusinessTraceContext.bind(() -> seen.add(next())).run();
                    return seen;
                }));
    }

    /** Two inbound calls of one request (entries "#0" and "#1") never number alike; the second one carries its entry. */
    @Test public void twoInboundCallsOfOneRequestNumberApart() {
        List<String> first = inbound("#0"), second = inbound("#1");
        assertEquals(List.of("#0", "#1", "~(REQ)~#0", "0#0"), first);
        assertEquals(List.of("#1@#0", "#1@#1", "#1@#0", "#1@0#0"), second);
        for (String marker : second) assertEquals(false, first.contains(marker));
    }

    /**
     * Guard: no entry marker, a blank one or "#0" numbers like the plain entry. Without an entry the wrapper cannot be
     * told from an enclosing serial, so a serial entered inside the request names it as an intermediate serial.
     */
    @Test public void noEntryMarkerOrTheFirstOneNumbersAsBefore() {
        List<String> plain = inbound(null);
        assertEquals(plain, inbound(""));
        assertEquals(plain, inbound("#0"));
        assertEquals(List.of("#0", "#1", "~(REQ)~#0", "0#0"), plain);
    }

    /** Guard: an enclosing scope of the same serial is reused; the entry marker does not split it. */
    @Test public void anEnclosingScopeOfTheSameSerialIgnoresTheEntryMarker() {
        List<String> seen = BusinessTraceContext.execute("REQ", () -> {
            var list = new ArrayList<String>();
            list.add(next());
            BusinessTraceContext.execute("REQ", "#3", () -> list.add(next()));
            return list;
        });
        assertEquals(List.of("#0", "#1"), seen);
    }

    /** Nested entry markers keep the whole chain: a scope entered under "#1@#0" prefixes that. */
    @Test public void entryMarkersChain() {
        String marker = BusinessTraceContext.execute("REQ", "#1@#0", BusinessTraceContextNestedEntryTest::next);
        assertEquals("#1@#0@#0", marker);
    }

    @Test public void inboundPrefixSkipsTheInvocationWrapperButKeepsLocalBranches() {
        String marker = BusinessTraceContext.execute("invocation", () ->
                BusinessTraceContext.execute("REQ", "mid.left/#0", () -> {
                    var seen = new ArrayList<String>();
                    BusinessTraceContext.bind(() -> BusinessTraceContext.execute("INNER", () -> seen.add(next()))).run();
                    return seen.getFirst();
                }));
        assertEquals("mid.left/#0@0~#0", marker);
    }

    @Test public void returningToAnInnerSerialAfterOtherEntriesContinuesOnlyWithinThisAttempt() {
        for (int attempt = 0; attempt < 2; attempt++) {
            BusinessTraceContext.execute("OUTER", () -> {
                assertEquals("#0", BusinessTraceContext.execute("INNER", BusinessTraceContextNestedEntryTest::next));
                BusinessTraceContext.execute("OTHER", BusinessTraceContextNestedEntryTest::next);
                assertEquals("#1", BusinessTraceContext.execute("INNER", BusinessTraceContextNestedEntryTest::next));
                return null;
            });
        }
    }
}
