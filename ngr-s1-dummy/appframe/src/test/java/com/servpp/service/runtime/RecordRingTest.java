package com.servpp.service.runtime;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Test;
import spp.lib.RecordRing;

/**
 * RecordRing against the reference: a list of slots where an append goes in front of every higher key but stops at a
 * retired slot (a tombstone is a barrier), ties in arrival order, including exact rollback.
 */
public class RecordRingTest {
    private static final int KEY = 3;

    private record Item(long key, long payload) { }

    private static List<Item> contents(RecordRing<?> ring) {
        var out = new ArrayList<Item>();
        for (long p = ring.head; p < ring.tail; p++) {
            int i = (int) p & ring.mask;
            if (ring.refs[i] == null) continue;
            var item = (Item) ring.refs[i];
            assertEquals(item.key, ring.words[(i << 3) + KEY]);
            assertEquals(item.payload, ring.words[i << 3]);
            assertEquals(item.payload ^ 77, ring.cols[i]);
            out.add(item);
        }
        return out;
    }

    private static long append(RecordRing<?> ring, List<Item> reference, Item item) {
        long[] record = new long[8];
        record[0] = item.payload;
        record[KEY] = item.key;
        long position = ring.append(item, record, 0, item.payload ^ 77);
        int at = reference.size();
        while (at > 0 && (reference.get(at - 1) == null ? Long.MIN_VALUE : reference.get(at - 1).key) > item.key) at--;
        reference.add(at, item);
        assertEquals(at, position);
        return position;
    }

    private static long retire(RecordRing<?> ring, List<Item> reference, int index) {
        reference.set(index, null);
        ring.retireAt(index);
        return index;
    }

    private static List<Item> live(List<Item> reference) {
        var out = new ArrayList<Item>();
        for (var item : reference) if (item != null) out.add(item);
        return out;
    }

    private static int randomLive(List<Item> reference, Random random) {
        var indexes = new ArrayList<Integer>();
        for (int i = 0; i < reference.size(); i++) if (reference.get(i) != null) indexes.add(i);
        return indexes.get(random.nextInt(indexes.size()));
    }

    @Test public void matchesTheReferenceOverRandomOperations() {
        for (long seed = 1; seed <= 40; seed++) {
            for (boolean bulk : new boolean[]{false, true}) {
                var random = new Random(seed);
                var ring = new RecordRing<>(1 + random.nextInt(4), 0, null, -1, bulk, KEY);
                var reference = new ArrayList<Item>();
                long counter = 0;
                for (int round = 0; round < 3000; round++) {
                    int action = random.nextInt(10);
                    if (action < 5) {
                        long key = random.nextInt(4) == 0 ? random.nextInt(50) : 1000 + counter / 2;
                        append(ring, reference, new Item(key, counter++));
                    } else if (!live(reference).isEmpty()) {
                        int index = action < 8 ? reference.indexOf(live(reference).get(0)) : randomLive(reference, random);
                        retire(ring, reference, index);
                    }
                    assertEquals(live(reference).size(), ring.live());
                    if (round % 50 == 0) assertEquals(live(reference), contents(ring));
                }
                assertEquals(live(reference), contents(ring));
            }
        }
    }

    @Test public void rollbackRestoresTheRingExactly() {
        for (long seed = 1; seed <= 60; seed++) {
            var random = new Random(seed);
            var ring = new RecordRing<>(2, 0, null, -1, seed % 2 == 0, KEY);
            var reference = new ArrayList<Item>();
            long counter = 0;
            for (int i = 0; i < 20; i++) append(ring, reference, new Item(counter, counter++));
            for (int transaction = 0; transaction < 80; transaction++) {
                var before = new ArrayList<>(reference);
                ring.checkpoint();
                var undo = new ArrayList<Runnable>();
                int steps = random.nextInt(40);
                for (int s = 0; s < steps; s++) {
                    if (random.nextInt(3) != 0 || live(reference).isEmpty()) {
                        long key = random.nextInt(3) == 0 ? random.nextInt((int) counter + 1) : counter + 5;
                        var item = new Item(key, counter++);
                        long position = append(ring, reference, item);
                        undo.add(() -> ring.removeAt(position));
                    } else {
                        int index = randomLive(reference, random);
                        var item = reference.get(index);
                        long position = retire(ring, reference, index);
                        undo.add(() -> ring.undoRetireAt(position, item));
                    }
                    assertEquals(live(reference), contents(ring));
                }
                boolean commit = random.nextBoolean();
                if (commit) ring.finish(true);
                else {
                    for (int i = undo.size() - 1; i >= 0; i--) undo.get(i).run();
                    ring.finish(false);
                    reference = new ArrayList<>(before);
                }
                assertEquals(live(reference).size(), ring.live());
                assertEquals(live(reference), contents(ring));
            }
        }
    }

    private static final class Marked {
        long position;
    }

    private static final class TrackedRing extends RecordRing<RecordRing.Level> {
        TrackedRing(int capacity) { super(capacity, 0, null, -1, false, KEY); }

        @Override protected boolean tracked(Object ref) { return ref instanceof Marked; }

        @Override protected void replaced(Object ref, long position) { ((Marked) ref).position = position; }
    }

    @Test public void trackedReferencesKnowTheirPositionAcrossShiftsAndGrowth() {
        var ring = new TrackedRing(1);
        var marks = new ArrayList<Marked>();
        var random = new Random(5);
        for (int i = 0; i < 500; i++) {
            long[] record = new long[8];
            record[KEY] = random.nextInt(100);
            var mark = new Marked();
            mark.position = ring.append(mark, record, 0, 0);
            marks.add(mark);
            for (var m : marks) assertSame(m, ring.refs[(int) m.position & ring.mask]);
        }
    }

    @Test public void levelListenerSeesFirstAndLast() {
        var events = new ArrayList<String>();
        RecordRing.Level listener = (index, live) -> events.add(index + ":" + live);
        var ring = new RecordRing<>(2, 9, listener, 7, false, KEY);
        var item = new Item(1, 1);
        long[] record = new long[8];
        long a = ring.append(item, record, 0, 0), b = ring.append(item, record, 0, 0);
        ring.retireAt(a);
        ring.retireAt(b);
        assertEquals(List.of("7:true", "7:false"), events);
    }
}
