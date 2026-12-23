package com.servpp.service.runtime;

import static org.junit.Assert.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Function;
import org.junit.Test;
import spp.lib.LinkedOrderedQueue;
import spp.lib.Rollback;

/** Characterization of LinkedOrderedQueue.findByKey on every mutation path (the key index must not change any result). */
public class LinkedOrderedQueueIndexTest {
    static final class Item {
        final BigDecimal key;
        final int seq;
        Item(String key, int seq) { this.key = new BigDecimal(key); this.seq = seq; }
        @Override public String toString() { return key + "#" + seq; }
    }

    static final Function<Item, Object> KEY = item -> item.key;

    /** The reference answer: the first member in iteration order whose key compares equal. */
    private static Item scan(List<Item> list, String key) {
        for (Item item : list) if (item.key.compareTo(new BigDecimal(key)) == 0) return item;
        return null;
    }

    private static void check(LinkedOrderedQueue<Item> queue, String... keys) {
        for (String key : keys) assertSame("key " + key, scan(queue, key), queue.findByKey(new BigDecimal(key), KEY));
    }

    @Test public void insertAndScaleOfKeyComparison() {
        var q = new LinkedOrderedQueue<Item>();
        var a = new Item("1.0", 1);
        q.insertOrdered(a, KEY, true);
        assertSame(a, q.findByKey(new BigDecimal("1.000"), KEY));
        assertNull(q.findByKey(new BigDecimal("2"), KEY));
        assertNull(q.findByKey(new BigDecimal("0.0"), KEY));
    }

    @Test public void uniqueDuplicateStillThrows() {
        var q = new LinkedOrderedQueue<Item>();
        q.insertOrdered(new Item("1", 1), KEY, true);
        var e = assertThrows(IllegalStateException.class, () -> q.insertOrdered(new Item("1.00", 2), KEY, true));
        assertEquals("PARTICIPANT_ARRAY_DUPLICATE_KEY", e.getMessage());
        assertEquals(1, q.size());
        check(q, "1");
    }

    @Test public void sameIdentityTwiceStillThrows() {
        var q = new LinkedOrderedQueue<Item>();
        var a = new Item("1", 1);
        q.insertOrdered(a, KEY, false);
        assertThrows(IllegalStateException.class, () -> q.insertOrdered(a, KEY, false));
    }

    @Test public void nonUniqueDuplicatesFindFirstInOrderAndFollowRemoval() {
        var q = new LinkedOrderedQueue<Item>();
        var a = new Item("5", 1); var b = new Item("5.0", 2); var c = new Item("5.00", 3); var d = new Item("4", 4);
        for (var i : List.of(a, b, c, d)) q.insertOrdered(i, KEY, false);
        assertSame(a, q.findByKey(new BigDecimal("5"), KEY));
        q.removeIdentity(a);
        assertSame(b, q.findByKey(new BigDecimal("5"), KEY));
        q.removeIdentity(c);
        assertSame(b, q.findByKey(new BigDecimal("5"), KEY));
        q.removeIdentity(b);
        assertNull(q.findByKey(new BigDecimal("5"), KEY));
        assertSame(d, q.findByKey(new BigDecimal("4"), KEY));
    }

    @Test public void removeThenReinsertAndRemoveUnknown() {
        var q = new LinkedOrderedQueue<Item>();
        var a = new Item("1", 1);
        q.insertOrdered(a, KEY, true);
        assertTrue(q.remove(a));
        assertFalse(q.remove(a));
        assertFalse(q.containsIdentity(a));
        assertNull(q.findByKey(new BigDecimal("1"), KEY));
        q.insertOrdered(a, KEY, true);
        assertSame(a, q.findByKey(new BigDecimal("1"), KEY));
    }

    @Test public void plainAddWithoutKeyIsStillFoundByScanSemantics() {
        var q = new LinkedOrderedQueue<Item>();
        var a = new Item("3", 1); var b = new Item("1", 2);
        q.add(a);
        q.insertOrdered(b, KEY, false);
        assertSame(a, q.findByKey(new BigDecimal("3"), KEY));
        assertSame(b, q.findByKey(new BigDecimal("1"), KEY));
        q.remove(a);
        assertNull(q.findByKey(new BigDecimal("3"), KEY));
    }

