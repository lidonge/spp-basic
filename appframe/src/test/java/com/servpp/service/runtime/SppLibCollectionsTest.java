package com.servpp.service.runtime;

import static org.junit.Assert.*;

import com.servpp.calc.RingList;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.function.Function;
import org.junit.Test;
import spp.lib.*;

/** Property tests of the system library: every class must behave exactly like the default RingList. */
public class SppLibCollectionsTest {
    static final class Item extends com.servpp.service.ngr.TestModel {
        final BigDecimal key;
        final long seq;
        Item(BigDecimal key, long seq) { this.key = key; this.seq = seq; }
        @Override public String toString() { return key + "#" + seq; }
    }

    static final Function<Item, Object> KEY = item -> item.key;

    @Test public void keyedLookupUsesTheOrderingOfTheUniqueIndex() {
        var item = new Item(new BigDecimal("7.00"), 1);
        assertSame(item, ParticipantCollections.findByKey(List.of(item), new BigDecimal("7.0"), KEY));
        assertNull(ParticipantCollections.findByKey(List.of(item), 8L, KEY));
    }

    private static void assertSameMembers(List<Item> expected, List<Item> actual, String context) {
        assertEquals(context + " size", expected.size(), actual.size());
        var left = expected.iterator();
        var right = actual.iterator();
        for (int i = 0; left.hasNext(); i++) assertSame(context + " member " + i, left.next(), right.next());
        assertFalse(right.hasNext());
        for (int i = 0; i < expected.size(); i += Math.max(1, expected.size() / 7))
            assertSame(context + " get " + i, expected.get(i), actual.get(i));
    }

    private static void run(String name, int rounds, Random random, SppCollection<Item> reference,
                            SppCollection<Item> candidate, boolean unique, Function<Random, BigDecimal> keys, boolean monotonic) {
        long seq = 0;
        BigDecimal last = BigDecimal.ZERO;
        var members = new ArrayList<Item>();
        for (int round = 0; round < rounds; round++) {
            int action = random.nextInt(10);
            String context = name + " round " + round;
            if (action < 6 || members.isEmpty()) {
                BigDecimal key = monotonic ? (last = last.add(BigDecimal.valueOf(random.nextInt(unique ? 3 : 2) + (unique ? 1 : 0)))) : keys.apply(random);
                var item = new Item(key, seq++);
                String expectedFailure = failure(() -> reference.insertOrdered(item, KEY, unique));
                String actualFailure = failure(() -> candidate.insertOrdered(item, KEY, unique));
                assertEquals(context + " insert outcome of " + item, expectedFailure, actualFailure);
                if (expectedFailure == null) members.add(item);
            } else if (action < 9) {
                var victim = members.remove(random.nextInt(members.size()));
                assertEquals(context, reference.removeIdentity(victim), candidate.removeIdentity(victim));
            } else {
                var outsider = new Item(BigDecimal.ONE, -1);
                assertFalse(reference.removeIdentity(outsider));
                assertFalse(candidate.removeIdentity(outsider));
            }
            assertSameMembers(reference, candidate, context);
            assertEquals(reference.isEmpty() ? null : reference.getFirst(), candidate.best());
            assertEquals(reference.isEmpty() ? null : reference.getLast(), candidate.worst());
            for (var member : members) {
                assertTrue(candidate.containsIdentity(member));
                if (unique) assertSame(member, candidate.findByKey(member.key, KEY));
                else assertEquals(0, member.key.compareTo(candidate.findByKey(member.key, KEY).key));
            }
            assertNull(candidate.findByKey(new BigDecimal("-12345.6789"), KEY));
        }
    }

    private static String failure(Runnable action) {
        try { action.run(); return null; } catch (IllegalStateException failure) { return failure.getMessage(); }
    }

    private static SppCollection<Item> create(String type, String... params) {
        var text = new StringBuilder(type);
        for (int i = 0; i < params.length; i += 2) text.append(';').append(params[i]).append('=').append(params[i + 1]);
        return CollectionBinding.of(text.toString()).create();
    }

    @Test public void fifoRingMatchesTheDefaultRingForMonotonicKeys() {
        for (boolean unique : new boolean[]{false, true})
            for (long seed = 1; seed <= 20; seed++)
                run("fifo seed " + seed, 400, new Random(seed), new RingList<>(), create("spp.lib.MonotonicFifoRing", "capacity", "2"),
                        unique, null, true);
    }

