package com.servpp.service.ngr;

import static org.junit.Assert.*;

import com.servpp.service.transaction.TransactionContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.Test;
import spp.lib.LinkedOrderedQueue;
import spp.lib.Rollback;
import spp.lib.SppCollection;

/** One ring whose rollback fails must not leave the other rings of the transaction un-rolled-back. */
public class QuantumGraphRingsTest {
    static final class Item extends TestModel {
        final BigDecimal key;
        Item(long key) { this.key = BigDecimal.valueOf(key); }
    }

    @Test public void aFailingRingDoesNotSkipTheOthers() {
        Function<Item, Object> key = i -> i.key;
        var context = new TransactionContext(Map.of());
        var graph = new QuantumGraph(null, "g", g -> { }, context, false);
        graph.bind();
        try {
            RuntimeException boom = new IllegalStateException("boom");
            @SuppressWarnings("unchecked")
            SppCollection<Item> failing = (SppCollection<Item>) java.lang.reflect.Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{SppCollection.class}, (proxy, method, args) -> {
                        if (method.getName().equals("checkpoint")) return (Rollback) commit -> { throw boom; };
                        if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
                        if (method.getName().equals("equals")) return proxy == args[0];
                        throw new UnsupportedOperationException(method.getName());
                    });
            // rings are kept in an identity map (no fixed order): surround the failing one with many
            var rings = new java.util.ArrayList<LinkedOrderedQueue<Item>>();
            for (int i = 0; i < 16; i++) {
                var ring = new LinkedOrderedQueue<Item>();
                ring.insertOrdered(new Item(i), key, true);
                rings.add(ring);
                assertTrue(QuantumGraph.checkpoint(ring));
                if (i == 7) assertTrue(QuantumGraph.checkpoint(failing));
            }
            var saved = rings.stream().map(java.util.ArrayList::new).toList();
            for (var ring : rings) ring.removeIdentity(ring.get(0));
            try {
                QuantumGraph.finishRings(context, false);
                fail("the ring failure must surface");
            } catch (IllegalStateException e) {
                assertSame(boom, e);
            }
            for (int i = 0; i < rings.size(); i++) assertEquals("ring " + i, saved.get(i), rings.get(i));
            var first = rings.get(0);
            // the open checkpoints are gone: a new one can be taken
            assertTrue(QuantumGraph.checkpoint(first));
            QuantumGraph.finishRings(context, true);
        } finally {
            QuantumGraph.release(context);
        }
    }
}
