package com.servpp.service.runtime;

import static org.junit.Assert.*;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.Test;
import spp.lib.LinkedOrderedQueue;

/**
 * Pins what {@code LinkedOrderedQueue.findByKey} returns, so that a key index inside the class keeps the same answers:
 * the first member in order whose order key equals the given key (decimal keys compare by value, not scale), or null.
 * The last test states the cost the index must reach: a lookup reads a constant number of member keys, not all of them.
 */
public class LinkedOrderedQueueFindByKeyTest {
    static final class Member {
        final BigDecimal key;
        final String name;
        Member(String key, String name) { this.key = new BigDecimal(key); this.name = name; }
        BigDecimal key() { return key; }
        @Override public String toString() { return key + ":" + name; }
    }

    static final Function<Member, Object> KEY = member -> member.key;

    private static LinkedOrderedQueue<Member> queue(boolean unique, Member... members) {
        var queue = new LinkedOrderedQueue<Member>();
        for (var member : members) queue.insertOrdered(member, KEY, unique);
        return queue;
    }

    @Test public void uniqueQueueFindsTheMemberWithTheKeyOrNull() {
        var a = new Member("1", "a");
        var b = new Member("2", "b");
        var c = new Member("3", "c");
        var queue = queue(true, c, a, b);
        assertSame(a, queue.findByKey(new BigDecimal("1"), KEY));
        assertSame(b, queue.findByKey(new BigDecimal("2"), KEY));
        assertSame(c, queue.findByKey(new BigDecimal("3"), KEY));
        assertNull(queue.findByKey(new BigDecimal("4"), KEY));
        assertNull(new LinkedOrderedQueue<Member>().findByKey(new BigDecimal("1"), KEY));
    }

    @Test public void decimalKeysMatchByValueNotByScale() {
        var seven = new Member("7.00", "seven");
        var queue = queue(true, seven, new Member("8", "eight"));
        assertSame(seven, queue.findByKey(new BigDecimal("7"), KEY));
        assertSame(seven, queue.findByKey(new BigDecimal("7.0"), KEY));
        assertSame(seven, queue.findByKey(new BigDecimal("7.00000"), KEY));
        assertNull(queue.findByKey(new BigDecimal("7.01"), KEY));
    }

    @Test public void equalKeysAnswerTheFirstInOrderThenTheNextAfterItLeaves() {
        var first = new Member("5", "first");
        var second = new Member("5.0", "second");
        var third = new Member("5", "third");
        var queue = queue(false, new Member("9", "late"), first, new Member("1", "early"), second, third);
        assertSame(first, queue.findByKey(new BigDecimal("5"), KEY));
        assertTrue(queue.removeIdentity(first));
        assertSame(second, queue.findByKey(new BigDecimal("5"), KEY));
        assertTrue(queue.removeIdentity(third));
        assertSame(second, queue.findByKey(new BigDecimal("5"), KEY));
        assertTrue(queue.removeIdentity(second));
        assertNull(queue.findByKey(new BigDecimal("5"), KEY));
        queue.insertOrdered(third, KEY, false);
        assertSame(third, queue.findByKey(new BigDecimal("5"), KEY));
    }

    @Test public void rollbackRestoresTheAnswersAndCommitKeepsThem() {
        var a = new Member("1", "a");
        var b = new Member("2", "b");
        var queue = queue(true, a, b);
        var mark = queue.checkpoint();
        var c = new Member("3", "c");
        queue.insertOrdered(c, KEY, true);
        assertTrue(queue.removeIdentity(a));
        var other = new Member("1", "other");
        queue.insertOrdered(other, KEY, true);
        assertSame(other, queue.findByKey(new BigDecimal("1"), KEY));
        assertSame(c, queue.findByKey(new BigDecimal("3"), KEY));
        mark.finish(false);
        assertSame(a, queue.findByKey(new BigDecimal("1"), KEY));
        assertNull(queue.findByKey(new BigDecimal("3"), KEY));

        mark = queue.checkpoint();
        queue.insertOrdered(c, KEY, true);
        assertTrue(queue.removeIdentity(b));
        mark.finish(true);
        assertSame(c, queue.findByKey(new BigDecimal("3"), KEY));
        assertNull(queue.findByKey(new BigDecimal("2"), KEY));
    }

    @Test public void aCopyAnswersAloneAndLeavesTheOriginalUnchanged() {
        var a = new Member("1", "a");
        var b = new Member("2", "b");
        var queue = queue(true, a, b);
        var copy = queue.copy();
        assertSame(a, copy.findByKey(new BigDecimal("1"), KEY));
        assertTrue(copy.removeIdentity(a));
        assertNull(copy.findByKey(new BigDecimal("1"), KEY));
        assertSame(a, queue.findByKey(new BigDecimal("1"), KEY));
        var c = new Member("3", "c");
        copy.insertOrdered(c, KEY, true);
        assertSame(c, copy.findByKey(new BigDecimal("3"), KEY));
        assertNull(queue.findByKey(new BigDecimal("3"), KEY));
    }

    @Test public void anEquivalentKeyFunctionFindsWhatAnotherOneInserted() {
        var a = new Member("1", "a");
        var queue = queue(true, a, new Member("2", "b"));
        Function<Member, ?> methodReference = Member::key;
        assertSame(a, queue.findByKey(new BigDecimal("1"), methodReference));
    }

