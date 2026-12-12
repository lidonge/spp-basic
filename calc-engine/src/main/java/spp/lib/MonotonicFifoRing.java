package spp.lib;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;

/**
 * A first-in-first-out ring for a collection whose order key only ever grows: every insert is an append, and a key
 * lower than the last member's fails loudly (never silently reordered). Retiring the oldest member is O(1).
 * Parameter {@code capacity}: initial slots (rounded up to a power of two, default 64); a hint only.
 */
public final class MonotonicFifoRing<E> extends AbstractJournaledCollection<E> implements HotBookCapability.Queue {
    private Object[] slots = new Object[64];
    private int head;
    private int size;

    @Override public void configure(Map<String, String> params) {
        for (var entry : params.entrySet()) {
            if (isLayoutHint(entry.getKey())) continue; // hints for the hosted record layout, ignored here
            if (!entry.getKey().equals("capacity"))
                throw new IllegalArgumentException("MonotonicFifoRing: unknown parameter " + entry.getKey());
            int wanted = Integer.parseInt(entry.getValue());
            if (wanted < 1) throw new IllegalArgumentException("MonotonicFifoRing: capacity must be positive");
            slots = new Object[Integer.highestOneBit(Math.max(1, wanted - 1)) << 1];
        }
    }

    @Override public int size() { return size; }

    @SuppressWarnings("unchecked")
    @Override public E get(int index) {
        java.util.Objects.checkIndex(index, size);
        return (E) slots[(head + index) & (slots.length - 1)];
    }

    @Override protected int doInsert(E element, Function<E, ?> key, boolean unique) {
        if (key != null) {
            if (size > 0) {
                int order = compare(key.apply(get(size - 1)), key.apply(element));
                if (order == 0 && unique) throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
                if (order > 0) throw new IllegalStateException("SPP_COLLECTION_NOT_MONOTONIC: key is lower than the last member's");
            }
        }
        if (size == slots.length) grow();
        slots[(head + size) & (slots.length - 1)] = element;
        return size++;
    }

    private void grow() {
        var bigger = new Object[slots.length * 2];
        for (int i = 0; i < size; i++) bigger[i] = slots[(head + i) & (slots.length - 1)];
        slots = bigger;
        head = 0;
    }

    @Override protected int doRetire(Object element) {
        for (int i = 0; i < size; i++) {
            if (slots[(head + i) & (slots.length - 1)] != element) continue;
            removeAt(i);
            return i;
        }
        return -1;
    }

    private void removeAt(int index) {
        int mask = slots.length - 1;
        if (index == 0) {
            slots[head] = null;
            head = (head + 1) & mask;
        } else {
            for (int i = index; i + 1 < size; i++) slots[(head + i) & mask] = slots[(head + i + 1) & mask];
            slots[(head + size - 1) & mask] = null;
        }
        size--;
    }

    private void insertAt(int index, Object element) {
        if (size == slots.length) grow();
        int mask = slots.length - 1;
        if (index == 0) {
            head = (head - 1) & mask;
            slots[head] = element;
        } else {
            for (int i = size; i > index; i--) slots[(head + i) & mask] = slots[(head + i - 1) & mask];
            slots[(head + index) & mask] = element;
        }
        size++;
    }

    @Override protected void undoInsert(E element, int token) { removeAt(size - 1); }

    @Override protected void undoRetire(E element, int token) { insertAt(token, element); }

    @Override protected AbstractJournaledCollection<E> emptyLike() {
        var copy = new MonotonicFifoRing<E>();
        copy.slots = new Object[slots.length];
        return copy;
    }

    @Override public void clear() {
        Arrays.fill(slots, null);
        head = 0;
        size = 0;
    }
}
