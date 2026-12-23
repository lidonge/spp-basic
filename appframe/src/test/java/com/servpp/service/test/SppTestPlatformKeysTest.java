package com.servpp.service.test;

import com.servpp.service.repository.TableOps;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

public class SppTestPlatformKeysTest {
    private static final TableOps.PlatformKey TEXT = new TableOps.PlatformKey("rowId", false, 50);
    private static final TableOps.PlatformKey NUMBER = new TableOps.PlatformKey("rowNo", true, Integer.MAX_VALUE);

    @Test public void textKeysCountFromOneAndNumbersAreBare() {
        var keys = new SppTestPlatformKeys();
        assertEquals("T1", keys.next(TEXT));
        assertEquals("2", keys.next(NUMBER));
    }

    @Test public void aValueTheAuthorOrAnotherParticipantAlreadyHoldsIsSkipped() {
        var keys = new SppTestPlatformKeys();
        keys.taken("T1");
        keys.taken("T2");
        assertEquals("T3", keys.next(TEXT));
        keys.taken("4");
        assertEquals("5", keys.next(NUMBER));
    }

    @Test public void twoParticipantsNeverShareAKey() {
        var keys = new SppTestPlatformKeys();
        assertNotEquals(keys.next(TEXT), keys.next(TEXT));
    }

    @Test public void eachTestStartsAtOne() {
        assertEquals("T1", new SppTestPlatformKeys().next(TEXT));
        assertEquals("T1", new SppTestPlatformKeys().next(TEXT));
    }

    @Test public void aShortTextColumnTakesTheBareNumberAndNeverGoesOverLength() {
        var two = new TableOps.PlatformKey("rowId", false, 2);
        var keys = new SppTestPlatformKeys();
        assertEquals("T1", keys.next(two));
        for (int i = 2; i <= 9; i++) assertEquals("T" + i, keys.next(two));
        assertEquals("10", keys.next(two));
        assertEquals("11", keys.next(two));
        var one = new TableOps.PlatformKey("rowId", false, 1);
        var single = new SppTestPlatformKeys();
        assertEquals("1", single.next(one));
        assertEquals("2", single.next(one));
    }

    @Test public void aColumnTooShortForTheBareNumberHasNoKey() {
        var one = new TableOps.PlatformKey("rowId", false, 1);
        var keys = new SppTestPlatformKeys();
        for (int i = 1; i <= 9; i++) assertEquals(String.valueOf(i), keys.next(one));
        assertNull(keys.next(one));
    }
}
