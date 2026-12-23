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

    static int keyCalls;
    static final Function<Item, Object> KEY = item -> { keyCalls++; return item.key; };

    /** findByKey, returning the number of keyOf calls it made (0 means the index answered). */
    private static int lookupCalls(LinkedOrderedQueue<Item> q, BigDecimal key, Item expected) {
        int before = keyCalls;
        assertSame(expected, q.findByKey(key, KEY));
        return keyCalls - before;
    }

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

    @Test public void addMixedWithInsertOrderedKeepsFirstInOrder() {
        var q = new LinkedOrderedQueue<Item>();
        var a = new Item("5", 1); var x = new Item("1", 2); var b = new Item("5", 3);
        q.insertOrdered(a, KEY, false); q.add(x); q.insertOrdered(b, KEY, false);
        assertSame(a, q.findByKey(new BigDecimal("5"), KEY));
        q.removeIdentity(x);
        assertSame(a, q.findByKey(new BigDecimal("5"), KEY));
        q.removeIdentity(b);
        assertSame(a, q.findByKey(new BigDecimal("5"), KEY));
        q.removeIdentity(a);
        assertNull(q.findByKey(new BigDecimal("5"), KEY));
    }

    @SuppressWarnings("unchecked")
    private static LinkedOrderedQueue<Item> copyOf(LinkedOrderedQueue<Item> q) { return (LinkedOrderedQueue<Item>) q.copy(); }

    /** [A5, X(no key), C3, B5] then X removed: scanOnly stays set. */
    private static LinkedOrderedQueue<Item> mixedQueue(Item a, Item x, Item c, Item b) {
        var q = new LinkedOrderedQueue<Item>();
        q.insertOrdered(a, KEY, false); q.add(x); q.insertOrdered(c, KEY, false); q.insertOrdered(b, KEY, false);
        q.removeIdentity(x);
        return q;
    }

    @Test public void copyOfMixedQueueFindsFirstInOrder() {
        var a = new Item("5", 1); var x = new Item("1", 2); var c = new Item("3", 3); var b = new Item("5", 4);
        var q = mixedQueue(a, x, c, b);
        assertSame(a, q.findByKey(new BigDecimal("5"), KEY));
        var copy = copyOf(q);
        assertSame(a, copy.findByKey(new BigDecimal("5"), KEY));
        copy.removeIdentity(a);
        assertSame(b, copy.findByKey(new BigDecimal("5"), KEY));
    }

    @Test public void emptyingMixedQueueInsideCheckpointAndRollingBackKeepsFirstInOrder() {
        var a = new Item("5", 1); var x = new Item("1", 2); var c = new Item("3", 3); var b = new Item("5", 4);
        var q = mixedQueue(a, x, c, b);
        Rollback cp = q.checkpoint();
        q.removeIdentity(b); q.removeIdentity(c); q.removeIdentity(a);
        assertEquals(0, q.size());
        cp.finish(false);
        assertSame(a, q.findByKey(new BigDecimal("5"), KEY));
        assertEquals(3, q.size());
        // empty again after a committed checkpoint: the index comes back
        cp = q.checkpoint();
        q.removeIdentity(b); q.removeIdentity(c); q.removeIdentity(a);
        cp.finish(true);
        var d = new Item("5", 9);
        q.insertOrdered(d, KEY, false);
        assertEquals(1, lookupCalls(q, new BigDecimal("5"), d));
    }

    @Test public void indexReturnsAfterQueueEmptiesAndIsStickyUntilThen() {
        var q = new LinkedOrderedQueue<Item>();
        var a = new Item("5", 1); var x = new Item("1", 2);
        q.insertOrdered(a, KEY, false); q.add(x);
        assertTrue(lookupCalls(q, new BigDecimal("5"), a) > 0);
        q.removeIdentity(x);
        assertTrue("sticky: still scanning while non-empty", lookupCalls(q, new BigDecimal("5"), a) > 0);
        q.removeIdentity(a);
        var b = new Item("5", 3);
        q.insertOrdered(b, KEY, false);
        assertEquals("index again after empty", 1, lookupCalls(q, new BigDecimal("5"), b));
    }

    /** An index hit reads one key (the matched member's, to check it was not changed); a miss reads none. */
    @Test public void indexPathReadsOnlyTheMatchedKey() {
        var q = new LinkedOrderedQueue<Item>();
        for (int i = 0; i < 10_000; i++) q.insertOrdered(new Item(Integer.toString(i), i), KEY, true);
        assertEquals(1, lookupCalls(q, new BigDecimal(9_999), q.get(9_999)));
        assertEquals(1, lookupCalls(q, new BigDecimal("5000.000"), q.get(5_000)));
        assertEquals(0, lookupCalls(q, new BigDecimal(20_000), null));
    }

    @Test public void indexedRandomMutationsAgreeWithScanAndNeverScan() {
        var random = new Random(42);
        var q = new LinkedOrderedQueue<Item>();
        var live = new ArrayList<Item>();
        int seq = 0;
        for (int round = 0; round < 4000; round++) {
            int action = random.nextInt(9);
            if (action < 5 || live.isEmpty()) {
                var item = new Item(Integer.toString(random.nextInt(30)), seq++);
                q.insertOrdered(item, KEY, false);
                live.add(item);
            } else if (action < 8) {
                q.removeIdentity(live.remove(random.nextInt(live.size())));
            } else {
                Rollback cp = q.checkpoint();
                q.insertOrdered(new Item(Integer.toString(random.nextInt(30)), seq++), KEY, false);
                q.removeIdentity(live.get(random.nextInt(live.size())));
                cp.finish(false);
            }
            for (int k = 0; k < 30; k++) {
                var key = new BigDecimal(k);
                var expected = scan(q, Integer.toString(k));
                assertEquals("round " + round + " key " + k + " must use the index", expected == null ? 0 : 1, lookupCalls(q, key, expected));
            }
        }
    }

    @Test public void mixedAddAndInsertOrderedRandomMutationsAgreeWithScan() {
        var random = new Random(7);
        var q = new LinkedOrderedQueue<Item>();
        var live = new ArrayList<Item>();
        int seq = 0;
        for (int round = 0; round < 4000; round++) {
            int action = random.nextInt(10);
            if (action < 4 || live.isEmpty()) {
                var item = new Item(Integer.toString(random.nextInt(30)), seq++);
                q.insertOrdered(item, KEY, false);
                live.add(item);
            } else if (action < 8) {
                q.removeIdentity(live.remove(random.nextInt(live.size())));
            } else if (action == 8) {
                Rollback cp = q.checkpoint();
                if (random.nextBoolean()) {
                    for (var item : new ArrayList<>(q)) q.removeIdentity(item);
                    if (random.nextBoolean()) q.insertOrdered(new Item(Integer.toString(random.nextInt(30)), seq++), KEY, false);
                } else {
                    q.insertOrdered(new Item(Integer.toString(random.nextInt(30)), seq++), KEY, false);
                    q.removeIdentity(live.get(random.nextInt(live.size())));
                }
                cp.finish(false);
            } else {
                var item = new Item(Integer.toString(random.nextInt(30)), seq++);
                q.add(item);
                live.add(item);
            }
            var copy = copyOf(q);
            for (int k = 0; k < 30; k++) {
                assertSame("round " + round + " key " + k, scan(q, Integer.toString(k)), q.findByKey(new BigDecimal(k), KEY));
                assertSame("copy round " + round + " key " + k, scan(copy, Integer.toString(k)), copy.findByKey(new BigDecimal(k), KEY));
            }
        }
    }

    /** A member whose key the caller can change and restore, as a participant row's fact is. */
    static final class Row {
        BigDecimal key;
        Row(String key) { this.key = new BigDecimal(key); }
    }

    static final Function<Row, Object> ROW_KEY = row -> row.key;

    /**
     * Remove, rekey and add back inside a checkpoint, then roll back. The queue restores the node under the key it was
     * registered with; the caller restores the member's fact (a quantum update's write undo runs before the rings roll
     * back). Restored, the member is found by its old key again and not by the new one, in its old place.
     */
    @Test public void rollbackOfRemoveRekeyAddFindsTheOldKeyOnceTheFactIsRestored() {
        var q = new LinkedOrderedQueue<Row>();
        var a = new Row("1"); var b = new Row("2"); var c = new Row("3");
        q.insertOrdered(a, ROW_KEY, true); q.insertOrdered(b, ROW_KEY, true); q.insertOrdered(c, ROW_KEY, true);
        assertSame(b, q.findByKey(new BigDecimal("2"), ROW_KEY));
        Rollback cp = q.checkpoint();
        q.removeIdentity(b);
        b.key = new BigDecimal("9");
        q.insertOrdered(b, ROW_KEY, true);
        assertSame(b, q.findByKey(new BigDecimal("9"), ROW_KEY));
        assertNull(q.findByKey(new BigDecimal("2"), ROW_KEY));
        b.key = new BigDecimal("2");
        cp.finish(false);
        assertEquals(List.of(a, b, c), new ArrayList<>(q));
        assertSame(b, q.findByKey(new BigDecimal("2"), ROW_KEY));
        assertNull(q.findByKey(new BigDecimal("9"), ROW_KEY));
        // Without the caller's restore the registered key and the fact disagree: a lookup by the old key says so.
        cp = q.checkpoint();
        q.removeIdentity(b);
        b.key = new BigDecimal("9");
        q.insertOrdered(b, ROW_KEY, true);
        cp.finish(false);
        var failure = assertThrows(IllegalStateException.class, () -> q.findByKey(new BigDecimal("2"), ROW_KEY));
        assertEquals("ORDER_KEY_CHANGED", failure.getMessage());
    }
}