    @Test public void membersAppendedWithoutAKeyAreFoundInIterationOrder() {
        var queue = new LinkedOrderedQueue<Member>();
        var x = new Member("4", "x");
        var y = new Member("4", "y");
        queue.add(new Member("6", "z"));
        queue.add(x);
        queue.add(y);
        assertSame(x, queue.findByKey(new BigDecimal("4"), KEY));
        assertTrue(queue.removeIdentity(x));
        assertSame(y, queue.findByKey(new BigDecimal("4"), KEY));
    }

    /** Fails before the index: every lookup reads the key of every member ahead of the match (O(n)). */
    @Test public void aLookupReadsAConstantNumberOfKeys() {
        int size = 10_000, lookups = 1_000;
        var queue = new LinkedOrderedQueue<Member>();
        for (int i = 0; i < size; i++) queue.insertOrdered(new Member(Integer.toString(i), "m" + i), KEY, true);
        var reads = new AtomicLong();
        Function<Member, Object> counting = member -> { reads.incrementAndGet(); return member.key; };
        for (int i = 0; i < lookups; i++) {
            BigDecimal key = BigDecimal.valueOf(size - 1 - (i * 7L) % size);
            assertEquals(0, key.compareTo(queue.findByKey(key, counting).key));
        }
        // One full pass to build an index is allowed; then a few key reads per lookup.
        assertTrue("key reads: " + reads.get(), reads.get() <= size + 4L * lookups);
    }
    /** A member whose key a test may change (what generated code does between a remove and an add). */
    static final class Mutable {
        String key;
        Mutable(String key) { this.key = key; }
        @Override public String toString() { return key; }
    }

    static final Function<Mutable, Object> MUTABLE_KEY = member -> member.key;

    private static LinkedOrderedQueue<Mutable> mutables(Mutable... members) {
        var queue = new LinkedOrderedQueue<Mutable>();
        for (var member : members) queue.insertOrdered(member, MUTABLE_KEY, true);
        return queue;
    }

    /** Remove, assign, add back in place: the member is found by its new key only, and nothing reports a changed key. */
    @Test public void removeAssignAddBackIsFoundByTheNewKeyOnly() {
        var a = new Mutable("A"); var b = new Mutable("B");
        var queue = mutables(a, b);
        queue.removeIdentity(a);
        a.key = "C";
        queue.insertOrdered(a, MUTABLE_KEY, true);
        assertSame(a, queue.findByKey("C", MUTABLE_KEY));
        assertNull(queue.findByKey("A", MUTABLE_KEY));
        assertSame(b, queue.findByKey("B", MUTABLE_KEY));
    }

    /**
     * The path the runtime takes without a checkpoint: each change works on a copy. The copy the member left and the copy
     * it was added back to answer by their own keys; neither reports a changed key.
     */
    @Test public void removeAssignAddBackThroughCopiesReportsNothing() {
        var a = new Mutable("A"); var b = new Mutable("B");
        var original = mutables(a, b);
        var removed = (LinkedOrderedQueue<Mutable>) original.copy();
        removed.removeIdentity(a);
        a.key = "C";
        var added = (LinkedOrderedQueue<Mutable>) removed.copy();
        added.insertOrdered(a, MUTABLE_KEY, true);
        assertSame(a, added.findByKey("C", MUTABLE_KEY));
        assertNull(added.findByKey("A", MUTABLE_KEY));
        assertNull(removed.findByKey("A", MUTABLE_KEY));
        assertNull(removed.findByKey("C", MUTABLE_KEY));
        assertSame(b, removed.findByKey("B", MUTABLE_KEY));
        assertEquals(java.util.List.of(b, a), new java.util.ArrayList<>(added));
    }

    /** The same inside a checkpoint, committed: the new key answers. */
    @Test public void removeAssignAddBackInsideACheckpointReportsNothing() {
        var a = new Mutable("A"); var b = new Mutable("B");
        var queue = mutables(a, b);
        var checkpoint = queue.checkpoint();
        queue.removeIdentity(a);
        a.key = "C";
        queue.insertOrdered(a, MUTABLE_KEY, true);
        checkpoint.finish(true);
        assertSame(a, queue.findByKey("C", MUTABLE_KEY));
        assertNull(queue.findByKey("A", MUTABLE_KEY));
    }

    /**
     * A key changed while the member is in the queue (an instance the compiler cannot see, e.g. the member of a second
     * collection): a lookup by the old key fails loudly; a lookup by the new key misses (partial detection).
     */
    @Test public void aKeyChangedInPlaceFailsALookupByTheOldKey() {
        var a = new Mutable("A"); var b = new Mutable("B");
        var queue = mutables(a, b);
        a.key = "C";
        var failure = assertThrows(IllegalStateException.class, () -> queue.findByKey("A", MUTABLE_KEY));
        assertEquals("ORDER_KEY_CHANGED", failure.getMessage());
        assertNull(queue.findByKey("C", MUTABLE_KEY));
        assertSame(b, queue.findByKey("B", MUTABLE_KEY));
    }
}
