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
    static final class Item {
        final BigDecimal key;
        final long seq;
        Item(BigDecimal key, long seq) { this.key = key; this.seq = seq; }
        @Override public String toString() { return key + "#" + seq; }
    }

    static final Function<Item, Object> KEY = item -> item.key;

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

    @Test public void wordIndexPreservesEveryKeyAfterGrowthAndDeletion() {
        var index = new spp.lib.LongKeyIndex<String>();
        var reference = new HashMap<Long, String>();
        var random = new Random(42811);
        long[] keys = random.longs(400).toArray();
        keys[0] = 0;
        keys[1] = Long.MIN_VALUE;
        keys[2] = Long.MAX_VALUE;
        for (int round = 0; round < 20000; round++) {
            long key = keys[random.nextInt(keys.length)];
            if (random.nextBoolean()) {
                String value = Integer.toString(round);
                reference.put(key, value);
                index.put(key, value);
            } else {
                reference.remove(key);
                index.remove(key);
            }
            if (round % 80 == 0) for (long check : keys) assertSame(reference.get(check), index.get(check));
        }
    }

    @Test public void generalRingAcceptsArbitraryKeysWithEitherStoragePolicy() {
        for (boolean reuse : new boolean[]{false, true})
            for (boolean unique : new boolean[]{false, true})
                run("general ring", 2000, new Random(832), new RingList<>(),
                        create("spp.lib.GeneralRing", "reuseSlots", Boolean.toString(reuse)),
                        unique, SppLibCollectionsTest::anyKey, false);
    }

    @Test public void generalRingKeepsAnOpenCursorAcrossRetirementAndReuse() {
        var ring = new spp.lib.GeneralRing<String>();
        ring.addAll(List.of("a", "b", "c"));
        var cursor = ring.iterator();
        assertEquals("a", cursor.next());
        var transaction = ring.checkpoint();
        ring.removeFirst();
        ring.removeFirst();
        transaction.finish(true);
        ring.addAll(List.of("d", "e"));
        assertEquals("c", cursor.next());
        transaction = ring.checkpoint();
        assertEquals("c", ring.removeFirst());
        ring.add(0, "f");
        transaction.finish(false);
        assertEquals(List.of("c", "d", "e"), ring);
        assertEquals("d", cursor.next());
        assertEquals("e", cursor.next());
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

    @Test public void checkpointRollbackRestoresTheExactOrder() {
        for (String type : new String[]{"spp.lib.MonotonicFifoRing", "spp.lib.SteppedOrderedMap"}) {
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
        for (String type : new String[]{"spp.lib.MonotonicFifoRing", "spp.lib.SteppedOrderedMap"}) {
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
