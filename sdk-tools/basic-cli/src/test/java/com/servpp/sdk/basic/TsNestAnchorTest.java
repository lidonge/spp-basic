package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TsNestAnchorTest {
    private static void refused(String body, String anchor, int expected, String... words) {
        try {
            TsNestEmitter.replaceAnchor(body, anchor, "x", expected);
            org.junit.Assert.fail("accepted " + anchor);
        } catch (IllegalStateException failure) {
            for (String word : words) assertTrue(failure.getMessage(), failure.getMessage().contains(word));
        }
    }

    @Test public void anAnchorMustHitExactlyTheExpectedCount() {
        assertEquals("a x c", TsNestEmitter.replaceAnchor("a b c", "b", "x"));
        assertEquals("x x", TsNestEmitter.replaceAnchor("b b", "b", "x", 2));
        refused("a c", "b", 1, "Missing", "b");
        refused("b b", "b", 1, "2", "1");
        refused("b", "b", 2, "1", "2");
        try {
            TsNestEmitter.replaceAnchor("b b", "b", "x");
            org.junit.Assert.fail("a repeated anchor was accepted");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("2"));
        }
    }
}
