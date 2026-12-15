const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const cpu_features = @import("../spatial/phase1b_exports.zig").cpu_features;
pub const terrain_mesher = @import("terrain_mesher.zig");

pub const ANVIL_MESH_GRID_DIM: u32 = 20;
pub const ANVIL_MESH_GRID_VOLUME: u32 = 8000;

pub const ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE: u16 = 1;
pub const ANVIL_VOXEL_FLAG_SOLID_RENDER: u16 = 2;
pub const ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK: u16 = 4;
pub const ANVIL_VOXEL_FLAG_EMISSIVE: u16 = 8;
pub const ANVIL_VOXEL_OPAQUE_FACE_SHIFT: u4 = 4;
pub const ANVIL_VOXEL_FLAG_LEAVES: u16 = 1024;
pub const ANVIL_VOXEL_FLAG_GLASS_LIKE: u16 = 2048;

pub const MeshLighterMode = enum(u32) {
    vanilla = 0,
    neoforge_enhanced = 1,
    fabric_indigo = 2,

    pub fn fromRaw(raw: u32) ?MeshLighterMode {
        return switch (raw) {
            0 => .vanilla,
            1 => .neoforge_enhanced,
            2 => .fabric_indigo,
            else => null,
        };
    }
};

pub const MeshFaultMode = enum(u32) {
    none = 0,
    flat_fullbright_ao = 1,
    cull_all_faces = 2,

    pub fn fromRaw(raw: u32) ?MeshFaultMode {
        return switch (raw) {
            0 => .none,
            1 => .flat_fullbright_ao,
            2 => .cull_all_faces,
            else => null,
        };
    }
};

pub const ANVIL_QUAD_FLAG_USE_AO: u32 = 1;
pub const ANVIL_QUAD_FLAG_HAS_CULL_DIR: u32 = 2;
pub const ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE: u32 = 4;
pub const ANVIL_QUAD_FLAG_SKIP_FAST_CULL: u32 = 8;