    @Test public void fifoRingFailsLoudlyOnAKeyBelowTheLastOne() {
        var ring = new MonotonicFifoRing<Item>();
        ring.insertOrdered(new Item(BigDecimal.TEN, 0), KEY, false);
        var failure = assertThrows(IllegalStateException.class, () -> ring.insertOrdered(new Item(BigDecimal.ONE, 1), KEY, false));
        assertTrue(failure.getMessage().startsWith("SPP_COLLECTION_NOT_MONOTONIC"));
        assertEquals(1, ring.size());
        var duplicate = assertThrows(IllegalStateException.class, () -> ring.insertOrdered(new Item(BigDecimal.TEN, 2), KEY, true));
        assertEquals("PARTICIPANT_ARRAY_DUPLICATE_KEY", duplicate.getMessage());
    }

    private static BigDecimal anyKey(Random random) {
        return switch (random.nextInt(5)) {
            case 0 -> BigDecimal.valueOf(5000 + random.nextInt(40), 2);                  // on the grid, in range
            case 1 -> BigDecimal.valueOf(5000 + random.nextInt(40) * 5 + 3, 3);          // off the grid
            case 2 -> BigDecimal.valueOf(random.nextInt(200) - 100, 1);                  // below range, negative
            case 3 -> BigDecimal.valueOf(900000 + random.nextInt(50), 2);                // above range
            default -> BigDecimal.valueOf(5000 + random.nextInt(40), 2).setScale(5);     // grid key with other scale
        };
    }

    @Test public void linkedQueueHandlesEqualKeysAndOutOfOrderArrivals() {
        for (boolean unique : new boolean[]{false, true})
            run("linked", 500, new Random(43), new RingList<>(), create("spp.lib.LinkedOrderedQueue"), unique,
                    SppLibCollectionsTest::anyKey, false);
    }

    @Test public void steppedMapMatchesTheDefaultRingForAnyKeys() {
        for (long seed = 1; seed <= 30; seed++)
            run("stepped seed " + seed, 500, new Random(seed), new RingList<>(),
                    create("spp.lib.SteppedOrderedMap", "step", "0.01", "low", "50.00", "slots", "50"), true,
                    SppLibCollectionsTest::anyKey, false);
    }

    @Test public void steppedMapIsCorrectWithoutAnyHint() {
        for (long seed = 1; seed <= 10; seed++)
            run("unhinted seed " + seed, 300, new Random(seed), new RingList<>(), create("spp.lib.SteppedOrderedMap"), true,
                    SppLibCollectionsTest::anyKey, false);
    }

    /** The restore path of a failed transaction: remove, add, clear(), addAll(originals) inside a checkpoint, then rollback. */
    @Test public void clearInsideACheckpointIsUndoneByTheRollback() {
        List<SppCollection<Item>> collections = List.of(new LinkedOrderedQueue<Item>(), new MonotonicFifoRing<Item>(),
                new SteppedOrderedMap<Item>());
        for (var collection : collections) {
            String name = collection.getClass().getSimpleName();
            var a = new Item(BigDecimal.ONE, 1);
            var b = new Item(BigDecimal.valueOf(2), 2);
            var c = new Item(BigDecimal.valueOf(3), 3);
            collection.insertOrdered(a, KEY, true);
            collection.insertOrdered(b, KEY, true);
            var mark = collection.checkpoint();
            collection.removeIdentity(a);
            collection.insertOrdered(c, KEY, true);
            collection.clear();
            assertEquals(name, 0, collection.size());
            assertFalse(name, collection.containsIdentity(b));
            collection.insertOrdered(a, KEY, true);
            collection.insertOrdered(b, KEY, true);
            mark.finish(false);
            assertSameMembers(List.of(a, b), collection, name + " after rollback");
            assertTrue(name, collection.containsIdentity(a) && collection.containsIdentity(b));
            assertFalse(name, collection.containsIdentity(c));
            var commit = collection.checkpoint();
            collection.clear();
            commit.finish(true);
            assertEquals(name + " cleared and committed", 0, collection.size());
        }
    }

