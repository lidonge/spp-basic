package spp.lib;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.BitSet;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * An ordered unique map over a decimal key. Keys on the grid {@code low + n * step} with {@code 0 <= n < slots} are
 * addressed directly (array index, no search); every other key (off the grid or out of range) lives in a sorted
 * fallback map. The result is correct for any keys: {@code step}, {@code low} and {@code slots} are performance hints.
 * Parameters: {@code step} (default 1), {@code low} (default 0), {@code slots} (default 1024).
 */
public final class SteppedOrderedMap<E> extends AbstractJournaledCollection<E> implements HotBookCapability.Ladder {
    private BigDecimal step = BigDecimal.ONE;
    private BigDecimal low = BigDecimal.ZERO;
    private Object[] direct = new Object[1024];
    private final BitSet occupied = new BitSet();
    private final TreeMap<BigDecimal, E> fallback = new TreeMap<>();
    private final java.util.IdentityHashMap<E, BigDecimal> keys = new java.util.IdentityHashMap<>();
    private int size;
    private Function<E, ?> keyFn;
    private BigDecimal retired;

    @Override public void configure(Map<String, String> params) {
        for (var entry : params.entrySet()) {
            if (isLayoutHint(entry.getKey())) continue; // hints for the hosted record layout, ignored here
            switch (entry.getKey()) {
                case "step" -> step = new BigDecimal(entry.getValue());
                case "low" -> low = new BigDecimal(entry.getValue());
                case "slots" -> direct = new Object[Integer.parseInt(entry.getValue())];
                default -> throw new IllegalArgumentException("SteppedOrderedMap: unknown parameter " + entry.getKey());
            }
        }
        if (step.signum() <= 0) throw new IllegalArgumentException("SteppedOrderedMap: step must be positive");
        if (direct.length < 1) throw new IllegalArgumentException("SteppedOrderedMap: slots must be positive");
    }

    /** The direct slot of a key, or -1 when the key is off the grid or out of range. */
    private int slotOf(BigDecimal key) {
        BigDecimal offset = key.subtract(low);
        if (offset.signum() < 0) return -1;
        BigDecimal[] division = offset.divideAndRemainder(step);
        if (division[1].signum() != 0 || division[0].compareTo(BigDecimal.valueOf(direct.length)) >= 0) return -1;
        return division[0].intValueExact();
    }

    @Override public int size() { return size; }

    @Override protected int doInsert(E element, Function<E, ?> key, boolean unique) {
        // add/addAll (a participant restore) carry no key: reuse the one the members were inserted with
        if (key == null) key = keyFn;
        if (key == null) throw new IllegalStateException("SteppedOrderedMap needs an order key");
        keyFn = key;
        var k = (BigDecimal) key.apply(element);
        if (k == null) throw new IllegalStateException("SteppedOrderedMap: null order key");
        put(k, element);
        return 0;
    }

    private void put(BigDecimal k, E element) {
        int slot = slotOf(k);
        if (slot >= 0) {
            if (direct[slot] != null) throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
            direct[slot] = element;
            occupied.set(slot);
        } else if (fallback.putIfAbsent(k, element) != null) {
            throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
        }
        keys.put(element, k);
        size++;
    }

    @Override protected int doRetire(Object element) {
        BigDecimal k = keys.get(element);
        if (k == null) return -1;
        drop(k);
        retired = k;
        return 0;
    }

    private void drop(BigDecimal k) {
        int slot = slotOf(k);
        E element;
        if (slot >= 0) {
            @SuppressWarnings("unchecked") E found = (E) direct[slot];
            element = found;
            direct[slot] = null;
            occupied.clear(slot);
        } else {
            element = fallback.remove(k);
        }
        keys.remove(element);
        size--;
    }

    @Override protected void undoInsert(E element, int token) { drop(keys.get(element)); }

    @Override protected Object retiredKey() { return retired; }

    @Override protected void undoRetire(E element, int token) { put((BigDecimal) keyFn.apply(element), element); }

    /** Back under the key it was stored with: its key fields may have changed since it was retired. */
    @Override protected void undoRetire(E element, int token, Object key) {
        if (key == null) undoRetire(element, token);
        else put((BigDecimal) key, element);
    }

    @Override protected AbstractJournaledCollection<E> emptyLike() {
        var copy = new SteppedOrderedMap<E>();
        copy.step = step;
        copy.low = low;
        copy.direct = new Object[direct.length];
        return copy;
    }

    @Override public SppCollection<E> copy() {
        var result = (SteppedOrderedMap<E>) emptyLike();
        result.keyFn = keyFn;
        for (var entry : keys.entrySet()) result.put(entry.getValue(), entry.getKey());
        return result;
    }

    @Override public boolean containsIdentity(Object element) { return keys.containsKey(element); }

    @Override public E findByKey(Object key, Function<E, ?> keyOf) {
        if (!(key instanceof BigDecimal k)) return super.findByKey(key, keyOf);
        int slot = slotOf(k);
        if (slot >= 0) {
            @SuppressWarnings("unchecked") E found = (E) direct[slot];
            return found;
        }
        return fallback.get(k);
    }

    @Override public E get(int index) {
        java.util.Objects.checkIndex(index, size);
        var it = iterator();
        E element = null;
        for (int i = 0; i <= index; i++) element = it.next();
        return element;
    }

    @Override public Iterator<E> iterator() {
        return new Iterator<>() {
            private int slot = occupied.nextSetBit(0);
            private final Iterator<Map.Entry<BigDecimal, E>> tree = fallback.entrySet().iterator();
            private Map.Entry<BigDecimal, E> treeNext = tree.hasNext() ? tree.next() : null;

            @Override public boolean hasNext() { return slot >= 0 || treeNext != null; }

            @SuppressWarnings("unchecked")
            @Override public E next() {
                if (!hasNext()) throw new NoSuchElementException();
                if (slot >= 0 && (treeNext == null || keys.get((E) direct[slot]).compareTo(treeNext.getKey()) <= 0)) {
                    E value = (E) direct[slot];
                    slot = occupied.nextSetBit(slot + 1);
                    return value;
                }
                E value = treeNext.getValue();
                treeNext = tree.hasNext() ? tree.next() : null;
                return value;
            }
        };
    }
}