pub const ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB: u32 = 1;
pub const ANVIL_MESH_CFG_FLAG_BUCKET_FACES: u32 = 2;
pub const ANVIL_MESH_CFG_FLAG_LIGHTWEIGHT_CULL: u32 = 4;
pub const ANVIL_QUAD_EXT_FLAT_USE_CULL_POS: u32 = 0x100;
pub const ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE: u32 = 0x200;
pub const ANVIL_QUAD_EXT_NO_NOMINAL_DIR: u32 = 0x400;
pub const ANVIL_QUAD_EXT_UNBUCKETED: u32 = 0x800;
pub const ANVIL_QUAD_EXT2_PRELIT_FLUID: u32 = 0x8000_0000;
pub const ANVIL_MESH_BUCKET_COUNT: u32 = 7;
pub const ANVIL_MESH_EMITTED_BUCKETED_LEN: u32 = 17;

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
    const vf = voxel_flags_8000 orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const vs = voxel_shade_f32_bits_8000 orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const vl = voxel_light_u32_8000 orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const c = cfg orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const em_ptr = out_emitted_faces_3 orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const uq_ptr = out_unique_counts_3 orelse return @intFromEnum(abi.ErrorCode.invalid_arg);

    const lighter = MeshLighterMode.fromRaw(c.lighter_mode) orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const fault = MeshFaultMode.fromRaw(c.fault_mode) orelse return @intFromEnum(abi.ErrorCode.invalid_arg);

    if (c.max_faces_per_layer[0] > 0 and (out_face_buf_solid == null or out_unique_quad_slots_solid == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (c.max_faces_per_layer[1] > 0 and (out_face_buf_cutout == null or out_unique_quad_slots_cutout == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (c.max_faces_per_layer[2] > 0 and (out_face_buf_translucent == null or out_unique_quad_slots_translucent == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    const em_arr: *[3]u32 = em_ptr[0..3];
    const uq_arr: *[3]u32 = uq_ptr[0..3];
    const bucket_counts_14: ?*[14]u32 = if ((c.flags & ANVIL_MESH_CFG_FLAG_BUCKET_FACES) != 0)
        em_ptr[3..17]
    else
        null;

    if (c.quad_count == 0) {
        em_arr.* = .{ 0, 0, 0 };
        uq_arr.* = .{ 0, 0, 0 };
        if (bucket_counts_14) |bc| {
            bc.* = [_]u32{0} ** 14;
        }
        if (out_stats) |st| {
            st.* = .{
                .sections_compiled = 1,
                .quads_input = 0,
                .quads_culled = 0,
                .quads_emitted = 0,
                .ao_quads_lit = 0,
                .simd_batches_evaluated = 0,
            };
        }
        return @intFromEnum(abi.ErrorCode.ok);
    }

    const q_ptr = quads_in orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const dedup_ptr = scratch_dedup_table_3x orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (dedup_stride == 0) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    return @intFromEnum(terrain_mesher.compileSectionQuads(
        vf,
        vs,
        vl,
        q_ptr,
        c.*,
        lighter,
        fault,
        .{ out_face_buf_solid, out_face_buf_cutout, out_face_buf_translucent },
        .{ out_unique_quad_slots_solid, out_unique_quad_slots_cutout, out_unique_quad_slots_translucent },
        dedup_ptr,
        dedup_stride,
        em_arr,
        bucket_counts_14,
        uq_arr,
        out_stats,
    ));
}

test {
    std.testing.refAllDecls(@This());
    _ = terrain_mesher;
}

fn testGridIndex(lx: i32, ly: i32, lz: i32) usize {
    const gx: usize = @intCast(lx + 2);
    const gy: usize = @intCast(ly + 2);
    const gz: usize = @intCast(lz + 2);
    return (gz * 20 + gy) * 20 + gx;
}

fn testPackLight(blk: u32, sky: u32) u32 {
    return (blk << 4) | (sky << 20);
}

fn testMakeUpFaceVerts(y: f32, min_x: f32, min_z: f32, max_x: f32, max_z: f32) [12]u32 {
    return .{
        @bitCast(min_x), @bitCast(y), @bitCast(min_z),
        @bitCast(min_x), @bitCast(y), @bitCast(max_z),
        @bitCast(max_x), @bitCast(y), @bitCast(max_z),
        @bitCast(max_x), @bitCast(y), @bitCast(min_z),
    };
}

fn testDefaultCardinals() [6]u32 {
    return .{
        @bitCast(@as(f32, 0.5)),
        @bitCast(@as(f32, 1.0)),
        @bitCast(@as(f32, 0.8)),
        @bitCast(@as(f32, 0.8)),
        @bitCast(@as(f32, 0.6)),
        @bitCast(@as(f32, 0.6)),
    };
}

test "mesher_v4 validates null pointers, empty sections, buffer_too_small, and out-of-bounds inputs" {
    var flags: [8000]u16 = [_]u16{ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE} ** 8000;
    var shade: [8000]u32 = [_]u32{@bitCast(@as(f32, 1.0))} ** 8000;
    var light: [8000]u32 = [_]u32{0} ** 8000;
    var cfg: MeshSectionConfig = std.mem.zeroes(MeshSectionConfig);
    cfg.cardinal_shade_f32_bits = testDefaultCardinals();
    var emitted: [3]u32 = .{ 9, 9, 9 };
    var unique: [3]u32 = .{ 9, 9, 9 };
    var stats: MeshSectionStats = undefined;

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_mesh_compile_section_quads(null, &shade, &light, null, &cfg, null, null, null, null, null, null, null, 0, &emitted, &unique, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_mesh_compile_section_quads(&flags, &shade, &light, null, &cfg, null, null, null, null, null, null, null, 0, &emitted, &unique, &stats),
    );
    try std.testing.expectEqual(@as(u32, 0), emitted[0]);
    try std.testing.expectEqual(@as(u32, 0), unique[0]);
    try std.testing.expectEqual(@as(u64, 1), stats.sections_compiled);

    var q: [1]MeshQuadInput = .{.{
        .local_x = 0,
        .local_y = 0,
        .local_z = 0,
        .nominal_dir = 1,
        .cull_dir = 1,
        .shade_dir = 1,
        .layer_id = 0,
        .light_emission = 0,
        .quad_flags = ANVIL_QUAD_FLAG_USE_AO,
        .tint_color_argb = 0xFFFFFFFF,
        .baked_quad_slot = 0,
        .pos_x_f32_bits = 0,
        .pos_y_f32_bits = 0,
        .pos_z_f32_bits = 0,
        .vert_xyz_f32_bits = testMakeUpFaceVerts(1.0, 0.0, 0.0, 1.0, 1.0),
        .reserved0 = 0,
        .reserved1 = 0,
    }};
    var dedup: [3]i32 = .{ -1, -1, -1 };
    var out_buf: [32]u8 = undefined;
    var uniq_slots: [1]u32 = undefined;
    cfg.quad_count = 1;
    cfg.max_faces_per_layer = .{ 0, 0, 0 };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.buffer_too_small),
        anvil_mesh_compile_section_quads(&flags, &shade, &light, &q, &cfg, &out_buf, null, null, &uniq_slots, null, null, &dedup, 1, &emitted, &unique, null),
    );

    cfg.max_faces_per_layer = .{ 1, 0, 0 };
    q[0].local_x = 16;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_mesh_compile_section_quads(&flags, &shade, &light, &q, &cfg, &out_buf, null, null, &uniq_slots, null, null, &dedup, 1, &emitted, &unique, null),
    );
}

test "mesher_v4 compiles 8-wide hidden-face culling, Vanilla and NeoForge Smooth AO, O(1) dedup, PulledFormats 32B emission, and fault modes" {
    defer _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));

    var flags: [8000]u16 = [_]u16{ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE} ** 8000;
    var shade: [8000]u32 = [_]u32{@bitCast(@as(f32, 1.0))} ** 8000;
    var light: [8000]u32 = [_]u32{testPackLight(4, 15)} ** 8000;

    const full_opaque: u16 = ANVIL_VOXEL_FLAG_SOLID_RENDER |
        ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK |
        (@as(u16, 0x3F) << ANVIL_VOXEL_OPAQUE_FACE_SHIFT);

    flags[testGridIndex(4, 4, 4)] = full_opaque;
    shade[testGridIndex(4, 4, 4)] = @bitCast(@as(f32, 0.2));
    light[testGridIndex(4, 4, 4)] = 0;

    flags[testGridIndex(4, 5, 4)] = full_opaque;
    shade[testGridIndex(4, 5, 4)] = @bitCast(@as(f32, 0.2));
    light[testGridIndex(4, 5, 4)] = 0;

    flags[testGridIndex(5, 4, 4)] = full_opaque;
    shade[testGridIndex(5, 4, 4)] = @bitCast(@as(f32, 0.2));
    light[testGridIndex(5, 4, 4)] = 0;

    flags[testGridIndex(6, 5, 4)] = full_opaque;
    shade[testGridIndex(6, 5, 4)] = @bitCast(@as(f32, 0.2));
    light[testGridIndex(6, 5, 4)] = 0;

    var quads: [10]MeshQuadInput = undefined;
    for (0..10) |i| {
        const is_occluded = (i == 0);
        const lx: u8 = if (is_occluded) 4 else 5;
        const layer: u8 = if (i < 6) 0 else if (i < 8) 1 else 2;
        const slot: u32 = @intCast(i % 3);
        quads[i] = .{
            .local_x = lx,
            .local_y = 4,
            .local_z = 4,
            .nominal_dir = 1,
            .cull_dir = 1,
            .shade_dir = 1,
            .layer_id = layer,
            .light_emission = if (i == 9) 12 else 0,
            .quad_flags = ANVIL_QUAD_FLAG_USE_AO | ANVIL_QUAD_FLAG_HAS_CULL_DIR,
            .tint_color_argb = 0x80112233,
            .baked_quad_slot = slot,
            .pos_x_f32_bits = @bitCast(@as(f32, @floatFromInt(lx))),
            .pos_y_f32_bits = @bitCast(@as(f32, 4.0)),
            .pos_z_f32_bits = @bitCast(@as(f32, 4.0)),
            .vert_xyz_f32_bits = testMakeUpFaceVerts(1.0, 0.0, 0.0, 1.0, 1.0),
            .reserved0 = 0,
            .reserved1 = 0,
        };
    }

    var cfg: MeshSectionConfig = .{
        .lighter_mode = @intFromEnum(MeshLighterMode.vanilla),
        .cardinal_shade_f32_bits = testDefaultCardinals(),
        .fault_mode = @intFromEnum(MeshFaultMode.none),
        .flags = 0,
        .quad_count = 10,
        .max_faces_per_layer = .{ 16, 16, 16 },
        .reserved = 0,
    };

    var out_solid: [16 * 32]u8 = [_]u8{0xAA} ** (16 * 32);
    var out_cutout: [16 * 32]u8 = [_]u8{0xAA} ** (16 * 32);
    var out_trans: [16 * 32]u8 = [_]u8{0xAA} ** (16 * 32);
    var uniq_solid: [16]u32 = undefined;
    var uniq_cutout: [16]u32 = undefined;
    var uniq_trans: [16]u32 = undefined;
    var dedup: [3 * 8]i32 = [_]i32{-1} ** 24;
    var emitted: [3]u32 = .{ 0, 0, 0 };
    var unique_cnt: [3]u32 = .{ 0, 0, 0 };
    var stats: MeshSectionStats = undefined;

    try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_baseline)));
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_mesh_compile_section_quads(
            &flags,
            &shade,
            &light,
            &quads,
            &cfg,
            &out_solid,
            &out_cutout,
            &out_trans,
            &uniq_solid,
            &uniq_cutout,
            &uniq_trans,
            &dedup,
            8,
            &emitted,
            &unique_cnt,
            &stats,
        ),
    );
    try std.testing.expectEqual(@as(u32, 5), emitted[0]);
    try std.testing.expectEqual(@as(u32, 2), emitted[1]);
    try std.testing.expectEqual(@as(u32, 2), emitted[2]);
    try std.testing.expectEqual(@as(u32, 3), unique_cnt[0]);
    try std.testing.expectEqualSlices(u32, &[_]u32{ 1, 2, 0 }, uniq_solid[0..3]);
    try std.testing.expectEqual(@as(u64, 1), stats.sections_compiled);
    try std.testing.expectEqual(@as(u64, 10), stats.quads_input);
    try std.testing.expectEqual(@as(u64, 1), stats.quads_culled);
    try std.testing.expectEqual(@as(u64, 9), stats.quads_emitted);
    try std.testing.expectEqual(@as(u8, 0x80), out_solid[4]);
    try std.testing.expectEqual(@as(u8, 0x11), out_solid[5]);
    try std.testing.expectEqual(@as(u8, 0x22), out_solid[6]);
    try std.testing.expectEqual(@as(u8, 0x33), out_solid[7]);
    try std.testing.expectEqual(@as(u64, 0), std.mem.readInt(u64, out_solid[24..32], .little));

    if (builtin.cpu.arch == .x86_64 and cpu_features.hardwareSimdLevel() == .avx2) {
        var out_solid_avx: [16 * 32]u8 = [_]u8{0xAA} ** (16 * 32);
        var out_cutout_avx: [16 * 32]u8 = [_]u8{0xAA} ** (16 * 32);
        var out_trans_avx: [16 * 32]u8 = [_]u8{0xAA} ** (16 * 32);
        var uniq_solid_avx: [16]u32 = undefined;
        var uniq_cutout_avx: [16]u32 = undefined;
        var uniq_trans_avx: [16]u32 = undefined;
        var dedup_avx: [3 * 8]i32 = [_]i32{-1} ** 24;
        var emitted_avx: [3]u32 = .{ 0, 0, 0 };
        var unique_avx: [3]u32 = .{ 0, 0, 0 };
        var stats_avx: MeshSectionStats = undefined;

        try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_avx2)));
        try std.testing.expectEqual(
            @intFromEnum(abi.ErrorCode.ok),
            anvil_mesh_compile_section_quads(
                &flags,
                &shade,
                &light,
                &quads,
                &cfg,
                &out_solid_avx,
                &out_cutout_avx,
                &out_trans_avx,
                &uniq_solid_avx,
                &uniq_cutout_avx,
                &uniq_trans_avx,
                &dedup_avx,
                8,
                &emitted_avx,
                &unique_avx,
                &stats_avx,
            ),
        );
        try std.testing.expectEqual(@as(u64, 1), stats_avx.simd_batches_evaluated);
        try std.testing.expectEqualSlices(u8, out_solid[0 .. emitted[0] * 32], out_solid_avx[0 .. emitted_avx[0] * 32]);
        try std.testing.expectEqualSlices(u8, out_cutout[0 .. emitted[1] * 32], out_cutout_avx[0 .. emitted_avx[1] * 32]);
        try std.testing.expectEqualSlices(u8, out_trans[0 .. emitted[2] * 32], out_trans_avx[0 .. emitted_avx[2] * 32]);
    }

    cfg.lighter_mode = @intFromEnum(MeshLighterMode.neoforge_enhanced);
    quads[1].vert_xyz_f32_bits = .{
        @bitCast(@as(f32, 0.15)), @bitCast(@as(f32, 1.0)), @bitCast(@as(f32, 0.15)),
        @bitCast(@as(f32, 0.15)), @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, 0.15)),
        @bitCast(@as(f32, 0.85)), @bitCast(@as(f32, 0.0)), @bitCast(@as(f32, 0.85)),
        @bitCast(@as(f32, 0.85)), @bitCast(@as(f32, 1.0)), @bitCast(@as(f32, 0.85)),
    };
    dedup = [_]i32{-1} ** 24;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_mesh_compile_section_quads(
            &flags,
            &shade,
            &light,
            &quads,
            &cfg,
            &out_solid,
            &out_cutout,
            &out_trans,
            &uniq_solid,
            &uniq_cutout,
            &uniq_trans,
            &dedup,
            8,
            &emitted,
            &unique_cnt,
            &stats,
        ),
    );
    try std.testing.expectEqual(@as(u32, 5), emitted[0]);

    cfg.lighter_mode = @intFromEnum(MeshLighterMode.fabric_indigo);
    dedup = [_]i32{-1} ** 24;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_mesh_compile_section_quads(
            &flags,
            &shade,
            &light,
            &quads,
            &cfg,
            &out_solid,
            &out_cutout,
            &out_trans,
            &uniq_solid,
            &uniq_cutout,
            &uniq_trans,
            &dedup,
            8,
            &emitted,
            &unique_cnt,
            &stats,
        ),
    );
    try std.testing.expectEqual(@as(u32, 5), emitted[0]);

    cfg.fault_mode = @intFromEnum(MeshFaultMode.flat_fullbright_ao);
    dedup = [_]i32{-1} ** 24;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_mesh_compile_section_quads(
            &flags,
            &shade,
            &light,
            &quads,
            &cfg,
            &out_solid,
            &out_cutout,
            &out_trans,
            &uniq_solid,
            &uniq_cutout,
            &uniq_trans,
            &dedup,
            8,
            &emitted,
            &unique_cnt,
            &stats,
        ),
    );
    try std.testing.expectEqual(@as(u32, 0xFFFF_FFFF), std.mem.readInt(u32, out_solid[8..12], .little));
    try std.testing.expectEqual(@as(u64, 0xF0F0_F0F0_F0F0_F0F0), std.mem.readInt(u64, out_solid[12..20], .little));

    cfg.fault_mode = @intFromEnum(MeshFaultMode.cull_all_faces);
    dedup = [_]i32{-1} ** 24;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_mesh_compile_section_quads(
            &flags,
            &shade,
            &light,
            &quads,
            &cfg,
            &out_solid,
            &out_cutout,
            &out_trans,
            &uniq_solid,
            &uniq_cutout,
            &uniq_trans,
            &dedup,
            8,
            &emitted,
            &unique_cnt,
            &stats,
        ),
    );
    try std.testing.expectEqual(@as(u32, 0), emitted[0]);
    try std.testing.expectEqual(@as(u64, 10), stats.quads_culled);

    try std.testing.expectEqual(@as(i32, 0), terrain_mesher.javaMathRoundF32(-0.5));
    try std.testing.expectEqual(@as(i32, 0), terrain_mesher.javaMathRoundF32(@bitCast(@as(u32, 0xbeffffff))));
    try std.testing.expectEqual(@as(i32, -1), terrain_mesher.javaMathRoundF32(-0.500001));
    try std.testing.expectEqual(@as(u32, 7), terrain_mesher.packPositionChannel(0.0));
    try std.testing.expectEqual(@as(u32, 22), terrain_mesher.packPositionChannel(1.0));
}

