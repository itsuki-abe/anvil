const std = @import("std");
const abi = @import("abi");

pub const ANVIL_MESH_GRID_DIM: u32 = 20;
pub const ANVIL_MESH_GRID_VOLUME: u32 = 8000;

pub const ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE: u16 = 1;
pub const ANVIL_VOXEL_FLAG_SOLID_RENDER: u16 = 2;
pub const ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK: u16 = 4;
pub const ANVIL_VOXEL_FLAG_EMISSIVE: u16 = 8;
pub const ANVIL_VOXEL_OPAQUE_FACE_SHIFT: u4 = 4;

pub const MeshLighterMode = enum(u32) {
    vanilla = 0,
    neoforge_enhanced = 1,
};

pub const MeshFaultMode = enum(u32) {
    none = 0,
    flat_fullbright_ao = 1,
    cull_all_faces = 2,
};

pub const ANVIL_QUAD_FLAG_USE_AO: u32 = 1;
pub const ANVIL_QUAD_FLAG_HAS_CULL_DIR: u32 = 2;
pub const ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE: u32 = 4;
pub const ANVIL_QUAD_FLAG_SKIP_FAST_CULL: u32 = 8;

pub const MeshQuadInput = extern struct {
    local_x: u8,
    local_y: u8,
    local_z: u8,
    nominal_dir: u8,
    cull_dir: u8,
    shade_dir: u8,
    layer_id: u8,
    light_emission: u8,
    quad_flags: u32,
    tint_color_argb: u32,
    baked_quad_slot: u32,
    pos_x_f32_bits: u32,
    pos_y_f32_bits: u32,
    pos_z_f32_bits: u32,
    vert_xyz_f32_bits: [12]u32,
    reserved0: u32,
    reserved1: u32,
};

pub const MeshSectionConfig = extern struct {
    lighter_mode: u32,
    cardinal_shade_f32_bits: [6]u32,
    fault_mode: u32,
    flags: u32,
    quad_count: u32,
    max_faces_per_layer: [3]u32,
    reserved: u32,
};

pub const MeshSectionStats = extern struct {
    sections_compiled: u64,
    quads_input: u64,
    quads_culled: u64,
    quads_emitted: u64,
    ao_quads_lit: u64,
    simd_batches_evaluated: u64,
};

comptime {
    std.debug.assert(@sizeOf(MeshQuadInput) == 88);
    std.debug.assert(@alignOf(MeshQuadInput) == 4);
    std.debug.assert(@offsetOf(MeshQuadInput, "local_x") == 0);
    std.debug.assert(@offsetOf(MeshQuadInput, "local_y") == 1);
    std.debug.assert(@offsetOf(MeshQuadInput, "local_z") == 2);
    std.debug.assert(@offsetOf(MeshQuadInput, "nominal_dir") == 3);
    std.debug.assert(@offsetOf(MeshQuadInput, "cull_dir") == 4);
    std.debug.assert(@offsetOf(MeshQuadInput, "shade_dir") == 5);
    std.debug.assert(@offsetOf(MeshQuadInput, "layer_id") == 6);
    std.debug.assert(@offsetOf(MeshQuadInput, "light_emission") == 7);
    std.debug.assert(@offsetOf(MeshQuadInput, "quad_flags") == 8);
    std.debug.assert(@offsetOf(MeshQuadInput, "tint_color_argb") == 12);
    std.debug.assert(@offsetOf(MeshQuadInput, "baked_quad_slot") == 16);
    std.debug.assert(@offsetOf(MeshQuadInput, "pos_x_f32_bits") == 20);
    std.debug.assert(@offsetOf(MeshQuadInput, "pos_y_f32_bits") == 24);
    std.debug.assert(@offsetOf(MeshQuadInput, "pos_z_f32_bits") == 28);
    std.debug.assert(@offsetOf(MeshQuadInput, "vert_xyz_f32_bits") == 32);
    std.debug.assert(@offsetOf(MeshQuadInput, "reserved0") == 80);
    std.debug.assert(@offsetOf(MeshQuadInput, "reserved1") == 84);

    std.debug.assert(@sizeOf(MeshSectionConfig) == 56);
    std.debug.assert(@alignOf(MeshSectionConfig) == 4);
    std.debug.assert(@offsetOf(MeshSectionConfig, "lighter_mode") == 0);
    std.debug.assert(@offsetOf(MeshSectionConfig, "cardinal_shade_f32_bits") == 4);
    std.debug.assert(@offsetOf(MeshSectionConfig, "fault_mode") == 28);
    std.debug.assert(@offsetOf(MeshSectionConfig, "flags") == 32);
    std.debug.assert(@offsetOf(MeshSectionConfig, "quad_count") == 36);
    std.debug.assert(@offsetOf(MeshSectionConfig, "max_faces_per_layer") == 40);
    std.debug.assert(@offsetOf(MeshSectionConfig, "reserved") == 52);

    std.debug.assert(@sizeOf(MeshSectionStats) == 48);
    std.debug.assert(@alignOf(MeshSectionStats) == 8);
    std.debug.assert(@offsetOf(MeshSectionStats, "sections_compiled") == 0);
    std.debug.assert(@offsetOf(MeshSectionStats, "quads_input") == 8);
    std.debug.assert(@offsetOf(MeshSectionStats, "quads_culled") == 16);
    std.debug.assert(@offsetOf(MeshSectionStats, "quads_emitted") == 24);
    std.debug.assert(@offsetOf(MeshSectionStats, "ao_quads_lit") == 32);
    std.debug.assert(@offsetOf(MeshSectionStats, "simd_batches_evaluated") == 40);
}

