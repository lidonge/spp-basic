package com.servpp.service.runtime;

import static org.junit.Assert.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Random;
import java.util.TreeMap;
import org.junit.Test;
import spp.lib.RecordLadder;
import spp.lib.RecordRing;

/** RecordLadder with RecordRing levels against the reference: a TreeMap of ArrayDeque, including band growth and rollback. */
public class RecordLadderTest {
    private static final int KEY = 3;

    private record Item(long id) { }

    private static final class Fixture extends com.servpp.service.ngr.TestModel {
        final RecordLadder<Object, RecordRing<RecordRing.Level>> ladder;
        final TreeMap<Long, ArrayDeque<Item>> reference = new TreeMap<>();
        final long low, tick;
        long next;

        Fixture(long low, long tick, int count) {
            this.low = low;
            this.tick = tick;
            ladder = new RecordLadder<>(low, tick, count);
        }

        long append(long price, Item item) {
            int at = ladder.indexFor(price);
            var ring = ladder.ring(at);
            if (ring == null) {
                ring = new RecordRing<>(2, price, ladder, at, false, KEY);
                ladder.setRing(at, ring);
                ladder.setLevel(at, price);
            }
            long[] record = new long[8];
            record[0] = item.id;
            record[KEY] = item.id;
            long position = ring.append(item, record, 0, 0);
            reference.computeIfAbsent(price, k -> new ArrayDeque<>()).addLast(item);
            return position;
        }

        void retireFirst(long price) {
            var queue = reference.get(price);
            var ring = ladder.ring(ladder.indexOf(price));
            var item = queue.pollFirst();
            assertSame(item, ring.refs[(int) ring.head & ring.mask]);
            ring.retireAt(ring.head);
            if (queue.isEmpty()) reference.remove(price);
        }

        void check() {
            assertEquals(reference.size(), ladder.liveLevels());
            assertEquals(reference.isEmpty(), ladder.isEmpty());
            int at = ladder.nextLive(0);
            for (var entry : reference.entrySet()) {
                assertEquals(ladder.indexOf(entry.getKey()), at);
                var ring = ladder.ring(at);
                assertEquals(entry.getValue().size(), ring.live());
                var queue = new ArrayList<>(entry.getValue());
                int seen = 0;
                for (long p = ring.head; p < ring.tail; p++)
                    if (ring.refs[(int) p & ring.mask] != null) assertSame(queue.get(seen++), ring.refs[(int) p & ring.mask]);
                assertEquals(queue.size(), seen);
                at = ladder.nextLive(at + 1);
            }
            assertEquals(-1, at);
            int last = ladder.previousLive(ladder.count() - 1);
            if (reference.isEmpty()) assertEquals(-1, last);
            else assertEquals(ladder.indexOf(reference.lastKey()), last);
        }
    }

    @Test public void matchesATreeMapOfQueuesOverRandomOperationsAndBandGrowth() {
        for (long seed = 1; seed <= 30; seed++) {
            var random = new Random(seed);
            var f = new Fixture(500, 5, 20);
            for (int round = 0; round < 1500; round++) {
                int action = random.nextInt(10);
                if (action < 6) {
                    long price = random.nextInt(8) == 0 ? 500 + 5L * (random.nextInt(400) - 100) : 500 + 5L * random.nextInt(20);
                    f.append(price, new Item(f.next++));
                } else if (!f.reference.isEmpty()) {
                    long price = action < 9 ? f.reference.firstKey()
                            : new ArrayList<>(f.reference.keySet()).get(random.nextInt(f.reference.size()));
                    f.retireFirst(price);
                }
                if (round % 25 == 0) f.check();
            }
            f.check();
        }
    }

    @Test public void offGridKeyIsRefused() {
        var ladder = new RecordLadder<Object, RecordRing<?>>(100, 10, 4);
        assertEquals(-1, ladder.indexOf(105));
        assertEquals(-1, ladder.indexOf(140));
        assertEquals(3, ladder.indexOf(130));
        try {
            ladder.indexFor(103);
            fail();
        } catch (IllegalArgumentException expected) {
            assertEquals("LADDER_OFF_TICK", expected.getMessage());
        }
    }

    @Test public void boundsRoundInward() {
        var ladder = new RecordLadder<Object, RecordRing<?>>(100, 10, 10);
        assertEquals(3, RecordLadder.boundLow(ladder.bounds(">=", 125)));
        assertEquals(4, RecordLadder.boundLow(ladder.bounds(">", 130)));
        assertEquals(2, RecordLadder.boundHigh(ladder.bounds("<=", 125)));
        assertEquals(2, RecordLadder.boundHigh(ladder.bounds("<", 130)));
        assertEquals(-1, RecordLadder.boundHigh(ladder.bounds("<", 100)));
        assertEquals(RecordLadder.NO_BOUNDS, ladder.bounds("==", 130));
    }

    @Test public void rollbackRestoresEveryLevel() {
        for (long seed = 1; seed <= 40; seed++) {
            var random = new Random(seed);
            var f = new Fixture(0, 1, 16);
            for (int i = 0; i < 30; i++) f.append(random.nextInt(16), new Item(f.next++));
            for (int tx = 0; tx < 60; tx++) {
                var before = new TreeMap<Long, ArrayDeque<Item>>();
                f.reference.forEach((k, v) -> before.put(k, new ArrayDeque<>(v)));
                var rings = new ArrayList<RecordRing<?>>();
                for (int at = 0; at < f.ladder.count(); at++) if (f.ladder.ring(at) != null) { rings.add(f.ladder.ring(at)); f.ladder.ring(at).checkpoint(); }
                var undo = new ArrayList<Runnable>();
                int steps = random.nextInt(25);
                for (int s = 0; s < steps; s++) {
                    if (random.nextBoolean() || f.reference.isEmpty()) {
                        long price = random.nextInt(16);
                        var item = new Item(f.next++);
                        long position = f.append(price, item);
                        var ring = f.ladder.ring(f.ladder.indexOf(price));
                        undo.add(() -> ring.removeAt(position));
                    } else {
                        long price = f.reference.firstKey();
                        var ring = f.ladder.ring(f.ladder.indexOf(price));
                        long position = ring.head;
                        var item = ring.refs[(int) position & ring.mask];
                        f.retireFirst(price);
                        undo.add(() -> ring.undoRetireAt(position, item));
                    }
                }
                if (random.nextBoolean()) {
                    for (var ring : rings) ring.finish(true);
                } else {
                    for (int i = undo.size() - 1; i >= 0; i--) undo.get(i).run();
                    for (var ring : rings) ring.finish(false);
                    f.reference.clear();
                    f.reference.putAll(before);
                }
                f.check();
            }
        }
    }
}
