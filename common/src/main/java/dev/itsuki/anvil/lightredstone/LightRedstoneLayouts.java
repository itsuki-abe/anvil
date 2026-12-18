package dev.itsuki.anvil.lightredstone;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class LightRedstoneLayouts {
    public static final int ANVIL_OK = 0;
    public static final int ANVIL_ERR_INVALID_ARG = 1;
    public static final int ANVIL_ERR_FALLBACK_REQUIRED = 5;

    public static final int ANVIL_LIGHT_FAULT_NONE = 0;
    public static final int ANVIL_LIGHT_FAULT_WRONG_ATTENUATION = 1;
    public static final int ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE = 2;

    public static final int ANVIL_REDSTONE_FAULT_NONE = 0;
    public static final int ANVIL_REDSTONE_FAULT_DECAY_BY_TWO = 1;

    public static final int ANVIL_REDSTONE_MAX_WIRES = 2048;
    public static final int ANVIL_REDSTONE_MAX_NEIGHBORS = 12;

    public static final long DATA_LAYER_BYTES = 2048L;
    public static final long OPACITY_EMISSION_BYTES = 4096L;
    public static final long SECTION_VIEW_BYTES = 32L;
    public static final long SKY_CHECK_NODE_BYTES = 24L;
    public static final long REDSTONE_WIRE_NODE_BYTES = 32L;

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

    public static final StructLayout SKY_CHECK_NODE_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("block_pos"),
        ValueLayout.JAVA_INT.withName("lowest_source_y"),
        ValueLayout.JAVA_INT.withName("max_neighbor_lowest_y"),
        ValueLayout.JAVA_INT.withName("top_section_y"),
        ValueLayout.JAVA_INT.withName("bottom_section_y")
    );

    public static final StructLayout LIGHT_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("batches_executed"),
        ValueLayout.JAVA_LONG.withName("nodes_checked"),
        ValueLayout.JAVA_LONG.withName("decrease_steps"),
        ValueLayout.JAVA_LONG.withName("increase_steps"),
        ValueLayout.JAVA_LONG.withName("nibbles_written")
    );

    public static final StructLayout REDSTONE_WIRE_NODE_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_BYTE.withName("current_power"),
        ValueLayout.JAVA_BYTE.withName("ext_power"),
        ValueLayout.JAVA_BYTE.withName("neighbor_count"),
        ValueLayout.JAVA_BYTE.withName("reserved_u8"),
        MemoryLayout.sequenceLayout(12L, ValueLayout.JAVA_SHORT).withName("neighbor_indices"),
        ValueLayout.JAVA_INT.withName("reserved_u32")
    );

    public static final StructLayout REDSTONE_BATCH_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("node_count"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_INT.withName("flags"),
        ValueLayout.JAVA_INT.withName("reserved")
    );

    public static final StructLayout REDSTONE_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("networks_solved"),
        ValueLayout.JAVA_LONG.withName("wires_evaluated"),
        ValueLayout.JAVA_LONG.withName("edges_relaxed"),
        ValueLayout.JAVA_LONG.withName("wires_changed")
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

    public static final FunctionDescriptor FN_LIGHT_PROPAGATE_SKY_BATCH = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_REDSTONE_SOLVE_WIRE_NETWORK = FunctionDescriptor.of(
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

        requireEq(24L, SKY_CHECK_NODE_LAYOUT.byteSize(), "AnvilSkyCheckNode size");
        requireEq(8L, SKY_CHECK_NODE_LAYOUT.byteAlignment(), "AnvilSkyCheckNode align");
        requireEq(0L, offset(SKY_CHECK_NODE_LAYOUT, "block_pos"), "AnvilSkyCheckNode.block_pos");
        requireEq(8L, offset(SKY_CHECK_NODE_LAYOUT, "lowest_source_y"), "AnvilSkyCheckNode.lowest_source_y");
        requireEq(12L, offset(SKY_CHECK_NODE_LAYOUT, "max_neighbor_lowest_y"), "AnvilSkyCheckNode.max_neighbor_lowest_y");
        requireEq(16L, offset(SKY_CHECK_NODE_LAYOUT, "top_section_y"), "AnvilSkyCheckNode.top_section_y");
        requireEq(20L, offset(SKY_CHECK_NODE_LAYOUT, "bottom_section_y"), "AnvilSkyCheckNode.bottom_section_y");

        requireEq(40L, LIGHT_STATS_LAYOUT.byteSize(), "AnvilLightStats size");
        requireEq(0L, offset(LIGHT_STATS_LAYOUT, "batches_executed"), "AnvilLightStats.batches_executed");
        requireEq(8L, offset(LIGHT_STATS_LAYOUT, "nodes_checked"), "AnvilLightStats.nodes_checked");
        requireEq(16L, offset(LIGHT_STATS_LAYOUT, "decrease_steps"), "AnvilLightStats.decrease_steps");
        requireEq(24L, offset(LIGHT_STATS_LAYOUT, "increase_steps"), "AnvilLightStats.increase_steps");
        requireEq(32L, offset(LIGHT_STATS_LAYOUT, "nibbles_written"), "AnvilLightStats.nibbles_written");

        requireEq(32L, REDSTONE_WIRE_NODE_LAYOUT.byteSize(), "AnvilRedstoneWireNode size");
        requireEq(4L, REDSTONE_WIRE_NODE_LAYOUT.byteAlignment(), "AnvilRedstoneWireNode align");
        requireEq(0L, offset(REDSTONE_WIRE_NODE_LAYOUT, "current_power"), "AnvilRedstoneWireNode.current_power");
        requireEq(1L, offset(REDSTONE_WIRE_NODE_LAYOUT, "ext_power"), "AnvilRedstoneWireNode.ext_power");
        requireEq(2L, offset(REDSTONE_WIRE_NODE_LAYOUT, "neighbor_count"), "AnvilRedstoneWireNode.neighbor_count");
        requireEq(3L, offset(REDSTONE_WIRE_NODE_LAYOUT, "reserved_u8"), "AnvilRedstoneWireNode.reserved_u8");
        requireEq(4L, offset(REDSTONE_WIRE_NODE_LAYOUT, "neighbor_indices"), "AnvilRedstoneWireNode.neighbor_indices");
        requireEq(28L, offset(REDSTONE_WIRE_NODE_LAYOUT, "reserved_u32"), "AnvilRedstoneWireNode.reserved_u32");

        requireEq(16L, REDSTONE_BATCH_CONFIG_LAYOUT.byteSize(), "AnvilRedstoneBatchConfig size");
        requireEq(4L, REDSTONE_BATCH_CONFIG_LAYOUT.byteAlignment(), "AnvilRedstoneBatchConfig align");
        requireEq(0L, offset(REDSTONE_BATCH_CONFIG_LAYOUT, "node_count"), "AnvilRedstoneBatchConfig.node_count");
        requireEq(4L, offset(REDSTONE_BATCH_CONFIG_LAYOUT, "fault_mode"), "AnvilRedstoneBatchConfig.fault_mode");
        requireEq(8L, offset(REDSTONE_BATCH_CONFIG_LAYOUT, "flags"), "AnvilRedstoneBatchConfig.flags");
        requireEq(12L, offset(REDSTONE_BATCH_CONFIG_LAYOUT, "reserved"), "AnvilRedstoneBatchConfig.reserved");

        requireEq(32L, REDSTONE_STATS_LAYOUT.byteSize(), "AnvilRedstoneStats size");
        requireEq(8L, REDSTONE_STATS_LAYOUT.byteAlignment(), "AnvilRedstoneStats align");
        requireEq(0L, offset(REDSTONE_STATS_LAYOUT, "networks_solved"), "AnvilRedstoneStats.networks_solved");
        requireEq(8L, offset(REDSTONE_STATS_LAYOUT, "wires_evaluated"), "AnvilRedstoneStats.wires_evaluated");
        requireEq(16L, offset(REDSTONE_STATS_LAYOUT, "edges_relaxed"), "AnvilRedstoneStats.edges_relaxed");
        requireEq(24L, offset(REDSTONE_STATS_LAYOUT, "wires_changed"), "AnvilRedstoneStats.wires_changed");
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