pub export fn anvil_mesh_compile_section_quads(
    voxel_flags_8000: ?[*]const u16,
    voxel_shade_f32_bits_8000: ?[*]const u32,
    voxel_light_u32_8000: ?[*]const u32,
    quads_in: ?[*]const MeshQuadInput,
    cfg: ?*const MeshSectionConfig,
    out_face_buf_solid: ?[*]u8,
    out_face_buf_cutout: ?[*]u8,
    out_face_buf_translucent: ?[*]u8,
    out_unique_quad_slots_solid: ?[*]u32,
    out_unique_quad_slots_cutout: ?[*]u32,
    out_unique_quad_slots_translucent: ?[*]u32,
    scratch_dedup_table_3x: ?[*]i32,
    dedup_stride: u32,
    out_emitted_faces_3: ?[*]u32,
    out_unique_counts_3: ?[*]u32,
    out_stats: ?*MeshSectionStats,
) callconv(.c) i32 {
    _ = dedup_stride;
    if (voxel_flags_8000 == null or
        voxel_shade_f32_bits_8000 == null or
        voxel_light_u32_8000 == null or
        cfg == null or
        out_emitted_faces_3 == null or
        out_unique_counts_3 == null)
    {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    const c = cfg.?;
    if (c.quad_count > 0 and (quads_in == null or scratch_dedup_table_3x == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (c.max_faces_per_layer[0] > 0 and (out_face_buf_solid == null or out_unique_quad_slots_solid == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (c.max_faces_per_layer[1] > 0 and (out_face_buf_cutout == null or out_unique_quad_slots_cutout == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (c.max_faces_per_layer[2] > 0 and (out_face_buf_translucent == null or out_unique_quad_slots_translucent == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    out_emitted_faces_3.?[0] = 0;
    out_emitted_faces_3.?[1] = 0;
    out_emitted_faces_3.?[2] = 0;
    out_unique_counts_3.?[0] = 0;
    out_unique_counts_3.?[1] = 0;
    out_unique_counts_3.?[2] = 0;
    if (out_stats) |st| {
        st.* = std.mem.zeroes(MeshSectionStats);
    }
    return @intFromEnum(abi.ErrorCode.fallback_required);
}

test {
    std.testing.refAllDecls(@This());
}

test "mesher_v4 stub validates null pointers and returns fallback_required" {
    var flags: [8000]u16 = [_]u16{0} ** 8000;
    var shade: [8000]u32 = [_]u32{0} ** 8000;
    var light: [8000]u32 = [_]u32{0} ** 8000;
    const cfg: MeshSectionConfig = std.mem.zeroes(MeshSectionConfig);
    var emitted: [3]u32 = .{ 1, 2, 3 };
    var unique: [3]u32 = .{ 4, 5, 6 };

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_mesh_compile_section_quads(null, &shade, &light, null, &cfg, null, null, null, null, null, null, null, 0, &emitted, &unique, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil_mesh_compile_section_quads(&flags, &shade, &light, null, &cfg, null, null, null, null, null, null, null, 0, &emitted, &unique, null),
    );
    try std.testing.expectEqual(@as(u32, 0), emitted[0]);
    try std.testing.expectEqual(@as(u32, 0), unique[0]);
}
