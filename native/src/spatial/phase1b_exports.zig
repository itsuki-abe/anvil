const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const bp = @import("broadphase.zig");
pub const cpu_features = @import("cpu_features.zig");
pub const vc = @import("voxel_collide.zig");

test {
    _ = cpu_features;
    _ = vc;
}

fn mapCollideError(err: vc.CollideError) i32 {
    return @intFromEnum(switch (err) {
        error.InvalidArg => abi.ErrorCode.invalid_arg,
        error.FallbackRequired => abi.ErrorCode.fallback_required,
    });
}

pub export fn anvil_spatial_v2_simd_level() callconv(.c) u32 {
    return @intFromEnum(cpu_features.activeSimdLevel());
}

pub export fn anvil_spatial_v2_hardware_simd_level() callconv(.c) u32 {
    return @intFromEnum(cpu_features.hardwareSimdLevel());
}

pub export fn anvil_spatial_v2_set_simd_override(override_mode: u32) callconv(.c) i32 {
    if (!cpu_features.setSimdOverride(override_mode)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_spatial_v2_collide_axis(
    axis: u32,
    entity_box: ?*const abi.Aabb,
    delta: f64,
    batch: ?*const vc.CollideBatch,
    out_delta: ?*f64,
    out_stats: ?*vc.SpatialV2Stats,
) callconv(.c) i32 {
    const box = entity_box orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const b = batch orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out = out_delta orelse return @intFromEnum(abi.ErrorCode.invalid_arg);

    const res = vc.collideAxis(axis, box.*, delta, b.*, out_stats) catch |err| return mapCollideError(err);
    out.* = res;
    return @intFromEnum(abi.ErrorCode.ok);
}

pub export fn anvil_spatial_v2_collide_movement(
    movement: ?*const vc.Vec3,
    entity_box: ?*const abi.Aabb,
    batch: ?*const vc.CollideBatch,
    out_movement: ?*vc.Vec3,
    out_stats: ?*vc.SpatialV2Stats,
) callconv(.c) i32 {
    const mv = movement orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const box = entity_box orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const b = batch orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    const out = out_movement orelse return @intFromEnum(abi.ErrorCode.invalid_arg);

    const res = vc.collideMovement(mv.*, box.*, b.*, out_stats) catch |err| return mapCollideError(err);
    out.* = res;
    return @intFromEnum(abi.ErrorCode.ok);
}

const PaddedSoa8 = struct {
    min_x: [8]f64 align(64) = [_]f64{0.0} ** 8,
    min_y: [8]f64 align(64) = [_]f64{0.0} ** 8,
    min_z: [8]f64 align(64) = [_]f64{0.0} ** 8,
    max_x: [8]f64 align(64) = [_]f64{0.0} ** 8,
    max_y: [8]f64 align(64) = [_]f64{0.0} ** 8,
    max_z: [8]f64 align(64) = [_]f64{0.0} ** 8,

    fn set(self: *PaddedSoa8, idx: usize, b: abi.Aabb) void {
        self.min_x[idx] = b.min_x;
        self.min_y[idx] = b.min_y;
        self.min_z[idx] = b.min_z;
        self.max_x[idx] = b.max_x;
        self.max_y[idx] = b.max_y;
        self.max_z[idx] = b.max_z;
    }

    fn view(self: *const PaddedSoa8, box_count: u32) vc.VoxelSoaView {
        return .{
            .min_x = &self.min_x,
            .min_y = &self.min_y,
            .min_z = &self.min_z,
            .max_x = &self.max_x,
            .max_y = &self.max_y,
            .max_z = &self.max_z,
            .box_count = box_count,
            .capacity = 8,
        };
    }
};

fn expectBitsEq(expected: f64, actual: f64) !void {
    const eb: u64 = @bitCast(expected);
    const ab: u64 = @bitCast(actual);
    try std.testing.expectEqual(eb, ab);
}

test "voxel_collide exact 0 ULP boundaries, stair multi-box, signed zero, NaN, fault modes, and SSE2 vs AVX2 parity" {
    defer _ = anvil_spatial_v2_set_simd_override(@intFromEnum(cpu_features.SimdOverride.auto));

    var stair_base: PaddedSoa8 = .{};
    stair_base.set(0, .{ .min_x = 0.0, .min_y = 0.0, .min_z = 0.0, .max_x = 1.0, .max_y = 0.5, .max_z = 1.0 });
    stair_base.set(1, .{ .min_x = 0.5, .min_y = 0.5, .min_z = 0.0, .max_x = 1.0, .max_y = 1.0, .max_z = 1.0 });
    const stair_view = stair_base.view(2);

    var singles: PaddedSoa8 = .{};
    singles.set(0, .{ .min_x = 0.0, .min_y = -1.0, .min_z = 0.0, .max_x = 1.0, .max_y = 0.0, .max_z = 1.0 });
    singles.set(1, .{ .min_x = 1.0, .min_y = -1.0, .min_z = 0.0, .max_x = 2.0, .max_y = 0.0, .max_z = 1.0 });
    singles.set(2, .{ .min_x = 2.0, .min_y = -1.0, .min_z = 0.0, .max_x = 3.0, .max_y = 0.0, .max_z = 1.0 });
    singles.set(3, .{ .min_x = 3.0, .min_y = 0.0, .min_z = 0.0, .max_x = 4.0, .max_y = 2.0, .max_z = 1.0 });
    singles.set(4, .{ .min_x = 1.0, .min_y = 0.0, .min_z = 1.0, .max_x = 2.0, .max_y = 2.0, .max_z = 2.0 });
    const single_view = singles.view(5);

    const cmds = [_]vc.ShapeCmd{
        .{
            .multi_soa = null,
            .offset_x = 0.0,
            .offset_y = 0.0,
            .offset_z = 0.0,
            .kind = @intFromEnum(vc.ShapeCmdKind.single_run),
            .start_index = 0,
            .count = 5,
            .flags = 0,
        },
        .{
            .multi_soa = &stair_view,
            .offset_x = 1.0,
            .offset_y = 0.0,
            .offset_z = 0.0,
            .kind = @intFromEnum(vc.ShapeCmdKind.multi_soa),
            .start_index = 0,
            .count = 1,
            .flags = vc.SHAPE_FLAG_HAS_OFFSET | vc.SHAPE_FLAG_SEAM_X | vc.SHAPE_FLAG_SEAM_Z,
        },
    };

    const batch: vc.CollideBatch = .{
        .single_soa = &single_view,
        .cmds = &cmds,
        .cmd_count = cmds.len,
        .fault_mode = @intFromEnum(vc.SpatialV2FaultMode.none),
    };

    const entity_box: abi.Aabb = .{
        .min_x = 0.2,
        .min_y = 0.05,
        .min_z = 0.2,
        .max_x = 0.8,
        .max_y = 1.85,
        .max_z = 0.8,
    };
    const mv: vc.Vec3 = .{ .x = 0.9, .y = -0.2, .z = 0.3 };

    var out_avx: vc.Vec3 = undefined;
    var stats_avx: vc.SpatialV2Stats = undefined;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_spatial_v2_collide_movement(&mv, &entity_box, &batch, &out_avx, &stats_avx));

    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_spatial_v2_set_simd_override(@intFromEnum(cpu_features.SimdOverride.force_baseline)));
    var out_base: vc.Vec3 = undefined;
    var stats_base: vc.SpatialV2Stats = undefined;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_spatial_v2_collide_movement(&mv, &entity_box, &batch, &out_base, &stats_base));

    try expectBitsEq(@as(f64, 1.0) - @as(f64, 0.8), out_avx.x);
    try expectBitsEq(-0.05, out_avx.y);
    try expectBitsEq(0.3, out_avx.z);
    try expectBitsEq(out_avx.x, out_base.x);
    try expectBitsEq(out_avx.y, out_base.y);
    try expectBitsEq(out_avx.z, out_base.z);
    try std.testing.expectEqual(@as(u64, 0), stats_base.active_simd_level);

    _ = anvil_spatial_v2_set_simd_override(@intFromEnum(cpu_features.SimdOverride.auto));

    const graze_box: abi.Aabb = .{
        .min_x = 0.0,
        .min_y = 1.0 - 0.5e-7,
        .min_z = 0.0,
        .max_x = 0.5,
        .max_y = 2.0,
        .max_z = 0.5,
    };
    var graze_soa: PaddedSoa8 = .{};
    graze_soa.set(0, .{ .min_x = 1.0, .min_y = 0.0, .min_z = 0.0, .max_x = 2.0, .max_y = 1.0, .max_z = 1.0 });
    const graze_view = graze_soa.view(1);
    const graze_cmd = [_]vc.ShapeCmd{.{
        .multi_soa = null,
        .offset_x = 0.0,
        .offset_y = 0.0,
        .offset_z = 0.0,
        .kind = @intFromEnum(vc.ShapeCmdKind.single_run),
        .start_index = 0,
        .count = 1,
        .flags = 0,
    }};
    var graze_batch: vc.CollideBatch = .{
        .single_soa = &graze_view,
        .cmds = &graze_cmd,
        .cmd_count = 1,
        .fault_mode = @intFromEnum(vc.SpatialV2FaultMode.none),
    };
    var graze_delta: f64 = 0.0;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_spatial_v2_collide_axis(0, &graze_box, 1.0, &graze_batch, &graze_delta, null));
    try expectBitsEq(1.0, graze_delta);

    graze_batch.fault_mode = @intFromEnum(vc.SpatialV2FaultMode.ignore_epsilon);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_spatial_v2_collide_axis(0, &graze_box, 1.0, &graze_batch, &graze_delta, null));
    try expectBitsEq(0.5, graze_delta);

    var pillar_soa: PaddedSoa8 = .{};
    pillar_soa.set(0, .{ .min_x = 1.0, .min_y = 0.0, .min_z = 1.0, .max_x = 2.0, .max_y = 2.0, .max_z = 2.0 });
    const pillar_view = pillar_soa.view(1);
    var corner_batch: vc.CollideBatch = .{
        .single_soa = &pillar_view,
        .cmds = &graze_cmd,
        .cmd_count = 1,
        .fault_mode = @intFromEnum(vc.SpatialV2FaultMode.none),
    };
    const corner_box: abi.Aabb = .{ .min_x = 0.2, .min_y = 0.0, .min_z = 0.2, .max_x = 0.8, .max_y = 1.8, .max_z = 0.8 };
    const diag_mv: vc.Vec3 = .{ .x = 0.4, .y = 0.0, .z = 0.5 };
    var diag_none: vc.Vec3 = undefined;
    var diag_swapped: vc.Vec3 = undefined;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_spatial_v2_collide_movement(&diag_mv, &corner_box, &corner_batch, &diag_none, null));
    corner_batch.fault_mode = @intFromEnum(vc.SpatialV2FaultMode.swap_xz_order);
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_spatial_v2_collide_movement(&diag_mv, &corner_box, &corner_batch, &diag_swapped, null));
    try expectBitsEq(@as(f64, 1.0) - @as(f64, 0.8), diag_none.x);
    try expectBitsEq(0.5, diag_none.z);
    try expectBitsEq(0.4, diag_swapped.x);
    try expectBitsEq(@as(f64, 1.0) - @as(f64, 0.8), diag_swapped.z);

    corner_batch.fault_mode = @intFromEnum(vc.SpatialV2FaultMode.none);
    const nan_last_mv: vc.Vec3 = .{ .x = 0.25, .y = -0.0, .z = std.math.nan(f64) };
    var nan_out: vc.Vec3 = undefined;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_spatial_v2_collide_movement(&nan_last_mv, &corner_box, &corner_batch, &nan_out, null));
    try expectBitsEq(0.25, nan_out.x);
    try expectBitsEq(0.0, nan_out.y);
    try std.testing.expect(std.math.isNan(nan_out.z));

    const nan_first_mv: vc.Vec3 = .{ .x = std.math.nan(f64), .y = -0.0, .z = 0.25 };
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.fallback_required), anvil_spatial_v2_collide_movement(&nan_first_mv, &corner_box, &corner_batch, &nan_out, null));

    const empty_batch: vc.CollideBatch = .{
        .single_soa = null,
        .cmds = null,
        .cmd_count = 0,
        .fault_mode = 0,
    };
    const neg_zero_mv: vc.Vec3 = .{ .x = -0.0, .y = -0.0, .z = -0.0 };
    var empty_out: vc.Vec3 = undefined;
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), anvil_spatial_v2_collide_movement(&neg_zero_mv, &corner_box, &empty_batch, &empty_out, null));
    try expectBitsEq(-0.0, empty_out.x);
    try expectBitsEq(-0.0, empty_out.y);
    try expectBitsEq(-0.0, empty_out.z);

    const embedded_box: abi.Aabb = .{ .min_x = 1.1, .min_y = 0.0, .min_z = 0.1, .max_x = 1.3, .max_y = 0.4, .max_z = 0.9 };
    const stair_only_cmd = [_]vc.ShapeCmd{cmds[1]};
    const stair_batch: vc.CollideBatch = .{
        .single_soa = null,
        .cmds = &stair_only_cmd,
        .cmd_count = 1,
        .fault_mode = 0,
    };
    var seam_out: f64 = 0.0;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil_spatial_v2_collide_axis(0, &embedded_box, 0.4, &stair_batch, &seam_out, null),
    );
}

