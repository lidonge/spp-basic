package com.servpp.calc;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/** A single-writer circular sequence. Iterators read the current tail on each advance. */
public class RingList<E> extends AbstractList<E> implements spp.lib.SppCollection<E> {
    private static final class Slot<E> extends spp.lib.MembershipPool.Slot<Slot<E>> {
        E value;
        boolean observed;
        long position;
        boolean retired;

        Slot(E value, long position) {
            this.value = value;
            this.position = position;
        }
    }

    private Object[] slots = new Object[8];
    private long head;
    private long tail;
    private int size;
    private Checkpoint checkpoint;
    private final IdentityHashMap<E, Slot<E>> members = new IdentityHashMap<>();
    private int duplicateSlots;
    private spp.lib.MembershipPool<Slot<E>> spares;

    /** Selects reusable membership slots for the APP library implementation. */
    protected final void reuseSlots(boolean enabled) {
        spares = enabled ? new spp.lib.MembershipPool<>() : null;
    }

    private void recycle(Slot<E> slot) {
        if (spares != null && !slot.observed) {
            slot.value = null;
            spares.release(slot);
        }
    }

    private void discardHead(long from) {
        for (long position = from; position < head; position++) {
            recycle(slot(position));
            slots[index(position)] = null;
        }
    }

    public RingList() { }

    public RingList(Collection<? extends E> elements) { addAll(elements); }

    @Override public boolean containsIdentity(Object element) { return members.containsKey(element); }

    @Override public void configure(java.util.Map<String, String> params) {
        if (!params.isEmpty()) throw new IllegalArgumentException("RingList takes no parameter, got " + params.keySet());
    }

    @Override public RingList<E> copy() { return new RingList<>(this); }

