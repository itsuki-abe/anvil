package dev.itsuki.anvil.lightredstone;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class LightRedstoneLayouts {
    public static final int ANVIL_OK = 0;
    public static final int ANVIL_ERR_INVALID_ARG = 1;
    public static final int ANVIL_ERR_ABI_MISMATCH = 2;
    public static final int ANVIL_ERR_OUT_OF_MEMORY = 3;
    public static final int ANVIL_ERR_BUFFER_TOO_SMALL = 4;
    public static final int ANVIL_ERR_FALLBACK_REQUIRED = 5;

    public static final int ANVIL_LIGHT_FAULT_NONE = 0;
    public static final int ANVIL_LIGHT_FAULT_WRONG_ATTENUATION = 1;
    public static final int ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE = 2;

    public static final long DATA_LAYER_BYTES = 2048L;
    public static final long OPACITY_EMISSION_BYTES = 4096L;
    public static final long SECTION_VIEW_BYTES = 32L;

    public static final StructLayout SECTION_VIEW_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("section_pos"),
        ValueLayout.ADDRESS.withName("light_nibbles_2048"),
        ValueLayout.ADDRESS.withName("opacity_emission_4096"),
        ValueLayout.JAVA_INT.withName("light_on_in_section"),
        ValueLayout.JAVA_INT.withName("dirty_out")
    );

    public static final StructLayout BATCH_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("section_count"),
        ValueLayout.JAVA_INT.withName("check_node_count"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("reserved"),
        ValueLayout.JAVA_LONG.withName("work_queue_cap"),
        ValueLayout.JAVA_LONG.withName("flags")
    );

    public static final StructLayout LIGHT_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("batches_executed"),
        ValueLayout.JAVA_LONG.withName("nodes_checked"),
        ValueLayout.JAVA_LONG.withName("decrease_steps"),
        ValueLayout.JAVA_LONG.withName("increase_steps"),
        ValueLayout.JAVA_LONG.withName("nibbles_written")
    );

    public static final FunctionDescriptor FN_LIGHT_CREATE_CONTEXT = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_LIGHT_DESTROY_CONTEXT = FunctionDescriptor.ofVoid(
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_LIGHT_PROPAGATE_BLOCK_BATCH = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(32L, SECTION_VIEW_LAYOUT.byteSize(), "AnvilLightSectionView size");
        requireEq(0L, offset(SECTION_VIEW_LAYOUT, "section_pos"), "AnvilLightSectionView.section_pos");
        requireEq(8L, offset(SECTION_VIEW_LAYOUT, "light_nibbles_2048"), "AnvilLightSectionView.light_nibbles_2048");
        requireEq(16L, offset(SECTION_VIEW_LAYOUT, "opacity_emission_4096"), "AnvilLightSectionView.opacity_emission_4096");
        requireEq(24L, offset(SECTION_VIEW_LAYOUT, "light_on_in_section"), "AnvilLightSectionView.light_on_in_section");
        requireEq(28L, offset(SECTION_VIEW_LAYOUT, "dirty_out"), "AnvilLightSectionView.dirty_out");

        requireEq(32L, BATCH_CONFIG_LAYOUT.byteSize(), "AnvilLightBatchConfig size");
        requireEq(0L, offset(BATCH_CONFIG_LAYOUT, "section_count"), "AnvilLightBatchConfig.section_count");
        requireEq(4L, offset(BATCH_CONFIG_LAYOUT, "check_node_count"), "AnvilLightBatchConfig.check_node_count");
        requireEq(8L, offset(BATCH_CONFIG_LAYOUT, "fault_mode"), "AnvilLightBatchConfig.fault_mode");
        requireEq(12L, offset(BATCH_CONFIG_LAYOUT, "reserved"), "AnvilLightBatchConfig.reserved");
        requireEq(16L, offset(BATCH_CONFIG_LAYOUT, "work_queue_cap"), "AnvilLightBatchConfig.work_queue_cap");
        requireEq(24L, offset(BATCH_CONFIG_LAYOUT, "flags"), "AnvilLightBatchConfig.flags");

        requireEq(40L, LIGHT_STATS_LAYOUT.byteSize(), "AnvilLightStats size");
        requireEq(0L, offset(LIGHT_STATS_LAYOUT, "batches_executed"), "AnvilLightStats.batches_executed");
        requireEq(8L, offset(LIGHT_STATS_LAYOUT, "nodes_checked"), "AnvilLightStats.nodes_checked");
        requireEq(16L, offset(LIGHT_STATS_LAYOUT, "decrease_steps"), "AnvilLightStats.decrease_steps");
        requireEq(24L, offset(LIGHT_STATS_LAYOUT, "increase_steps"), "AnvilLightStats.increase_steps");
        requireEq(32L, offset(LIGHT_STATS_LAYOUT, "nibbles_written"), "AnvilLightStats.nibbles_written");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private LightRedstoneLayouts() {}
}
