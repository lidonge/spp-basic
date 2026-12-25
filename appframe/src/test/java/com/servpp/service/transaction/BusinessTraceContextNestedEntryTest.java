package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * Entries with another serial nested in a request attempt. A second entry of the same inner serial from the same
 * outer position continues the inner count, so its markers never repeat the first entry's; the first entry keeps
 * exactly the markers it had before (they are persisted as parts of settlement and call keys).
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

    /**
     * Guard: the first entry from each outer position keeps the marker it has today, also when two positions (here a
     * bound branch and the root) each enter INNER once. Telling those apart would change the marker of a branch that
     * is the only one to enter, so this shape is a known limit, not changed here.
     */
    @Test public void firstEntriesFromOtherOuterPositionsKeepTheirMarkers() {
        List<String> seen = new ArrayList<>();
        BusinessTraceContext.execute("OUTER", () -> {
            BusinessTraceContext.bind(() -> BusinessTraceContext.execute("INNER", () -> seen.add(next()))).run();
            BusinessTraceContext.execute("INNER", () -> seen.add(next()));
            return null;
        });
        assertEquals(List.of("#0", "#0"), seen);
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
}