    /** clear() + addAll(originals) (the participant restore) keeps the key order and is undone by a rollback. */
    @Test public void steppedMapAddAllReusesTheOrderKeyAndStaysJournaled() {
        var map = new SteppedOrderedMap<Item>();
        var a = new Item(BigDecimal.ONE, 1);
        var b = new Item(BigDecimal.valueOf(2), 2);
        map.insertOrdered(b, KEY, true);
        map.insertOrdered(a, KEY, true);
        var mark = map.checkpoint();
        map.clear();
        assertTrue(map.addAll(List.of(b, a)));
        assertSameMembers(List.of(a, b), map, "after addAll");
        mark.finish(false);
        assertSameMembers(List.of(a, b), map, "after rollback");
        assertSameMembers(List.of(a, b), map.copy(), "copy");
        assertTrue(map.copy().addAll(List.of(new Item(BigDecimal.TEN, 3))));
    }

    static final class Movable extends com.servpp.service.ngr.TestModel {
        BigDecimal key;
        Movable(long key) { this.key = BigDecimal.valueOf(key); }
        @Override public String toString() { return String.valueOf(key); }
    }

    /** A member retired and then re-keyed in the same checkpoint goes back under the key it was stored with. */
    @Test public void steppedMapRollbackReinsertsARetiredMemberUnderItsRecordedKey() {
        Function<Movable, Object> key = m -> m.key;
        var map = new SteppedOrderedMap<Movable>();
        var a = new Movable(1);
        var b = new Movable(2);
        map.insertOrdered(a, key, true);
        map.insertOrdered(b, key, true);
        var mark = map.checkpoint();
        map.removeIdentity(a);
        a.key = BigDecimal.valueOf(2); // a's key field now equals b's: recomputing it on undo collides
        mark.finish(false);
        assertEquals(2, map.size());
        assertEquals(List.of(a, b), new ArrayList<>(map));
        assertSame(a, map.findByKey(BigDecimal.ONE, key));
        assertSame(b, map.findByKey(BigDecimal.valueOf(2), key));
    }

    @Test public void checkpointRollbackRestoresTheExactOrder() {
        for (String type : new String[]{"spp.lib.MonotonicFifoRing", "spp.lib.SteppedOrderedMap", "spp.lib.LinkedOrderedQueue"}) {
            boolean fifo = type.endsWith("Ring");
            for (long seed = 1; seed <= 20; seed++) {
                var random = new Random(seed);
                SppCollection<Item> collection = create(type);
                var model = new RingList<Item>();
                long seq = 0;
                BigDecimal last = BigDecimal.ZERO;
                for (int block = 0; block < 30; block++) {
                    var saved = new ArrayList<>(collection);
                    var mark = collection.checkpoint();
                    var modelMark = model.checkpoint();
                    for (int op = 0; op < 6; op++) {
                        if (random.nextInt(3) > 0 || collection.isEmpty()) {
                            BigDecimal key = fifo ? (last = last.add(BigDecimal.ONE)) : anyKey(random);
                            var item = new Item(key, seq++);
                            String a = failure(() -> model.insertOrdered(item, KEY, true));
                            assertEquals(a, failure(() -> collection.insertOrdered(item, KEY, true)));
                        } else {
                            var victim = collection.get(random.nextInt(collection.size()));
                            assertTrue(model.removeIdentity(victim));
                            assertTrue(collection.removeIdentity(victim));
                        }
                        assertSameMembers(model, collection, type + " block " + block);
                    }
                    boolean commit = random.nextBoolean();
                    mark.finish(commit);
                    modelMark.finish(commit);
                    assertSameMembers(model, collection, type + " after finish " + commit);
                    if (!commit) assertSameMembers(saved, collection, type + " restored");
                }
            }
        }
    }

    @Test public void copyIsIndependent() {
        for (String type : new String[]{"spp.lib.MonotonicFifoRing", "spp.lib.SteppedOrderedMap", "spp.lib.LinkedOrderedQueue"}) {
            SppCollection<Item> original = create(type);
            for (int i = 1; i <= 5; i++) original.insertOrdered(new Item(BigDecimal.valueOf(i), i), KEY, true);
            var copy = original.copy();
            assertSameMembers(original, copy, type);
            copy.removeIdentity(copy.getFirst());
            assertEquals(5, original.size());
            assertEquals(4, copy.size());
        }
    }

