package dev.itsuki.anvil.server.tick;

import java.lang.ref.WeakReference;

public final class AnvilHopperSleepTracker {
    private WeakReference<Object> cachedRef;
    private long cachedModCount = -1L;
    private int cachedFacingOrdinal = -1;

    public boolean isSleeping(Object container, long modCount, int facingOrdinal) {
        if (container == null || modCount < 0L || cachedModCount != modCount || cachedFacingOrdinal != facingOrdinal) {
            return false;
        }
        WeakReference<Object> ref = cachedRef;
        return ref != null && ref.get() == container;
    }

    public void markSleeping(Object container, long modCount, int facingOrdinal) {
        if (container == null || modCount < 0L) {
            clear();
            return;
        }
        this.cachedRef = new WeakReference<>(container);
        this.cachedModCount = modCount;
        this.cachedFacingOrdinal = facingOrdinal;
    }

    public void clear() {
        this.cachedRef = null;
        this.cachedModCount = -1L;
        this.cachedFacingOrdinal = -1;
    }
}
