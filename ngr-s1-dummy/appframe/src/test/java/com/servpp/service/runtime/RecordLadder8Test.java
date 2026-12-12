package com.servpp.service.runtime;

import static org.junit.Assert.*;

import java.util.ArrayDeque;
import java.util.Random;
import java.util.TreeMap;
import org.junit.Test;
import spp.lib.RecordLadder8;

/** RecordLadder8 against the reference: a TreeMap of ArrayDeque of 2-word records. */
public class RecordLadder8Test {
    @Test public void matchesATreeMapOfQueuesOverRandomOperations() {
        for (long seed = 1; seed <= 25; seed++) {
            var random = new Random(seed);
            int slots = 200;
            var ladder = new RecordLadder8(slots);
            var reference = new TreeMap<Integer, ArrayDeque<long[]>>();
            for (int round = 0; round < 4000; round++) {
                int action = random.nextInt(10);
                if (action < 6) {
                    int key = random.nextInt(slots);
                    long a = random.nextLong(), b = random.nextLong();
                    int base = ladder.append(key);
                    long[] ring = ladder.words(key);
                    ring[base] = a;
                    ring[base + 1] = b;
                    reference.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(new long[]{a, b});
                } else if (!reference.isEmpty()) {
                    int key = action < 9 ? reference.firstKey() : new java.util.ArrayList<>(reference.keySet()).get(random.nextInt(reference.size()));
                    int take = 1 + random.nextInt(3);
                    int h = ladder.head(key), n = ladder.tail(key);
                    long[] ring = ladder.words(key);
                    for (int i = 0; i < take && h < n; i++) {
                        int base = ladder.base(key, h);
                        var expected = reference.get(key).pollFirst();
                        assertEquals(expected[0], ring[base]);
                        assertEquals(expected[1], ring[base + 1]);
                        h++;
                    }
                    ladder.head(key, h);
                    if (reference.get(key).isEmpty()) reference.remove(key);
                }
                assertEquals(reference.isEmpty() ? -1 : reference.firstKey(), ladder.first());
                assertEquals(reference.isEmpty() ? -1 : reference.lastKey(), ladder.last());
                int probe = random.nextInt(slots);
                Integer higher = reference.higherKey(probe);
                assertEquals(higher == null ? -1 : higher, ladder.next(probe));
                for (var entry : reference.entrySet()) {
                    assertEquals(entry.getValue().size(), ladder.tail(entry.getKey()) - ladder.head(entry.getKey()));
                }
            }
        }
    }

    @Test public void ringsGrowWithoutLosingOrder() {
        var ladder = new RecordLadder8(4);
        for (int i = 0; i < 1000; i++) ladder.words(2);
        for (int i = 0; i < 1000; i++) {
            int base = ladder.append(2);
            ladder.words(2)[base] = i;
        }
        int h = ladder.head(2);
        for (int i = 0; i < 1000; i++) assertEquals(i, ladder.words(2)[ladder.base(2, h++)]);
    }
}
