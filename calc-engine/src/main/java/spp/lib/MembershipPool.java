package spp.lib;

/** A single-writer free list for detached collection memberships. Live memberships never enter the pool. */
public final class MembershipPool<T extends MembershipPool.Slot<T>> {
    public static class Slot<T extends Slot<T>> {
        T nextFree;
    }

    private T first;

    public T acquire() {
        T slot = first;
        if (slot != null) {
            first = slot.nextFree;
            slot.nextFree = null;
        }
        return slot;
    }

    public void release(T slot) {
        slot.nextFree = first;
        first = slot;
    }
}
