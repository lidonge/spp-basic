package com.servpp.service.runtime;

import com.servpp.calc.RingList;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class RingListTest {
    @Test public void iterationSeesAppendsAndSkipsRetiredMembers() {
        var values = new RingList<>(List.of("a", "b", "c"));
        var checkpoint = values.checkpoint();
        var cursor = values.iterator();
        assertEquals("a", cursor.next());
        assertTrue(values.removeIdentity("a"));
        assertTrue(values.removeIdentity("b"));
        values.add("d");
        assertEquals("c", cursor.next());
        assertEquals("d", cursor.next());
        assertFalse(cursor.hasNext());
        checkpoint.finish(true);
        assertEquals(List.of("d", "c"), new ArrayList<>(values.reversed()));
    }

    @Test public void rollbackRestoresWrappedHeadAndMiddleAfterGrowthAndInsertion() {
        var values = new RingList<>(List.of("a", "b", "c", "d", "e", "f", "g", "h"));
        assertTrue(values.removeIdentity("a"));
        assertTrue(values.removeIdentity("b"));
        values.add("i");
        values.add("j");
        var checkpoint = values.checkpoint();
        assertTrue(values.removeIdentity("c"));
        assertTrue(values.removeIdentity("f"));
        values.add("k");
        values.add(1, "inserted");
        values.add("l");
        assertTrue(values.removeIdentity("inserted"));
        assertEquals(List.of("d", "e", "g", "h", "i", "j", "k", "l"), new ArrayList<>(values));
        checkpoint.finish(false);
        assertEquals(List.of("c", "d", "e", "f", "g", "h", "i", "j"), new ArrayList<>(values));
        assertTrue(values.containsIdentity("c"));
        assertTrue(values.containsIdentity("f"));
        assertFalse(values.containsIdentity("l"));
    }

    @Test public void commitCompactsTombstonesAndRollbackRestoresDuplicateMembership() {
        var values = new RingList<>(List.of("a", "b", "c", "d", "e"));
        var checkpoint = values.checkpoint();
        assertTrue(values.removeIdentity("b"));
        assertTrue(values.removeIdentity("c"));
        assertTrue(values.removeIdentity("d"));
        checkpoint.finish(true);
        assertEquals(List.of("a", "e"), new ArrayList<>(values));
        checkpoint = values.checkpoint();
        values.add(0, "e");
        assertTrue(values.removeIdentity("e"));
        assertTrue(values.removeIdentity("e"));
        assertFalse(values.containsIdentity("e"));
        checkpoint.finish(false);
        assertEquals(List.of("a", "e"), new ArrayList<>(values));
        assertTrue(values.containsIdentity("e"));
    }
}
