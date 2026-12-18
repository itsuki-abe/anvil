package dev.itsuki.anvil.worldgen;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

public final class WorldgenScratchPool {
    private static final int INITIAL_FLOAT_CAPACITY = 16384;
    private static final ThreadLocal<ThreadScratch> LOCAL = ThreadLocal.withInitial(ThreadScratch::new);

    private WorldgenScratchPool() {}

    public static ThreadScratch current() {
        return LOCAL.get();
    }

    public static MemorySegment allocateImmutablePermsSegment(byte[] perms) {
        if (perms == null || perms.length < WorldgenLayouts.PERMS_BYTE_LENGTH) {
            throw new IllegalArgumentException("perms must contain at least 256 bytes");
        }
        MemorySegment seg = Arena.ofAuto().allocate(
            WorldgenLayouts.PERMS_BYTE_LENGTH,
            WorldgenLayouts.SIMD_BYTE_ALIGNMENT
        );
        MemorySegment.copy(perms, 0, seg, ValueLayout.JAVA_BYTE, 0L, WorldgenLayouts.PERMS_BYTE_LENGTH);
        return seg.asReadOnly();
    }

    public static final class ThreadScratch {
        private final MemorySegment paramsSegment;
        private final MemorySegment smearedParamsSegment;
        private final MemorySegment statsSegment;
        private MemorySegment valuesSegment;
        private int floatCapacity;

        private ThreadScratch() {
            Arena auto = Arena.ofAuto();
            this.paramsSegment = auto.allocate(
                WorldgenLayouts.PERLIN_VOLUME_PARAMS_LAYOUT.byteSize(),
                WorldgenLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.smearedParamsSegment = auto.allocate(
                WorldgenLayouts.SMEARED_PERLIN_VOLUME_PARAMS_LAYOUT.byteSize(),
                WorldgenLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.statsSegment = auto.allocate(
                WorldgenLayouts.WORLDGEN_STATS_LAYOUT.byteSize(),
                WorldgenLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.floatCapacity = INITIAL_FLOAT_CAPACITY;
            this.valuesSegment = auto.allocate(
                (long) INITIAL_FLOAT_CAPACITY * Float.BYTES,
                WorldgenLayouts.SIMD_BYTE_ALIGNMENT
            );
        }

        public MemorySegment paramsSegment() {
            return paramsSegment;
        }

        public MemorySegment smearedParamsSegment() {
            return smearedParamsSegment;
        }

        public MemorySegment statsSegment() {
            return statsSegment;
        }

        public int floatCapacity() {
            return floatCapacity;
        }

        public MemorySegment ensureValuesCapacity(int requiredFloats) {
            if (requiredFloats <= 0) {
                throw new IllegalArgumentException("requiredFloats must be positive: " + requiredFloats);
            }
            if (requiredFloats <= floatCapacity) {
                return valuesSegment;
            }
            int nextCap = floatCapacity;
            while (nextCap < requiredFloats) {
                int doubled = nextCap << 1;
                if (doubled <= 0) {
                    nextCap = requiredFloats;
                    break;
                }
                nextCap = doubled;
            }
            this.valuesSegment = Arena.ofAuto().allocate(
                (long) nextCap * Float.BYTES,
                WorldgenLayouts.SIMD_BYTE_ALIGNMENT
            );
            this.floatCapacity = nextCap;
            return this.valuesSegment;
        }
    }
}