    @Override public E findByKey(Object key, java.util.function.Function<E, ?> keyOf) {
        for (long cursor = head; cursor < tail; cursor++) {
            var slot = slot(cursor);
            if (!slot.retired && compareKeys(keyOf.apply(slot.value), key) == 0) return slot.value;
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compareKeys(Object left, Object right) {
        if (left instanceof java.math.BigDecimal a && right instanceof java.math.BigDecimal b) return a.compareTo(b);
        return ((Comparable) left).compareTo(right);
    }

    /** Ordered insert: after every member whose key is not greater; a duplicate key in a unique ring fails. */
    @Override public void insertOrdered(E element, java.util.function.Function<E, ?> key, boolean unique) {
        Objects.requireNonNull(element, "PARTICIPANT_ARRAY_NULL_ELEMENT");
        int index = size;
        if (key != null) {
            Object elementKey = key.apply(element);
            if (!isEmpty() && compareKeys(key.apply(getLast()), elementKey) >= 0) {
                int candidate = 0;
                for (long cursor = head; cursor < tail; cursor++) {
                    var slot = slot(cursor);
                    if (slot.retired) continue;
                    int order = compareKeys(key.apply(slot.value), elementKey);
                    if (order == 0 && unique) throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
                    if (order > 0) { index = candidate; break; }
                    candidate++;
                }
            }
        } else if (unique && containsIdentity(element)) {
            throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
        }
        add(index, element);
    }

    @Override public int size() { return size; }

    public final class Checkpoint implements spp.lib.Rollback {
        private final long savedHead = head;
        private final long savedTail = tail;
        private final int savedSize = size;
        private final ArrayList<Slot<E>> retired = new ArrayList<>();
        private final ArrayList<Slot<E>> appended = new ArrayList<>();

        private boolean hadDuplicates = duplicateSlots != 0;

        private Checkpoint() { }

        @Override public void finish(boolean commit) {
            if (checkpoint != this) throw new IllegalStateException("Inactive ring checkpoint");
            if (!commit) {
                for (var slot : appended.reversed()) {
                    // Ordered insertion may have shifted the appended slot into the saved interval.
                    if (slot.position + 1 < tail) shiftLeft(slot.position);
                    tail--;
                    slots[index(tail)] = null;
                }
                for (var slot : retired) slot.retired = false;
                head = savedHead;
                tail = savedTail;
                size = savedSize;
                if (hadDuplicates) rebuildMembership();
                else {
                    for (var slot : appended) members.remove(slot.value);
                    for (var slot : retired)
                        if (slot.position < savedTail && !appended.contains(slot)) members.put(slot.value, slot);
                }
            }
            if (spares != null) {
                if (commit) discardHead(savedHead);
                else for (Slot<E> slot : appended) recycle(slot);
            }
            checkpoint = null;
            compactIfNeeded();
        }
    }

    public Checkpoint checkpoint() {
        if (checkpoint != null) throw new IllegalStateException("Ring already has a checkpoint");
        return checkpoint = new Checkpoint();
    }

    @Override public boolean add(E element) {
        insert(tail, element);
        return true;
    }

    @Override public void add(int index, E element) {
        Objects.checkIndex(index, size + 1);
        insert(index == size ? tail : slotAt(index).position, element);
    }

    private void insert(long position, E element) {
        Objects.requireNonNull(element);
        long retainedHead = checkpoint == null ? head : checkpoint.savedHead;
        if (tail - retainedHead == slots.length) grow(retainedHead);
        for (long cursor = tail; cursor > position; cursor--) put(cursor, slot(cursor - 1));
        var slot = spares == null ? null : spares.acquire();
        if (slot == null) slot = new Slot<>(element, position);
        else {
            slot.value = element;
            slot.retired = false;
        }
        put(position, slot);
        if (members.putIfAbsent(element, slot) != null) duplicateSlots++;
        if (checkpoint != null) {
            checkpoint.appended.add(slot);
            checkpoint.hadDuplicates |= duplicateSlots != 0;
        }
        size++;
        tail++;
    }

    private void shiftLeft(long position) {
        for (long cursor = position; cursor + 1 < tail; cursor++) put(cursor, slot(cursor + 1));
    }

    @Override public E get(int index) { return slotAt(index).value; }

    @Override public E getFirst() {
        if (size == 0) throw new NoSuchElementException();
        return slot(head).value;
    }

    @Override public E getLast() {
        if (size == 0) throw new NoSuchElementException();
        long cursor = tail - 1;
        while (slot(cursor).retired) cursor--;
        return slot(cursor).value;
    }

    @Override public boolean removeIdentity(Object element) {
        var first = members.get(element);
        if (first == null) return false;
        if (duplicateSlots != 0) {
            for (long cursor = head; cursor < first.position; cursor++) {
                var candidate = slot(cursor);
                if (!candidate.retired && candidate.value == element) {
                    first = candidate;
                    break;
                }
            }
        }
        removeSlot(first);
        return true;
    }

    @Override public E remove(int index) { return removeSlot(slotAt(index)); }

    private E removeSlot(Slot<E> slot) {
        E removed = slot.value;
        long oldHead = head;
        if (checkpoint != null) checkpoint.retired.add(slot);
        if (slot.position == head) {
            head++;
            while (head < tail && slot(head).retired) head++;
        } else {
            slot.retired = true;
        }
        size--;
        if (duplicateSlots == 0) members.remove(slot.value);
        else rebuildMembership();
        if (checkpoint == null) {
            if (spares != null) discardHead(oldHead);
            compactIfNeeded();
        }
        return removed;
    }

    private void rebuildMembership() {
        members.clear();
        duplicateSlots = 0;
        for (long cursor = head; cursor < tail; cursor++) {
            var candidate = slot(cursor);
            if (!candidate.retired && members.putIfAbsent(candidate.value, candidate) != null) duplicateSlots++;
        }
    }

    @Override public void clear() {
        while (size != 0) removeSlot(slot(head));
    }

    @Override public Iterator<E> iterator() { return iterator(false); }

    @Override public List<E> reversed() {
        return new AbstractList<>() {
            @Override public int size() { return RingList.this.size(); }
            @Override public E get(int index) { return RingList.this.get(size() - 1 - index); }
            @Override public E getFirst() { return RingList.this.getLast(); }
            @Override public E getLast() { return RingList.this.getFirst(); }
            @Override public Iterator<E> iterator() { return RingList.this.iterator(true); }
            @Override public List<E> reversed() { return RingList.this; }
        };
    }

    public Iterator<E> reverseIterator() { return iterator(true); }

    private Iterator<E> iterator(boolean reverse) {
        return new Iterator<>() {
            private long cursor = reverse ? tail - 1 : head;
            private Slot<E> previous;

            @Override public boolean hasNext() {
                if (reverse) {
                    cursor = Math.min(cursor, tail - 1);
                    while (cursor >= head && slot(cursor).retired) cursor--;
                    return cursor >= head;
                }
                if (previous != null && previous.position >= cursor) cursor = previous.position + 1;
                cursor = Math.max(cursor, head);
                while (cursor < tail && slot(cursor).retired) cursor++;
                return cursor < tail;
            }

            @Override public E next() {
                if (!hasNext()) throw new NoSuchElementException();
                previous = slot(cursor);
                if (spares != null && !reverse) previous.observed = true;
                cursor += reverse ? -1 : 1;
                return previous.value;
            }
        };
    }

    private Slot<E> slotAt(int index) {
        Objects.checkIndex(index, size);
        if (index == 0) return slot(head);
        for (long cursor = head; cursor < tail; cursor++) {
            var slot = slot(cursor);
            if (!slot.retired && index-- == 0) return slot;
        }
        throw new IllegalStateException("Missing ring member");
    }

    private int index(long position) { return (int) position & (slots.length - 1); }

    @SuppressWarnings("unchecked")
    private Slot<E> slot(long position) { return (Slot<E>) slots[index(position)]; }

    private void put(long position, Slot<E> slot) {
        slots[index(position)] = slot;
        slot.position = position;
    }

    private void grow(long retainedHead) {
        int capacity = Math.multiplyExact(slots.length, 2);
        var replacement = new Object[capacity];
        for (long cursor = retainedHead; cursor < tail; cursor++)
            replacement[(int) cursor & (capacity - 1)] = slot(cursor);
        slots = replacement;
    }

    private void compactIfNeeded() {
        long span = tail - head;
        if (span - size <= span / 2) return;
        long end = tail;
        long write = head;
        for (long read = head; read < end; read++) {
            var slot = slot(read);
            if (!slot.retired) put(write++, slot);
            else recycle(slot);
        }
        tail = write;
        for (long cursor = tail; cursor < end; cursor++) slots[index(cursor)] = null;
    }
}