test "mesher_v4 partitions solid and cutout faces into 7 directional buckets and leaves translucent untouched" {
    var flags: [8000]u16 = [_]u16{ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE} ** 8000;
    var shade: [8000]u32 = [_]u32{@bitCast(@as(f32, 1.0))} ** 8000;
    var light: [8000]u32 = [_]u32{testPackLight(15, 15)} ** 8000;

    var quads: [9]MeshQuadInput = undefined;
    const dirs = [7]u8{ 5, 0, 3, 1, 4, 2, 1 };
    for (0..7) |i| {
        const is_unassigned = (i == 6);
        quads[i] = .{
            .local_x = @intCast(i + 1),
            .local_y = 4,
            .local_z = 4,
            .nominal_dir = dirs[i],
            .cull_dir = dirs[i],
            .shade_dir = dirs[i],
            .layer_id = 0,
            .light_emission = 0,
            .quad_flags = if (is_unassigned) 0 else ANVIL_QUAD_FLAG_HAS_CULL_DIR,
            .tint_color_argb = @as(u32, 0xFF000000) | @as(u32, @intCast(i + 1)),
            .baked_quad_slot = 0,
            .pos_x_f32_bits = @bitCast(@as(f32, @floatFromInt(i + 1))),
            .pos_y_f32_bits = @bitCast(@as(f32, 4.0)),
            .pos_z_f32_bits = @bitCast(@as(f32, 4.0)),
            .vert_xyz_f32_bits = testMakeUpFaceVerts(1.0, 0.0, 0.0, 1.0, 1.0),
            .reserved0 = 0,
            .reserved1 = 0,
        };
    }
    quads[7] = quads[0];
    quads[7].layer_id = 1;
    quads[7].nominal_dir = 2;
    quads[7].cull_dir = 2;
    quads[7].tint_color_argb = 0xFF000077;

    quads[8] = quads[0];
    quads[8].layer_id = 2;
    quads[8].nominal_dir = 1;
    quads[8].cull_dir = 1;
    quads[8].tint_color_argb = 0xFF000088;

    var cfg: MeshSectionConfig = .{
        .lighter_mode = @intFromEnum(MeshLighterMode.vanilla),
        .cardinal_shade_f32_bits = testDefaultCardinals(),
        .fault_mode = @intFromEnum(MeshFaultMode.none),
        .flags = ANVIL_MESH_CFG_FLAG_BUCKET_FACES,
        .quad_count = 9,
        .max_faces_per_layer = .{ 16, 16, 16 },
        .reserved = 0,
    };

    var out_solid: [16 * 32]u8 = [_]u8{0xAA} ** (16 * 32);
    var out_cutout: [16 * 32]u8 = [_]u8{0xAA} ** (16 * 32);
    var out_trans: [16 * 32]u8 = [_]u8{0xAA} ** (16 * 32);
    var uniq_solid: [16]u32 = undefined;
    var uniq_cutout: [16]u32 = undefined;
    var uniq_trans: [16]u32 = undefined;
    var dedup: [3 * 4]i32 = [_]i32{-1} ** 12;
    var emitted: [17]u32 = [_]u32{0} ** 17;
    var unique_cnt: [3]u32 = .{ 0, 0, 0 };

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_mesh_compile_section_quads(
            &flags,
            &shade,
            &light,
            &quads,
            &cfg,
            &out_solid,
            &out_cutout,
            &out_trans,
            &uniq_solid,
            &uniq_cutout,
            &uniq_trans,
            &dedup,
            4,
            &emitted,
            &unique_cnt,
            null,
        ),
    );
    try std.testing.expectEqual(@as(u32, 7), emitted[0]);
    try std.testing.expectEqual(@as(u32, 1), emitted[1]);
    try std.testing.expectEqual(@as(u32, 1), emitted[2]);
    for (0..7) |b| {
        try std.testing.expectEqual(@as(u32, 1), emitted[3 + b]);
        try std.testing.expectEqual(@as(u64, 0), std.mem.readInt(u64, out_solid[b * 32 + 24 ..][0..8], .little));
    }
    try std.testing.expectEqual(@as(u8, 7), out_solid[0 * 32 + 7]);
    try std.testing.expectEqual(@as(u8, 2), out_solid[1 * 32 + 7]);
    try std.testing.expectEqual(@as(u8, 4), out_solid[2 * 32 + 7]);
    try std.testing.expectEqual(@as(u8, 6), out_solid[3 * 32 + 7]);
    try std.testing.expectEqual(@as(u8, 3), out_solid[4 * 32 + 7]);
    try std.testing.expectEqual(@as(u8, 5), out_solid[5 * 32 + 7]);
    try std.testing.expectEqual(@as(u8, 1), out_solid[6 * 32 + 7]);

    try std.testing.expectEqual(@as(u32, 1), emitted[10 + 3]);
    try std.testing.expectEqual(@as(u64, 0), std.mem.readInt(u64, out_cutout[24..32], .little));
    try std.testing.expectEqual(@as(u8, 0x88), out_trans[7]);
}

