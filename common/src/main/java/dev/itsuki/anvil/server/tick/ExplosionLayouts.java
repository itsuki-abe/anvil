package dev.itsuki.anvil.server.tick;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class ExplosionLayouts {
    public static final int ANVIL_EXPLOSION_FAULT_NONE = 0;
    public static final int ANVIL_EXPLOSION_FAULT_ZERO_ATTENUATION = 1;

    public static final int ANVIL_EXPLOSION_RAY_COUNT = 1352;
    public static final byte ANVIL_EXPLOSION_FLAG_HAS_RESISTANCE = 1;
    public static final byte ANVIL_EXPLOSION_FLAG_DESTRUCTIBLE = 2;
    public static final byte ANVIL_EXPLOSION_FLAG_IN_BOUNDS = 4;

    public static final StructLayout EXPLOSION_CONFIG = MemoryLayout.structLayout(
        ValueLayout.JAVA_DOUBLE.withName("center_x"),
        ValueLayout.JAVA_DOUBLE.withName("center_y"),
        ValueLayout.JAVA_DOUBLE.withName("center_z"),
        ValueLayout.JAVA_INT.withName("origin_x"),
        ValueLayout.JAVA_INT.withName("origin_y"),
        ValueLayout.JAVA_INT.withName("origin_z"),
        ValueLayout.JAVA_INT.withName("size_x"),
        ValueLayout.JAVA_INT.withName("size_y"),
        ValueLayout.JAVA_INT.withName("size_z"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("reserved")
    );

    public static final StructLayout EXPLOSION_STATS = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("batches_executed"),
        ValueLayout.JAVA_LONG.withName("rays_traced"),
        ValueLayout.JAVA_LONG.withName("steps_taken"),
        ValueLayout.JAVA_LONG.withName("blocks_hit")
    );

    public static final FunctionDescriptor FN_EXPLOSION_RAYCAST_BATCH_V4 = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    private ExplosionLayouts() {}

    public static void verifyLayouts() {
        requireSizeAndAlign("EXPLOSION_CONFIG", EXPLOSION_CONFIG, 56L, 8L);
        requireOffset("EXPLOSION_CONFIG.center_x", EXPLOSION_CONFIG, "center_x", 0L);
        requireOffset("EXPLOSION_CONFIG.center_y", EXPLOSION_CONFIG, "center_y", 8L);
        requireOffset("EXPLOSION_CONFIG.center_z", EXPLOSION_CONFIG, "center_z", 16L);
        requireOffset("EXPLOSION_CONFIG.origin_x", EXPLOSION_CONFIG, "origin_x", 24L);
        requireOffset("EXPLOSION_CONFIG.origin_y", EXPLOSION_CONFIG, "origin_y", 28L);
        requireOffset("EXPLOSION_CONFIG.origin_z", EXPLOSION_CONFIG, "origin_z", 32L);
        requireOffset("EXPLOSION_CONFIG.size_x", EXPLOSION_CONFIG, "size_x", 36L);
        requireOffset("EXPLOSION_CONFIG.size_y", EXPLOSION_CONFIG, "size_y", 40L);
        requireOffset("EXPLOSION_CONFIG.size_z", EXPLOSION_CONFIG, "size_z", 44L);
        requireOffset("EXPLOSION_CONFIG.fault_mode", EXPLOSION_CONFIG, "fault_mode", 48L);
        requireOffset("EXPLOSION_CONFIG.reserved", EXPLOSION_CONFIG, "reserved", 52L);

        requireSizeAndAlign("EXPLOSION_STATS", EXPLOSION_STATS, 32L, 8L);
        requireOffset("EXPLOSION_STATS.batches_executed", EXPLOSION_STATS, "batches_executed", 0L);
        requireOffset("EXPLOSION_STATS.rays_traced", EXPLOSION_STATS, "rays_traced", 8L);
        requireOffset("EXPLOSION_STATS.steps_taken", EXPLOSION_STATS, "steps_taken", 16L);
        requireOffset("EXPLOSION_STATS.blocks_hit", EXPLOSION_STATS, "blocks_hit", 24L);
    }

    private static void requireSizeAndAlign(String name, StructLayout layout, long expectedSize, long expectedAlign) {
        if (layout.byteSize() != expectedSize) {
            throw new IllegalStateException(name + " byteSize=" + layout.byteSize() + " expected=" + expectedSize);
        }
        if (layout.byteAlignment() != expectedAlign) {
            throw new IllegalStateException(name + " byteAlignment=" + layout.byteAlignment() + " expected=" + expectedAlign);
        }
    }

    private static void requireOffset(String name, StructLayout layout, String field, long expectedOffset) {
        long actual = layout.byteOffset(MemoryLayout.PathElement.groupElement(field));
        if (actual != expectedOffset) {
            throw new IllegalStateException(name + " offset=" + actual + " expected=" + expectedOffset);
        }
    }
}
