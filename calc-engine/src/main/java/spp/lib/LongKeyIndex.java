package spp.lib;

import java.util.Objects;

/** Single-writer index from any signed long to a non-null member, with backward-shift deletion. */
public final class LongKeyIndex<E> {
    private long[] keys = new long[16];
    private Object[] values = new Object[16];
    private int size;

    private static int hash(long key) {
        long mixed = (key ^ (key >>> 33)) * 0xff51afd7ed558ccdL;
        return (int) (mixed ^ (mixed >>> 33));
    }

    private int position(long key) {
        int mask = keys.length - 1;
        int pos = hash(key) & mask;
        while (values[pos] != null && keys[pos] != key) pos = (pos + 1) & mask;
        return pos;
    }

    @SuppressWarnings("unchecked")
    public E get(long key) { return (E) values[position(key)]; }

    public void put(long key, E value) {
        Objects.requireNonNull(value);
        int pos = position(key);
        if (values[pos] == null) {
            if (size >= keys.length / 2) {
                grow();
                pos = position(key);
            }
            size++;
        }
        keys[pos] = key;
        values[pos] = value;
    }

    public void remove(long key) {
        int hole = position(key);
        if (values[hole] == null) return;
        int mask = keys.length - 1;
        for (int pos = (hole + 1) & mask; values[pos] != null; pos = (pos + 1) & mask) {
            int home = hash(keys[pos]) & mask;
            if (((hole - home) & mask) < ((pos - home) & mask)) {
                keys[hole] = keys[pos];
                values[hole] = values[pos];
                hole = pos;
            }
        }
        values[hole] = null;
        size--;
    }

    private void grow() {
        long[] oldKeys = keys;
        Object[] oldValues = values;
        int length = Math.multiplyExact(keys.length, 2);
        keys = new long[length];
        values = new Object[length];
        for (int p = 0; p < oldValues.length; p++) {
            if (oldValues[p] == null) continue;
            int target = position(oldKeys[p]);
            keys[target] = oldKeys[p];
            values[target] = oldValues[p];
        }
    }
}