    @Test public void rollbackRestoresLookups() {
        var q = new LinkedOrderedQueue<Item>();
        var a = new Item("1", 1); var b = new Item("2", 2); var c = new Item("2", 3);
        q.insertOrdered(a, KEY, false); q.insertOrdered(b, KEY, false);
        Rollback cp = q.checkpoint();
        q.insertOrdered(c, KEY, false);
        q.removeIdentity(b);
        q.removeIdentity(a);
        assertSame(c, q.findByKey(new BigDecimal("2"), KEY));
        cp.finish(false);
        assertSame(a, q.findByKey(new BigDecimal("1"), KEY));
        assertSame(b, q.findByKey(new BigDecimal("2"), KEY));
        assertEquals(2, q.size());
        cp = q.checkpoint();
        q.insertOrdered(c, KEY, false);
        cp.finish(true);
        assertSame(b, q.findByKey(new BigDecimal("2"), KEY));
    }

    @Test public void copyKeepsLookups() {
        var q = new LinkedOrderedQueue<Item>();
        var a = new Item("1", 1); var b = new Item("2", 2);
        q.insertOrdered(a, KEY, true); q.insertOrdered(b, KEY, true);
        var copy = (LinkedOrderedQueue<Item>) q.copy();
        assertSame(b, copy.findByKey(new BigDecimal("2"), KEY));
        copy.removeIdentity(b);
        assertNull(copy.findByKey(new BigDecimal("2"), KEY));
        assertSame(b, q.findByKey(new BigDecimal("2"), KEY));
    }

    @Test public void iteratorAndClearBehaveAsBefore() {
        var q = new LinkedOrderedQueue<Item>();
        q.insertOrdered(new Item("1", 1), KEY, true);
        var it = q.iterator();
        it.next();
        assertThrows(UnsupportedOperationException.class, it::remove);
        assertThrows(UnsupportedOperationException.class, q::clear);
        check(q, "1");
        new LinkedOrderedQueue<Item>().clear();
    }

    @Test public void randomMutationsAgreeWithScan() {
        var random = new Random(42);
        var q = new LinkedOrderedQueue<Item>();
        var live = new ArrayList<Item>();
        int seq = 0;
        for (int round = 0; round < 4000; round++) {
            int action = random.nextInt(10);
            if (action < 5 || live.isEmpty()) {
                var item = new Item(Integer.toString(random.nextInt(30)), seq++);
                q.insertOrdered(item, KEY, false);
                live.add(item);
            } else if (action < 8) {
                q.removeIdentity(live.remove(random.nextInt(live.size())));
            } else if (action == 8) {
                Rollback cp = q.checkpoint();
                var item = new Item(Integer.toString(random.nextInt(30)), seq++);
                q.insertOrdered(item, KEY, false);
                if (!live.isEmpty()) q.removeIdentity(live.get(random.nextInt(live.size())));
                cp.finish(false);
            } else {
                q.add(new Item(Integer.toString(random.nextInt(30)), seq++));
                live.clear(); live.addAll(q);
            }
            for (int k = 0; k < 30; k += 3) assertSame("round " + round + " key " + k, scan(q, Integer.toString(k)), q.findByKey(new BigDecimal(k), KEY));
        }
    }

    @Test public void findByKeyAt10kMembersIsFast() {
        var q = new LinkedOrderedQueue<Item>();
        for (int i = 0; i < 10_000; i++) q.insertOrdered(new Item(Integer.toString(i), i), KEY, true);
        var last = q.get(9_999);
        var target = new BigDecimal(9_999);
        for (int i = 0; i < 2_000; i++) q.findByKey(target, KEY);
        long t0 = System.nanoTime();
        int n = 20_000;
        for (int i = 0; i < n; i++) assertSame(last, q.findByKey(target, KEY));
        double micros = (System.nanoTime() - t0) / 1000.0 / n;
        System.out.println("findByKey10k micros/op=" + micros);
        assertTrue("findByKey at 10k members took " + micros + " us", micros < 10.0);
    }
}