test "mesher_v4 lightweight leaf culling keeps depth-1 canopy and culls interior leaves" {
    var flags: [8000]u16 = [_]u16{ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE} ** 8000;
    var shade: [8000]u32 = [_]u32{@bitCast(@as(f32, 1.0))} ** 8000;
    var light: [8000]u32 = [_]u32{testPackLight(15, 15)} ** 8000;

    flags[testGridIndex(4, 4, 4)] = ANVIL_VOXEL_FLAG_LEAVES;
    flags[testGridIndex(4, 5, 4)] = ANVIL_VOXEL_FLAG_LEAVES;
    flags[testGridIndex(4, 6, 4)] = ANVIL_VOXEL_FLAG_LEAVES;

    var quads: [2]MeshQuadInput = undefined;
    for (0..2) |i| {
        quads[i] = .{
            .local_x = 4,
            .local_y = @intCast(4 + i),
            .local_z = 4,
            .nominal_dir = 1,
            .cull_dir = 1,
            .shade_dir = 1,
            .layer_id = 1,
            .light_emission = 0,
            .quad_flags = ANVIL_QUAD_FLAG_HAS_CULL_DIR,
            .tint_color_argb = 0xFF00FF00,
            .baked_quad_slot = 0,
            .pos_x_f32_bits = @bitCast(@as(f32, 4.0)),
            .pos_y_f32_bits = @bitCast(@as(f32, @floatFromInt(4 + i))),
            .pos_z_f32_bits = @bitCast(@as(f32, 4.0)),
            .vert_xyz_f32_bits = testMakeUpFaceVerts(1.0, 0.0, 0.0, 1.0, 1.0),
            .reserved0 = 0,
            .reserved1 = 0,
        };
    }

    var cfg: MeshSectionConfig = .{
        .lighter_mode = @intFromEnum(MeshLighterMode.vanilla),
        .cardinal_shade_f32_bits = testDefaultCardinals(),
        .fault_mode = @intFromEnum(MeshFaultMode.none),
        .flags = ANVIL_MESH_CFG_FLAG_LIGHTWEIGHT_CULL,
        .quad_count = 2,
        .max_faces_per_layer = .{ 4, 4, 4 },
        .reserved = 0,
    };

    var out_s: [4 * 32]u8 = undefined;
    var out_c: [4 * 32]u8 = undefined;
    var out_t: [4 * 32]u8 = undefined;
    var us: [4]u32 = undefined;
    var uc: [4]u32 = undefined;
    var ut: [4]u32 = undefined;
    var dedup: [3 * 4]i32 = [_]i32{-1} ** 12;
    var emitted: [3]u32 = .{ 0, 0, 0 };
    var unique_cnt: [3]u32 = .{ 0, 0, 0 };
    var stats: MeshSectionStats = undefined;

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_mesh_compile_section_quads(
            &flags,
            &shade,
            &light,
            &quads,
            &cfg,
            &out_s,
            &out_c,
            &out_t,
            &us,
            &uc,
            &ut,
            &dedup,
            4,
            &emitted,
            &unique_cnt,
            &stats,
        ),
    );
    try std.testing.expectEqual(@as(u32, 1), emitted[1]);
    try std.testing.expectEqual(@as(u64, 1), stats.quads_culled);

    cfg.flags = 0;
    dedup = [_]i32{-1} ** 12;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_mesh_compile_section_quads(
            &flags,
            &shade,
            &light,
            &quads,
            &cfg,
            &out_s,
            &out_c,
            &out_t,
            &us,
            &uc,
            &ut,
            &dedup,
            4,
            &emitted,
            &unique_cnt,
            &stats,
        ),
    );
    try std.testing.expectEqual(@as(u32, 2), emitted[1]);
    try std.testing.expectEqual(@as(u64, 0), stats.quads_culled);
}
