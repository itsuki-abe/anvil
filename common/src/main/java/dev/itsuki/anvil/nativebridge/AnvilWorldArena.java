package dev.itsuki.anvil.nativebridge;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class AnvilWorldArena implements AutoCloseable {
    private static final class Generation {
        final Arena arena;
        final int capacity;
        final int dirtyWordsLen;
        final MemorySegment control;
        final MemorySegment dirtyWords;
        final MemorySegment minX;
        final MemorySegment minY;
        final MemorySegment minZ;
        final MemorySegment maxX;
        final MemorySegment maxY;
        final MemorySegment maxZ;
        final MemorySegment typeMask;
        final MemorySegment soaView;

        Generation(int capacity) {
            if (capacity <= 0 || (capacity % 64) != 0) {
                throw new IllegalArgumentException("capacity must be a positive multiple of 64: " + capacity);
            }
            this.arena = Arena.ofShared();
            this.capacity = capacity;
            this.dirtyWordsLen = capacity / 64;

            long align = AnvilLayouts.SIMD_BYTE_ALIGNMENT;
            long coordBytes = (long) capacity * Double.BYTES;
            long maskBytes = (long) capacity * Long.BYTES;
            long dirtyBytes = Math.max(64L, (long) dirtyWordsLen * Long.BYTES);

            this.control = arena.allocate(AnvilLayouts.CONTROL_HEADER_LAYOUT.byteSize(), align);
            this.control.fill((byte) 0);

            this.dirtyWords = arena.allocate(dirtyBytes, align);
            this.dirtyWords.fill((byte) 0);

            this.minX = arena.allocate(coordBytes, align);
            this.minY = arena.allocate(coordBytes, align);
            this.minZ = arena.allocate(coordBytes, align);
            this.maxX = arena.allocate(coordBytes, align);
            this.maxY = arena.allocate(coordBytes, align);
            this.maxZ = arena.allocate(coordBytes, align);
            this.typeMask = arena.allocate(maskBytes, align);

            this.minX.fill((byte) 0);
            this.minY.fill((byte) 0);
            this.minZ.fill((byte) 0);
            this.maxX.fill((byte) 0);
            this.maxY.fill((byte) 0);
            this.maxZ.fill((byte) 0);
            this.typeMask.fill((byte) 0);

            this.soaView = arena.allocate(AnvilLayouts.SOA_VIEW_LAYOUT);
            this.soaView.set(ValueLayout.ADDRESS, 0L, control);
            this.soaView.set(ValueLayout.ADDRESS, 8L, dirtyWords);
            this.soaView.set(ValueLayout.ADDRESS, 16L, minX);
            this.soaView.set(ValueLayout.ADDRESS, 24L, minY);
            this.soaView.set(ValueLayout.ADDRESS, 32L, minZ);
            this.soaView.set(ValueLayout.ADDRESS, 40L, maxX);
            this.soaView.set(ValueLayout.ADDRESS, 48L, maxY);
            this.soaView.set(ValueLayout.ADDRESS, 56L, maxZ);
            this.soaView.set(ValueLayout.ADDRESS, 64L, typeMask);
            this.soaView.set(ValueLayout.JAVA_INT, 72L, capacity);
            this.soaView.set(ValueLayout.JAVA_INT, 76L, dirtyWordsLen);
        }
    }

    private Generation current;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public AnvilWorldArena(int initialCapacity) {
        int alignedCap = roundUpTo64(Math.max(64, initialCapacity));
        this.current = new Generation(alignedCap);
    }

    public int capacity() {
        return current.capacity;
    }

    public MemorySegment soaViewSegment() {
        return current.soaView;
    }

    public boolean ensureCapacity(int requiredSlots, Consumer<MemorySegment> rebindSoa) {
        Objects.requireNonNull(rebindSoa, "rebindSoa");
        if (requiredSlots <= current.capacity) {
            return false;
        }
        int nextCap = current.capacity;
        while (nextCap < requiredSlots) {
            nextCap = Math.multiplyExact(nextCap, 2);
        }
        Generation next = new Generation(nextCap);
        Generation prev = this.current;

        long prevCoordBytes = (long) prev.capacity * Double.BYTES;
        long prevMaskBytes = (long) prev.capacity * Long.BYTES;
        long prevDirtyBytes = (long) prev.dirtyWordsLen * Long.BYTES;

        MemorySegment.copy(prev.control, 0L, next.control, 0L, AnvilLayouts.CONTROL_HEADER_LAYOUT.byteSize());
        MemorySegment.copy(prev.dirtyWords, 0L, next.dirtyWords, 0L, prevDirtyBytes);
        MemorySegment.copy(prev.minX, 0L, next.minX, 0L, prevCoordBytes);
        MemorySegment.copy(prev.minY, 0L, next.minY, 0L, prevCoordBytes);
        MemorySegment.copy(prev.minZ, 0L, next.minZ, 0L, prevCoordBytes);
        MemorySegment.copy(prev.maxX, 0L, next.maxX, 0L, prevCoordBytes);
        MemorySegment.copy(prev.maxY, 0L, next.maxY, 0L, prevCoordBytes);
        MemorySegment.copy(prev.maxZ, 0L, next.maxZ, 0L, prevCoordBytes);
        MemorySegment.copy(prev.typeMask, 0L, next.typeMask, 0L, prevMaskBytes);

        try {
            rebindSoa.accept(next.soaView);
        } catch (Throwable t) {
            next.arena.close();
            throw t;
        }
        this.current = next;
        prev.arena.close();
        return true;
    }

    public void writeSlotInitial(
        int slotId,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ,
        long typeMask
    ) {
        Generation g = this.current;
        g.minX.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, minX);
        g.minY.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, minY);
        g.minZ.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, minZ);
        g.maxX.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, maxX);
        g.maxY.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, maxY);
        g.maxZ.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, maxZ);
        g.typeMask.setAtIndex(ValueLayout.JAVA_LONG, slotId, typeMask);
    }

    public void writeAabbDirty(
        int slotId,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ
    ) {
        Generation g = this.current;
        g.minX.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, minX);
        g.minY.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, minY);
        g.minZ.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, minZ);
        g.maxX.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, maxX);
        g.maxY.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, maxY);
        g.maxZ.setAtIndex(ValueLayout.JAVA_DOUBLE, slotId, maxZ);

        int wordIdx = slotId >>> 6;
        long bit = 1L << (slotId & 63);
        long oldWord = g.dirtyWords.getAtIndex(ValueLayout.JAVA_LONG, wordIdx);
        g.dirtyWords.setAtIndex(ValueLayout.JAVA_LONG, wordIdx, oldWord | bit);
        g.control.set(ValueLayout.JAVA_INT, 0L, 1);
    }

    public void clearDirty() {
        Generation g = this.current;
        g.dirtyWords.fill((byte) 0);
        g.control.set(ValueLayout.JAVA_INT, 0L, 0);
    }

    public void setFaultMode(int faultMode) {
        current.control.set(ValueLayout.JAVA_INT, 4L, faultMode);
    }

    public int faultMode() {
        return current.control.get(ValueLayout.JAVA_INT, 4L);
    }

    private static int roundUpTo64(int v) {
        return (v + 63) & ~63;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            current.arena.close();
        }
    }
}