    @Test public void participantCollectionsAgreeWithTheDefaultRingThroughInsertAndRemove() {
        for (long seed = 1; seed <= 20; seed++) {
            var random = new Random(seed);
            String binding = "spp.lib.SteppedOrderedMap;step=0.01;low=50.00;slots=100";
            List<Item> plain = new RingList<>();
            List<Item> bound = new ArrayList<>();
            var members = new ArrayList<Item>();
            long seq = 0;
            for (int round = 0; round < 300; round++) {
                if (random.nextInt(3) > 0 || members.isEmpty()) {
                    var item = new Item(anyKey(random), seq++);
                    boolean duplicate = members.stream().anyMatch(m -> m.key.compareTo(item.key) == 0);
                    List<Item> afterPlain, afterBound;
                    try { afterPlain = ParticipantCollections.ringInsert(plain, item, KEY, true); } catch (IllegalStateException e) { afterPlain = null; }
                    try { afterBound = ParticipantCollections.boundInsert(bound, item, KEY, true, binding); } catch (IllegalStateException e) { afterBound = null; }
                    assertEquals(duplicate, afterPlain == null);
                    assertEquals(duplicate, afterBound == null);
                    if (!duplicate) { plain = afterPlain; bound = afterBound; members.add(item); }
                } else {
                    var victim = members.remove(random.nextInt(members.size()));
                    plain = ParticipantCollections.ringRemove(plain, victim, x -> true);
                    bound = ParticipantCollections.boundRemove(bound, victim, x -> true, KEY, true, binding);
                }
                assertSameMembers(plain, bound, "participant seed " + seed + " round " + round);
            }
        }
    }

    @Test public void boundRowsResetEveryWordToTheAbsentValueOnReuse() {
        LongRowStore store = new LongColumnStore(1);
        long absent = Long.MIN_VALUE;
        long[] balance = store.addColumn(absent);
        long[] reserved = store.addColumn(absent);
        int first = store.tryAllocate(absent);
        assertEquals(0, first);
        balance[first] = 42;
        reserved[first] = 11;
        assertEquals(-1, store.tryAllocate(absent));
        assertEquals(42, balance[first]);
        store.release(first);
        assertEquals(0, store.size());
        assertEquals(first, store.tryAllocate(absent));
        assertEquals(absent, balance[first]);
        assertEquals(absent, reserved[first]);
    }

    @Test public void columnStoreValidatesItsOwnParameters() {
        var store = LongRowStore.create("spp.lib.LongColumnStore;columns=a,b;capacity=8");
        assertEquals(java.util.List.of("a", "b"), store.columns());
        assertEquals(8, store.capacity());
        for (var bad : java.util.List.of(java.util.Map.of("columns", "a"), java.util.Map.of("capacity", "8"),
                java.util.Map.of("columns", "a", "capacity", "0"), java.util.Map.of("columns", "a,a", "capacity", "8"),
                java.util.Map.of("columns", "a", "capacity", "8", "extra", "1")))
            assertThrows(IllegalArgumentException.class, () -> new LongColumnStore().configure(bad));
    }

    @Test public void columnStoreMatchesAMapOfRows() {
        for (long seed = 1; seed <= 20; seed++) {
            var random = new Random(seed);
            var store = new LongColumnStore(3, 50);
            var model = new HashMap<Integer, long[]>();
            for (int round = 0; round < 2000; round++) {
                int action = random.nextInt(4);
                if (action == 0) {
                    if (model.size() == 50) {
                        assertEquals("COLUMN_STORE_FULL", assertThrows(IllegalStateException.class, store::allocate).getMessage());
                    } else {
                        int position = store.allocate();
                        assertNull(model.put(position, new long[3]));
                    }
                } else if (action == 1 && !model.isEmpty()) {
                    int position = new ArrayList<>(model.keySet()).get(random.nextInt(model.size()));
                    store.release(position);
                    model.remove(position);
                } else if (!model.isEmpty()) {
                    int position = new ArrayList<>(model.keySet()).get(random.nextInt(model.size()));
                    int column = random.nextInt(3);
                    long delta = random.nextLong() >> 20;
                    store.add(column, position, delta);
                    model.get(position)[column] += delta;
                }
                assertEquals(model.size(), store.size());
                for (var row : model.entrySet())
                    for (int column = 0; column < 3; column++) assertEquals(row.getValue()[column], store.get(column, row.getKey()));
            }
        }
    }
}
