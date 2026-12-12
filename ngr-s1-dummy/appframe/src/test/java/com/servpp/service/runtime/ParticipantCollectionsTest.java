package com.servpp.service.runtime;

import java.math.BigDecimal;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class ParticipantCollectionsTest {
    private record Item(BigDecimal key, BigDecimal balance) { }

    @Test public void optionalCollectionsStayAbsentAndTypedElementsAreRetained() {
        assertNull(ParticipantCollections.array(null,String.class));
        assertNull(ParticipantCollections.list((String[])null));
        assertArrayEquals(new String[]{"a","b"},(String[])ParticipantCollections.array(List.of("a","b"),String.class));
    }
    @Test public void appendProducesIndependentSequencesForModelsAndParameters() {
        var original = List.of("a");
        var result = ParticipantCollections.append(original, "b");
        assertEquals(List.of("a", "b"), result); assertEquals(List.of("a"), original);
        assertEquals(List.of("a", "b"), ParticipantCollections.append(new String[]{"a"}, "b"));
        assertThrows(IllegalArgumentException.class, () -> ParticipantCollections.append(null, "a"));
        assertThrows(IllegalArgumentException.class, () -> ParticipantCollections.append(original, null));
    }
    @Test public void primitiveCollectionsDoNotRequireBusinessBoxing() {
        assertArrayEquals(new int[]{1,2},(int[])ParticipantCollections.array(List.of(1,2),int.class));
        assertEquals(List.of(1,2),ParticipantCollections.<Integer>list(new int[]{1,2}));
    }

    @Test public void insertsByKeyStablyAndRejectsDuplicateKeysByNumericValue() {
        Item old = new Item(new BigDecimal("2.0"), BigDecimal.ZERO);
        Item next = new Item(new BigDecimal("2.00"), BigDecimal.ZERO);
        Item low = new Item(BigDecimal.ONE, BigDecimal.ZERO);
        var sorted = ParticipantCollections.insert(List.of(old), low, Item::key, true);
        assertEquals(List.of(low, old), sorted);
        assertEquals(List.of(low, old, next), ParticipantCollections.insert(sorted, next, Item::key, false));
        assertEquals("PARTICIPANT_ARRAY_DUPLICATE_KEY", assertThrows(IllegalStateException.class,
                () -> ParticipantCollections.insert(sorted, next, Item::key, true)).getMessage());
    }

    @Test public void appendsAndRemovesOnlyTheNamedReference() {
        Item original = new Item(BigDecimal.ONE, BigDecimal.ZERO);
        Item equivalent = new Item(BigDecimal.ONE, BigDecimal.ZERO);
        var plain = ParticipantCollections.insert(List.of(original), equivalent, null, false);
        assertSame(equivalent, ParticipantCollections.last(plain));
        var after = ParticipantCollections.remove(plain, equivalent, item -> ParticipantCollections.zero(item.balance()));
        assertEquals(1, ParticipantCollections.length(after));
        assertSame(original, ParticipantCollections.first(after));
        Item funded = new Item(BigDecimal.ONE, BigDecimal.ONE);
        assertEquals("QUANTUM_REMOVE_NONZERO", assertThrows(IllegalStateException.class,
                () -> ParticipantCollections.remove(List.of(funded), funded,
                        item -> ParticipantCollections.zero(item.balance()))).getMessage());
    }

    @Test public void selectionKeepsTheSourceOrderAndElementReferences() {
        Item first = new Item(BigDecimal.ONE, BigDecimal.ZERO);
        Item second = new Item(BigDecimal.TEN, BigDecimal.ZERO);
        Item third = new Item(BigDecimal.TWO, BigDecimal.ZERO);
        var selected = ParticipantCollections.filter(List.of(first, second, third), item -> item.key().compareTo(BigDecimal.TWO) >= 0);
        assertEquals(List.of(second, third), selected);
        assertSame(second, ParticipantCollections.first(selected));
        assertSame(third, ParticipantCollections.last(selected));
        assertEquals(List.of(third, second), ParticipantCollections.reverse(selected));
        assertEquals(2, ParticipantCollections.length(selected));
        assertNull(ParticipantCollections.first(List.of()));
        assertNull(ParticipantCollections.last(List.of()));
    }
}
