package dev.itsuki.anvil.nativebridge;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class AnvilLayouts {
    public static final int ANVIL_ABI_VERSION = 1;

    public static final int ANVIL_OK = 0;
    public static final int ANVIL_ERR_INVALID_ARG = 1;
    public static final int ANVIL_ERR_ABI_MISMATCH = 2;
    public static final int ANVIL_ERR_OUT_OF_MEMORY = 3;
    public static final int ANVIL_ERR_BUFFER_TOO_SMALL = 4;
    public static final int ANVIL_ERR_FALLBACK_REQUIRED = 5;
    public static final int ANVIL_ERR_INTERNAL = 6;

    public static final int ANVIL_FAULT_NONE = 0;
    public static final int ANVIL_FAULT_INCLUSIVE_MAX_X = 1;
    public static final int ANVIL_FAULT_REVERSE_SECTION_ORDER = 2;
    public static final int ANVIL_FAULT_SKIP_SCALAR_TAIL = 3;

    public static final long SIMD_BYTE_ALIGNMENT = 64L;

    public static final StructLayout ENGINE_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("abi_version"),
        ValueLayout.JAVA_INT.withName("flags"),
        ValueLayout.JAVA_LONG.withName("mem_budget_bytes")
    );

    public static final StructLayout WORLD_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("initial_entity_cap"),
        ValueLayout.JAVA_INT.withName("initial_section_cap")
    );

    public static final StructLayout CONTROL_HEADER_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("dirty_flag"),
        ValueLayout.JAVA_INT.withName("fault_mode"),
        ValueLayout.JAVA_LONG.withName("write_sequence"),
        MemoryLayout.sequenceLayout(6, ValueLayout.JAVA_LONG).withName("reserved")
    );

    public static final StructLayout SOA_VIEW_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.ADDRESS.withName("control"),
        ValueLayout.ADDRESS.withName("dirty_words"),
        ValueLayout.ADDRESS.withName("min_x"),
        ValueLayout.ADDRESS.withName("min_y"),
        ValueLayout.ADDRESS.withName("min_z"),
        ValueLayout.ADDRESS.withName("max_x"),
        ValueLayout.ADDRESS.withName("max_y"),
        ValueLayout.ADDRESS.withName("max_z"),
        ValueLayout.ADDRESS.withName("type_mask"),
        ValueLayout.JAVA_INT.withName("capacity"),
        ValueLayout.JAVA_INT.withName("dirty_words_len")
    );

    public static final StructLayout AABB_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_DOUBLE.withName("min_x"),
        ValueLayout.JAVA_DOUBLE.withName("min_y"),
        ValueLayout.JAVA_DOUBLE.withName("min_z"),
        ValueLayout.JAVA_DOUBLE.withName("max_x"),
        ValueLayout.JAVA_DOUBLE.withName("max_y"),
        ValueLayout.JAVA_DOUBLE.withName("max_z")
    );

    public static final StructLayout QUERY_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("queries_executed"),
        ValueLayout.JAVA_LONG.withName("dirty_slots_flushed"),
        ValueLayout.JAVA_LONG.withName("sections_visited"),
        ValueLayout.JAVA_LONG.withName("simd_vectors_evaluated"),
        ValueLayout.JAVA_LONG.withName("entities_tested"),
        ValueLayout.JAVA_LONG.withName("intersections_emitted")
    );

    public static final FunctionDescriptor FN_ABI_VERSION = FunctionDescriptor.of(ValueLayout.JAVA_INT);
    public static final FunctionDescriptor FN_TARGET_INFO = FunctionDescriptor.of(ValueLayout.JAVA_INT);

    public static final FunctionDescriptor FN_ENGINE_CREATE = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );
    public static final FunctionDescriptor FN_ENGINE_DESTROY = FunctionDescriptor.ofVoid(ValueLayout.ADDRESS);
    public static final FunctionDescriptor FN_ENGINE_ALLOCATED_BYTES = FunctionDescriptor.of(
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_WORLD_CREATE = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );
    public static final FunctionDescriptor FN_WORLD_DESTROY = FunctionDescriptor.ofVoid(ValueLayout.ADDRESS);
    public static final FunctionDescriptor FN_WORLD_BIND_SOA = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_SECTION_SET_STATUS = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_INT
    );
    public static final FunctionDescriptor FN_SECTION_REMOVE_KEY = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG
    );
    public static final FunctionDescriptor FN_SECTION_ADD_ENTITY = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_INT,
        ValueLayout.JAVA_INT
    );
    public static final FunctionDescriptor FN_SECTION_REMOVE_ENTITY = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_INT
    );

    public static final FunctionDescriptor FN_QUERY_AABB = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_QUERY_AABB_BATCH = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(16L, ENGINE_CONFIG_LAYOUT.byteSize(), "EngineConfig size");
        requireEq(0L, offset(ENGINE_CONFIG_LAYOUT, "abi_version"), "EngineConfig.abi_version");
        requireEq(4L, offset(ENGINE_CONFIG_LAYOUT, "flags"), "EngineConfig.flags");
        requireEq(8L, offset(ENGINE_CONFIG_LAYOUT, "mem_budget_bytes"), "EngineConfig.mem_budget_bytes");

        requireEq(8L, WORLD_CONFIG_LAYOUT.byteSize(), "WorldConfig size");
        requireEq(0L, offset(WORLD_CONFIG_LAYOUT, "initial_entity_cap"), "WorldConfig.initial_entity_cap");
        requireEq(4L, offset(WORLD_CONFIG_LAYOUT, "initial_section_cap"), "WorldConfig.initial_section_cap");

        requireEq(64L, CONTROL_HEADER_LAYOUT.byteSize(), "ControlHeader size");
        requireEq(0L, offset(CONTROL_HEADER_LAYOUT, "dirty_flag"), "ControlHeader.dirty_flag");
        requireEq(4L, offset(CONTROL_HEADER_LAYOUT, "fault_mode"), "ControlHeader.fault_mode");
        requireEq(8L, offset(CONTROL_HEADER_LAYOUT, "write_sequence"), "ControlHeader.write_sequence");
        requireEq(16L, offset(CONTROL_HEADER_LAYOUT, "reserved"), "ControlHeader.reserved");

        requireEq(80L, SOA_VIEW_LAYOUT.byteSize(), "SoaView size");
        requireEq(0L, offset(SOA_VIEW_LAYOUT, "control"), "SoaView.control");
        requireEq(8L, offset(SOA_VIEW_LAYOUT, "dirty_words"), "SoaView.dirty_words");
        requireEq(16L, offset(SOA_VIEW_LAYOUT, "min_x"), "SoaView.min_x");
        requireEq(24L, offset(SOA_VIEW_LAYOUT, "min_y"), "SoaView.min_y");
        requireEq(32L, offset(SOA_VIEW_LAYOUT, "min_z"), "SoaView.min_z");
        requireEq(40L, offset(SOA_VIEW_LAYOUT, "max_x"), "SoaView.max_x");
        requireEq(48L, offset(SOA_VIEW_LAYOUT, "max_y"), "SoaView.max_y");
        requireEq(56L, offset(SOA_VIEW_LAYOUT, "max_z"), "SoaView.max_z");
        requireEq(64L, offset(SOA_VIEW_LAYOUT, "type_mask"), "SoaView.type_mask");
        requireEq(72L, offset(SOA_VIEW_LAYOUT, "capacity"), "SoaView.capacity");
        requireEq(76L, offset(SOA_VIEW_LAYOUT, "dirty_words_len"), "SoaView.dirty_words_len");

        requireEq(48L, AABB_LAYOUT.byteSize(), "Aabb size");
        requireEq(0L, offset(AABB_LAYOUT, "min_x"), "Aabb.min_x");
        requireEq(24L, offset(AABB_LAYOUT, "max_x"), "Aabb.max_x");
        requireEq(40L, offset(AABB_LAYOUT, "max_z"), "Aabb.max_z");

        requireEq(48L, QUERY_STATS_LAYOUT.byteSize(), "QueryStats size");
        requireEq(0L, offset(QUERY_STATS_LAYOUT, "queries_executed"), "QueryStats.queries_executed");
        requireEq(40L, offset(QUERY_STATS_LAYOUT, "intersections_emitted"), "QueryStats.intersections_emitted");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private AnvilLayouts() {}
}