test "broadphase SSE2 vs AVX2 differential parity across multi-section SoA queries" {
    if (builtin.cpu.arch != .x86_64 or cpu_features.hardwareSimdLevel() != .avx2) return;
    defer _ = anvil_spatial_v2_set_simd_override(@intFromEnum(cpu_features.SimdOverride.auto));

    const SIMD_ALIGN: std.mem.Alignment = .@"64";
    const gpa = std.testing.allocator;
    const cap: u32 = 128;

    const ctrl = try gpa.alignedAlloc(abi.ControlHeader, SIMD_ALIGN, 1);
    defer gpa.free(ctrl);
    ctrl[0] = .{ .dirty_flag = 0, .fault_mode = 0, .reserved = .{ 0, 0, 0, 0, 0, 0, 0 } };
    const dw = try gpa.alignedAlloc(u64, SIMD_ALIGN, 2);
    defer gpa.free(dw);
    @memset(dw, 0);

    const min_x = try gpa.alignedAlloc(f64, SIMD_ALIGN, cap);
    defer gpa.free(min_x);
    const min_y = try gpa.alignedAlloc(f64, SIMD_ALIGN, cap);
    defer gpa.free(min_y);
    const min_z = try gpa.alignedAlloc(f64, SIMD_ALIGN, cap);
    defer gpa.free(min_z);
    const max_x = try gpa.alignedAlloc(f64, SIMD_ALIGN, cap);
    defer gpa.free(max_x);
    const max_y = try gpa.alignedAlloc(f64, SIMD_ALIGN, cap);
    defer gpa.free(max_y);
    const max_z = try gpa.alignedAlloc(f64, SIMD_ALIGN, cap);
    defer gpa.free(max_z);
    const tmask = try gpa.alignedAlloc(u64, SIMD_ALIGN, cap);
    defer gpa.free(tmask);

    const engine = try bp.Engine.create(gpa, .{ .abi_version = abi.ANVIL_ABI_VERSION, .flags = 0, .mem_budget_bytes = 0 });
    defer engine.destroy();
    const world = try bp.World.create(engine, .{ .initial_entity_cap = cap, .initial_section_cap = 16 });
    defer world.destroy();

    try world.bindSoa(.{
        .control = &ctrl[0],
        .dirty_words = dw.ptr,
        .min_x = min_x.ptr,
        .min_y = min_y.ptr,
        .min_z = min_z.ptr,
        .max_x = max_x.ptr,
        .max_y = max_y.ptr,
        .max_z = max_z.ptr,
        .type_mask = tmask.ptr,
        .capacity = cap,
        .dirty_words_len = 2,
    });

    var prng = std.Random.DefaultPrng.init(0x51CE_5A72_2604);
    const rng = prng.random();
    for (0..93) |i| {
        const cx = rng.float(f64) * 32.0 - 16.0;
        const cy = rng.float(f64) * 16.0 + 64.0;
        const cz = rng.float(f64) * 32.0 - 16.0;
        min_x[i] = cx - 0.3;
        max_x[i] = cx + 0.3;
        min_y[i] = cy;
        max_y[i] = cy + 1.8;
        min_z[i] = cz - 0.3;
        max_z[i] = cz + 0.3;
        tmask[i] = @as(u64, 1) << @as(u6, @intCast(i % 5));
        const sec = bp.packSectionPos(@as(i32, @intFromFloat(@floor(cx))) >> 4, @as(i32, @intFromFloat(@floor(cy))) >> 4, @as(i32, @intFromFloat(@floor(cz))) >> 4);
        try world.addEntityToSection(sec, true, @intCast(i));
    }

    var out_avx: [128]u32 = undefined;
    var out_sse: [128]u32 = undefined;
    for (0..64) |q_idx| {
        const qx = rng.float(f64) * 32.0 - 16.0;
        const qy = rng.float(f64) * 16.0 + 64.0;
        const qz = rng.float(f64) * 32.0 - 16.0;
        const r = 1.0 + rng.float(f64) * 12.0;
        const q: abi.Aabb = .{ .min_x = qx - r, .min_y = qy - r, .min_z = qz - r, .max_x = qx + r, .max_y = qy + r, .max_z = qz + r };
        const req: u64 = if (q_idx % 3 == 0) 0 else (@as(u64, 1) << @as(u6, @intCast(q_idx % 5)));

        _ = anvil_spatial_v2_set_simd_override(@intFromEnum(cpu_features.SimdOverride.force_avx2));
        var st_avx: abi.QueryStats = undefined;
        const cnt_avx = try world.queryAabb(q, req, &out_avx, &st_avx);

        _ = anvil_spatial_v2_set_simd_override(@intFromEnum(cpu_features.SimdOverride.force_baseline));
        var st_sse: abi.QueryStats = undefined;
        const cnt_sse = try world.queryAabb(q, req, &out_sse, &st_sse);

        try std.testing.expectEqual(cnt_avx, cnt_sse);
        try std.testing.expectEqualSlices(u32, out_avx[0..cnt_avx], out_sse[0..cnt_sse]);
        try std.testing.expectEqual(st_avx.simd_vectors_evaluated, st_sse.simd_vectors_evaluated);
        try std.testing.expectEqual(st_avx.entities_tested, st_sse.entities_tested);
    }
}
