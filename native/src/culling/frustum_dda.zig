const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const avx2_kernels = @import("avx2_kernels");
const exports = @import("exports.zig");
const cpu_features = @import("../spatial/cpu_features.zig");

const COORD_WORLD_LIMIT: f64 = 6.0e7;
const DDA_TARGET_T_END: f64 = 1.0 - 1.0e-4;
const DDA_MIN_SEGMENT_EPS: f64 = 1.0e-9;
const DDA_AXIS_EPS: f64 = 1.0e-12;
const DDA_EMPTY_SEC_TIE_EPS: f64 = 1.0e-7;
const OCCLUSION_EXPAND_MARGIN: f64 = 0.25;
const MAX_OCCLUSION_BOX_EXTENT: f64 = 8.0;

const VoxelState = enum {
    absent_section,
    transparent_voxel,
    opaque_voxel,
};

const SECTION_CACHE_SLOTS: usize = 16;

const SectionCacheEntry = struct {
    valid: bool = false,
    non_empty: bool = false,
    key: i64 = 0,
    words: ?[*]const u64 = null,
};

const SectionCache = struct {
    entries: [SECTION_CACHE_SLOTS]SectionCacheEntry = [_]SectionCacheEntry{.{}} ** SECTION_CACHE_SLOTS,
};

const RayDdaResult = struct {
    occluded: bool,
    axis: u2 = 3,
    step_sign: i8 = 0,
    hx: i32 = 0,
    hy: i32 = 0,
    hz: i32 = 0,
};

pub inline fn packSectionKey(sx: i32, sy: i32, sz: i32) i64 {
    const ux: u64 = (@as(u64, @bitCast(@as(i64, sx))) & 0x3F_FFFF) << 42;
    const uz: u64 = (@as(u64, @bitCast(@as(i64, sz))) & 0x3F_FFFF) << 20;
    const uy: u64 = (@as(u64, @bitCast(@as(i64, sy))) & 0xF_FFFF);
    return @bitCast(ux | uz | uy);
}

pub inline fn voxelBitIndex(vx: i32, vy: i32, vz: i32) u12 {
    const lx: u12 = @intCast(vx & 15);
    const ly: u12 = @intCast(vy & 15);
    const lz: u12 = @intCast(vz & 15);
    return lx | (lz << 4) | (ly << 8);
}

inline fn prepareRelativeFrustumBox(
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    inflate_margin: f64,
    raw_min_x: f64,
    raw_min_y: f64,
    raw_min_z: f64,
    raw_max_x: f64,
    raw_max_y: f64,
    raw_max_z: f64,
) [6]f32 {
    const raw_has_nan = std.math.isNan(raw_min_x) or std.math.isNan(raw_min_y) or std.math.isNan(raw_min_z) or
        std.math.isNan(raw_max_x) or std.math.isNan(raw_max_y) or std.math.isNan(raw_max_z);
    if (!raw_has_nan and (std.math.isInf(raw_min_x) or std.math.isInf(raw_min_y) or std.math.isInf(raw_min_z) or
        std.math.isInf(raw_max_x) or std.math.isInf(raw_max_y) or std.math.isInf(raw_max_z)))
    {
        const neg_inf32 = -std.math.inf(f32);
        const pos_inf32 = std.math.inf(f32);
        return .{ neg_inf32, neg_inf32, neg_inf32, pos_inf32, pos_inf32, pos_inf32 };
    }

    var ix0 = raw_min_x - inflate_margin;
    var iy0 = raw_min_y - inflate_margin;
    var iz0 = raw_min_z - inflate_margin;
    var ix1 = raw_max_x + inflate_margin;
    var iy1 = raw_max_y + inflate_margin;
    var iz1 = raw_max_z + inflate_margin;

    const has_nan = raw_has_nan or std.math.isNan(ix0) or std.math.isNan(iy0) or std.math.isNan(iz0) or
        std.math.isNan(ix1) or std.math.isNan(iy1) or std.math.isNan(iz1);
    const size_zero = !has_nan and (((ix1 - ix0) + (iy1 - iy0) + (iz1 - iz0)) / 3.0 == 0.0);
    if (has_nan or size_zero) {
        const cx = if (std.math.isFinite(raw_min_x) and std.math.isFinite(raw_max_x))
            0.5 * (raw_min_x + raw_max_x)
        else if (std.math.isFinite(raw_min_x))
            raw_min_x
        else if (std.math.isFinite(raw_max_x))
            raw_max_x
        else
            cam_x;
        const cy = if (std.math.isFinite(raw_min_y) and std.math.isFinite(raw_max_y))
            0.5 * (raw_min_y + raw_max_y)
        else if (std.math.isFinite(raw_min_y))
            raw_min_y
        else if (std.math.isFinite(raw_max_y))
            raw_max_y
        else
            cam_y;
        const cz = if (std.math.isFinite(raw_min_z) and std.math.isFinite(raw_max_z))
            0.5 * (raw_min_z + raw_max_z)
        else if (std.math.isFinite(raw_min_z))
            raw_min_z
        else if (std.math.isFinite(raw_max_z))
            raw_max_z
        else
            cam_z;
        ix0 = cx - 2.0;
        iy0 = cy - 2.0;
        iz0 = cz - 2.0;
        ix1 = cx + 2.0;
        iy1 = cy + 2.0;
        iz1 = cz + 2.0;
    }

    return .{
        @floatCast(ix0 - cam_x),
        @floatCast(iy0 - cam_y),
        @floatCast(iz0 - cam_z),
        @floatCast(ix1 - cam_x),
        @floatCast(iy1 - cam_y),
        @floatCast(iz1 - cam_z),
    };
}

inline fn evaluateScalarFrustum(planes: *const [24]f32, rel: [6]f32) bool {
    if (std.math.isInf(rel[0]) or std.math.isInf(rel[1]) or std.math.isInf(rel[2]) or
        std.math.isInf(rel[3]) or std.math.isInf(rel[4]) or std.math.isInf(rel[5]))
    {
        return true;
    }
    for (0..6) |p| {
        const nx = planes[p * 4 + 0];
        const ny = planes[p * 4 + 1];
        const nz = planes[p * 4 + 2];
        const nw = planes[p * 4 + 3];
        const px = if (nx < 0.0) rel[0] else rel[3];
        const py = if (ny < 0.0) rel[1] else rel[4];
        const pz = if (nz < 0.0) rel[2] else rel[5];
        const dot: f32 = ((nx * px) + (ny * py)) + (nz * pz);
        if (!(dot >= -nw)) {
            return false;
        }
    }
    return true;
}

fn findSectionWords(
    sorted_sections: [*]const exports.OpaqueSectionEntry,
    section_count: u32,
    key: i64,
) ?[*]const u64 {
    var lo: usize = 0;
    var hi: usize = section_count;
    while (lo < hi) {
        const mid = lo + ((hi - lo) >> 1);
        const mid_key = sorted_sections[mid].section_key;
        if (mid_key < key) {
            lo = mid + 1;
        } else if (mid_key > key) {
            hi = mid;
        } else {
            return sorted_sections[mid].opaque_words_64;
        }
    }
    return null;
}

inline fn hasAnyOpaqueWord(words: [*]const u64) bool {
    var acc: u64 = 0;
    for (0..64) |wi| {
        acc |= words[wi];
    }
    return acc != 0;
}

inline fn lookupSectionEntry(
    sorted_sections: [*]const exports.OpaqueSectionEntry,
    section_count: u32,
    cache: *SectionCache,
    sx: i32,
    sy: i32,
    sz: i32,
) SectionCacheEntry {
    const key = packSectionKey(sx, sy, sz);
    const ukey: u64 = @bitCast(key);
    const slot: usize = @intCast(((ukey >> 42) ^ ((ukey >> 20) *% 5) ^ (ukey *% 11)) & (SECTION_CACHE_SLOTS - 1));
    const entry = &cache.entries[slot];
    if (entry.valid and entry.key == key) {
        return entry.*;
    }
    const words = findSectionWords(sorted_sections, section_count, key);
    const non_empty = if (words) |w| hasAnyOpaqueWord(w) else false;
    const filled = SectionCacheEntry{
        .valid = true,
        .non_empty = non_empty,
        .key = key,
        .words = words,
    };
    entry.* = filled;
    return filled;
}

inline fn lookupVoxel(
    sorted_sections: [*]const exports.OpaqueSectionEntry,
    section_count: u32,
    cache: *SectionCache,
    vx: i32,
    vy: i32,
    vz: i32,
) VoxelState {
    const sec = lookupSectionEntry(sorted_sections, section_count, cache, vx >> 4, vy >> 4, vz >> 4);
    const w = sec.words orelse return .absent_section;
    if (!sec.non_empty) {
        return .transparent_voxel;
    }
    const bit = voxelBitIndex(vx, vy, vz);
    const word_idx: usize = @intCast(bit >> 6);
    const shift: u6 = @intCast(bit & 63);
    return if (((w[word_idx] >> shift) & 1) != 0) .opaque_voxel else .transparent_voxel;
}

fn traceRayOccludedDda(
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    cam_vx: i32,
    cam_vy: i32,
    cam_vz: i32,
    tx: f64,
    ty: f64,
    tz: f64,
    max_steps: u32,
    exclude_target: bool,
    ex_min_x: i32,
    ex_min_y: i32,
    ex_min_z: i32,
    ex_max_x: i32,
    ex_max_y: i32,
    ex_max_z: i32,
    sorted_sections: [*]const exports.OpaqueSectionEntry,
    section_count: u32,
    cache: *SectionCache,
) RayDdaResult {
    const dx = tx - cam_x;
    const dy = ty - cam_y;
    const dz = tz - cam_z;

    var vx = cam_vx;
    var vy = cam_vy;
    var vz = cam_vz;

    var step_x: i32 = 0;
    var t_max_x: f64 = std.math.inf(f64);
    var t_delta_x: f64 = std.math.inf(f64);
    if (dx >= DDA_AXIS_EPS) {
        step_x = 1;
        t_delta_x = 1.0 / dx;
        t_max_x = (@as(f64, @floatFromInt(vx + 1)) - cam_x) * t_delta_x;
    } else if (dx <= -DDA_AXIS_EPS) {
        step_x = -1;
        t_delta_x = -1.0 / dx;
        t_max_x = (cam_x - @as(f64, @floatFromInt(vx))) * t_delta_x;
    }

    var step_y: i32 = 0;
    var t_max_y: f64 = std.math.inf(f64);
    var t_delta_y: f64 = std.math.inf(f64);
    if (dy >= DDA_AXIS_EPS) {
        step_y = 1;
        t_delta_y = 1.0 / dy;
        t_max_y = (@as(f64, @floatFromInt(vy + 1)) - cam_y) * t_delta_y;
    } else if (dy <= -DDA_AXIS_EPS) {
        step_y = -1;
        t_delta_y = -1.0 / dy;
        t_max_y = (cam_y - @as(f64, @floatFromInt(vy))) * t_delta_y;
    }

    var step_z: i32 = 0;
    var t_max_z: f64 = std.math.inf(f64);
    var t_delta_z: f64 = std.math.inf(f64);
    if (dz >= DDA_AXIS_EPS) {
        step_z = 1;
        t_delta_z = 1.0 / dz;
        t_max_z = (@as(f64, @floatFromInt(vz + 1)) - cam_z) * t_delta_z;
    } else if (dz <= -DDA_AXIS_EPS) {
        step_z = -1;
        t_delta_z = -1.0 / dz;
        t_max_z = (cam_z - @as(f64, @floatFromInt(vz))) * t_delta_z;
    }

    var cur_sx: i32 = std.math.minInt(i32);
    var cur_sy: i32 = 0;
    var cur_sz: i32 = 0;
    var cur_words: ?[*]const u64 = null;
    var cur_non_empty: bool = false;
    var last_axis: u2 = 3;

    var t_curr: f64 = 0.0;
    var steps: u32 = 0;
    while (steps < max_steps) : (steps += 1) {
        if (t_curr >= DDA_TARGET_T_END) {
            return .{ .occluded = false };
        }

        const sx = vx >> 4;
        const sy = vy >> 4;
        const sz = vz >> 4;
        if (sx != cur_sx or sy != cur_sy or sz != cur_sz) {
            const sec = lookupSectionEntry(sorted_sections, section_count, cache, sx, sy, sz);
            if (sec.words == null) {
                return .{ .occluded = false };
            }
            cur_sx = sx;
            cur_sy = sy;
            cur_sz = sz;
            cur_words = sec.words;
            cur_non_empty = sec.non_empty;
        }

        if (!cur_non_empty) {
            const t_exit_x: f64 = if (step_x > 0)
                t_max_x + @as(f64, @floatFromInt(((cur_sx + 1) << 4) - 1 - vx)) * t_delta_x
            else if (step_x < 0)
                t_max_x + @as(f64, @floatFromInt(vx - (cur_sx << 4))) * t_delta_x
            else
                std.math.inf(f64);

            const t_exit_y: f64 = if (step_y > 0)
                t_max_y + @as(f64, @floatFromInt(((cur_sy + 1) << 4) - 1 - vy)) * t_delta_y
            else if (step_y < 0)
                t_max_y + @as(f64, @floatFromInt(vy - (cur_sy << 4))) * t_delta_y
            else
                std.math.inf(f64);

            const t_exit_z: f64 = if (step_z > 0)
                t_max_z + @as(f64, @floatFromInt(((cur_sz + 1) << 4) - 1 - vz)) * t_delta_z
            else if (step_z < 0)
                t_max_z + @as(f64, @floatFromInt(vz - (cur_sz << 4))) * t_delta_z
            else
                std.math.inf(f64);

            const t_sec_exit = @min(t_exit_x, @min(t_exit_y, t_exit_z));
            if (t_sec_exit >= DDA_TARGET_T_END) {
                return .{ .occluded = false };
            }

            if (t_exit_z < t_exit_x - DDA_EMPTY_SEC_TIE_EPS and t_exit_z < t_exit_y - DDA_EMPTY_SEC_TIE_EPS) {
                const vz_next: i32 = if (step_z > 0) ((cur_sz + 1) << 4) else ((cur_sz << 4) - 1);
                const vx_next: i32 = if (step_x == 0)
                    vx
                else
                    std.math.clamp(@as(i32, @intFromFloat(@floor(cam_x + dx * t_sec_exit))), cur_sx << 4, (cur_sx << 4) + 15);
                const vy_next: i32 = if (step_y == 0)
                    vy
                else
                    std.math.clamp(@as(i32, @intFromFloat(@floor(cam_y + dy * t_sec_exit))), cur_sy << 4, (cur_sy << 4) + 15);
                const skipped: u32 = @intCast(@abs(vx_next - vx) + @abs(vy_next - vy) + @abs(vz_next - vz));
                if (skipped > 1 and steps + skipped < max_steps) {
                    steps += (skipped - 1);
                    vx = vx_next;
                    vy = vy_next;
                    vz = vz_next;
                    t_curr = t_sec_exit;
                    last_axis = 2;
                    t_max_z = t_exit_z + t_delta_z;
                    if (step_x > 0) {
                        t_max_x = (@as(f64, @floatFromInt(vx + 1)) - cam_x) * t_delta_x;
                    } else if (step_x < 0) {
                        t_max_x = (cam_x - @as(f64, @floatFromInt(vx))) * t_delta_x;
                    }
                    if (step_y > 0) {
                        t_max_y = (@as(f64, @floatFromInt(vy + 1)) - cam_y) * t_delta_y;
                    } else if (step_y < 0) {
                        t_max_y = (cam_y - @as(f64, @floatFromInt(vy))) * t_delta_y;
                    }
                    continue;
                }
            } else if (t_exit_x < t_exit_y - DDA_EMPTY_SEC_TIE_EPS and t_exit_x < t_exit_z - DDA_EMPTY_SEC_TIE_EPS) {
                const vx_next: i32 = if (step_x > 0) ((cur_sx + 1) << 4) else ((cur_sx << 4) - 1);
                const vy_next: i32 = if (step_y == 0)
                    vy
                else
                    std.math.clamp(@as(i32, @intFromFloat(@floor(cam_y + dy * t_sec_exit))), cur_sy << 4, (cur_sy << 4) + 15);
                const vz_next: i32 = if (step_z == 0)
                    vz
                else
                    std.math.clamp(@as(i32, @intFromFloat(@floor(cam_z + dz * t_sec_exit))), cur_sz << 4, (cur_sz << 4) + 15);
                const skipped: u32 = @intCast(@abs(vx_next - vx) + @abs(vy_next - vy) + @abs(vz_next - vz));
                if (skipped > 1 and steps + skipped < max_steps) {
                    steps += (skipped - 1);
                    vx = vx_next;
                    vy = vy_next;
                    vz = vz_next;
                    t_curr = t_sec_exit;
                    last_axis = 0;
                    t_max_x = t_exit_x + t_delta_x;
                    if (step_y > 0) {
                        t_max_y = (@as(f64, @floatFromInt(vy + 1)) - cam_y) * t_delta_y;
                    } else if (step_y < 0) {
                        t_max_y = (cam_y - @as(f64, @floatFromInt(vy))) * t_delta_y;
                    }
                    if (step_z > 0) {
                        t_max_z = (@as(f64, @floatFromInt(vz + 1)) - cam_z) * t_delta_z;
                    } else if (step_z < 0) {
                        t_max_z = (cam_z - @as(f64, @floatFromInt(vz))) * t_delta_z;
                    }
                    continue;
                }
            } else if (t_exit_y < t_exit_x - DDA_EMPTY_SEC_TIE_EPS and t_exit_y < t_exit_z - DDA_EMPTY_SEC_TIE_EPS) {
                const vy_next: i32 = if (step_y > 0) ((cur_sy + 1) << 4) else ((cur_sy << 4) - 1);
                const vx_next: i32 = if (step_x == 0)
                    vx
                else
                    std.math.clamp(@as(i32, @intFromFloat(@floor(cam_x + dx * t_sec_exit))), cur_sx << 4, (cur_sx << 4) + 15);
                const vz_next: i32 = if (step_z == 0)
                    vz
                else
                    std.math.clamp(@as(i32, @intFromFloat(@floor(cam_z + dz * t_sec_exit))), cur_sz << 4, (cur_sz << 4) + 15);
                const skipped: u32 = @intCast(@abs(vx_next - vx) + @abs(vy_next - vy) + @abs(vz_next - vz));
                if (skipped > 1 and steps + skipped < max_steps) {
                    steps += (skipped - 1);
                    vx = vx_next;
                    vy = vy_next;
                    vz = vz_next;
                    t_curr = t_sec_exit;
                    last_axis = 1;
                    t_max_y = t_exit_y + t_delta_y;
                    if (step_x > 0) {
                        t_max_x = (@as(f64, @floatFromInt(vx + 1)) - cam_x) * t_delta_x;
                    } else if (step_x < 0) {
                        t_max_x = (cam_x - @as(f64, @floatFromInt(vx))) * t_delta_x;
                    }
                    if (step_z > 0) {
                        t_max_z = (@as(f64, @floatFromInt(vz + 1)) - cam_z) * t_delta_z;
                    } else if (step_z < 0) {
                        t_max_z = (cam_z - @as(f64, @floatFromInt(vz))) * t_delta_z;
                    }
                    continue;
                }
            }
        } else {
            const t_next_probe = @min(t_max_x, @min(t_max_y, t_max_z));
            if (t_next_probe > t_curr + DDA_MIN_SEGMENT_EPS) {
                const is_excluded = exclude_target and
                    vx >= ex_min_x and vx < ex_max_x and
                    vy >= ex_min_y and vy < ex_max_y and
                    vz >= ex_min_z and vz < ex_max_z;
                if (!is_excluded) {
                    const bit = voxelBitIndex(vx, vy, vz);
                    const word_idx: usize = @intCast(bit >> 6);
                    const shift: u6 = @intCast(bit & 63);
                    if (((cur_words.?[word_idx] >> shift) & 1) != 0) {
                        const sign: i8 = switch (last_axis) {
                            0 => @intCast(step_x),
                            1 => @intCast(step_y),
                            2 => @intCast(step_z),
                            3 => 0,
                        };
                        return .{
                            .occluded = true,
                            .axis = last_axis,
                            .step_sign = sign,
                            .hx = vx,
                            .hy = vy,
                            .hz = vz,
                        };
                    }
                }
            }
        }

        const t_next = @min(t_max_x, @min(t_max_y, t_max_z));
        if (t_next >= DDA_TARGET_T_END) {
            return .{ .occluded = false };
        }
        if (t_max_x < t_max_y) {
            if (t_max_x < t_max_z) {
                t_curr = t_max_x;
                t_max_x += t_delta_x;
                vx +%= step_x;
                last_axis = 0;
            } else {
                t_curr = t_max_z;
                t_max_z += t_delta_z;
                vz +%= step_z;
                last_axis = 2;
            }
        } else {
            if (t_max_y < t_max_z) {
                t_curr = t_max_y;
                t_max_y += t_delta_y;
                vy +%= step_y;
                last_axis = 1;
            } else {
                t_curr = t_max_z;
                t_max_z += t_delta_z;
                vz +%= step_z;
                last_axis = 2;
            }
        }
    }
    return .{ .occluded = false };
}

inline fn isRayOccludedDda(
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    cam_vx: i32,
    cam_vy: i32,
    cam_vz: i32,
    tx: f64,
    ty: f64,
    tz: f64,
    max_steps: u32,
    exclude_target: bool,
    ex_min_x: i32,
    ex_min_y: i32,
    ex_min_z: i32,
    ex_max_x: i32,
    ex_max_y: i32,
    ex_max_z: i32,
    sorted_sections: [*]const exports.OpaqueSectionEntry,
    section_count: u32,
    cache: *SectionCache,
) bool {
    return traceRayOccludedDda(
        cam_x,
        cam_y,
        cam_z,
        cam_vx,
        cam_vy,
        cam_vz,
        tx,
        ty,
        tz,
        max_steps,
        exclude_target,
        ex_min_x,
        ex_min_y,
        ex_min_z,
        ex_max_x,
        ex_max_y,
        ex_max_z,
        sorted_sections,
        section_count,
        cache,
    ).occluded;
}

inline fn verifySectionBoxAllLoaded(
    secs: [*]const exports.OpaqueSectionEntry,
    section_count: u32,
    cache: *SectionCache,
    min_sx: i32,
    max_sx: i32,
    min_sy: i32,
    max_sy: i32,
    min_sz: i32,
    max_sz: i32,
) bool {
    const dx_count: i64 = @as(i64, max_sx) - @as(i64, min_sx) + 1;
    const dy_count: i64 = @as(i64, max_sy) - @as(i64, min_sy) + 1;
    const dz_count: i64 = @as(i64, max_sz) - @as(i64, min_sz) + 1;
    if (dx_count <= 0 or dy_count <= 0 or dz_count <= 0 or (dx_count * dy_count * dz_count) > 27) {
        return false;
    }
    var sx = min_sx;
    while (sx <= max_sx) : (sx += 1) {
        var sy = min_sy;
        while (sy <= max_sy) : (sy += 1) {
            var sz = min_sz;
            while (sz <= max_sz) : (sz += 1) {
                if (lookupSectionEntry(secs, section_count, cache, sx, sy, sz).words == null) {
                    return false;
                }
            }
        }
    }
    return true;
}

pub fn cullAabbsFrustumOcclusion(
    params: ?*const exports.CullParams,
    min_x: ?[*]const f64,
    min_y: ?[*]const f64,
    min_z: ?[*]const f64,
    max_x: ?[*]const f64,
    max_y: ?[*]const f64,
    max_z: ?[*]const f64,
    count: u32,
    sorted_sections: ?[*]const exports.OpaqueSectionEntry,
    section_count: u32,
    out_visible_flags: ?[*]u8,
    out_stats: ?*exports.CullStats,
) i32 {
    const p = params orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (count > 0 and (min_x == null or min_y == null or min_z == null or max_x == null or max_y == null or max_z == null or out_visible_flags == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (section_count > 0 and sorted_sections == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    const fault = exports.CullingFaultMode.fromRaw(p.fault_mode) orelse return @intFromEnum(abi.ErrorCode.invalid_arg);

    if (!std.math.isFinite(p.cam_x) or !std.math.isFinite(p.cam_y) or !std.math.isFinite(p.cam_z) or
        !std.math.isFinite(p.inflate_margin) or p.inflate_margin < 0.0 or
        !std.math.isFinite(p.min_occlusion_dist_sq))
    {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }

    var planes: [24]f32 = undefined;
    var any_nonzero_normal = false;
    for (0..6) |pi| {
        const nx: f32 = @bitCast(p.planes_f32_bits[pi * 4 + 0]);
        const ny: f32 = @bitCast(p.planes_f32_bits[pi * 4 + 1]);
        const nz: f32 = @bitCast(p.planes_f32_bits[pi * 4 + 2]);
        const nw: f32 = @bitCast(p.planes_f32_bits[pi * 4 + 3]);
        if (!std.math.isFinite(nx) or !std.math.isFinite(ny) or !std.math.isFinite(nz) or !std.math.isFinite(nw)) {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
        if (nx != 0.0 or ny != 0.0 or nz != 0.0) {
            any_nonzero_normal = true;
        }
        planes[pi * 4 + 0] = nx;
        planes[pi * 4 + 1] = ny;
        planes[pi * 4 + 2] = nz;
        planes[pi * 4 + 3] = nw;
    }
    if (!any_nonzero_normal) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }

    var stats: exports.CullStats = std.mem.zeroes(exports.CullStats);
    if (count == 0) {
        if (out_stats) |st| st.* = stats;
        return @intFromEnum(abi.ErrorCode.ok);
    }

    const mx0 = min_x.?;
    const my0 = min_y.?;
    const mz0 = min_z.?;
    const mx1 = max_x.?;
    const my1 = max_y.?;
    const mz1 = max_y_or_z_fix: {
        break :max_y_or_z_fix max_z.?;
    };
    const out_flags = out_visible_flags.?;

    stats.candidates_tested = count;

    const use_avx2 = (builtin.cpu.arch == .x86_64) and
        avx2_kernels.compiledWithAvx2Target() and
        (cpu_features.activeSimdLevel() == .avx2);

    const total: usize = count;
    if (use_avx2) {
        var b_min_x: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var b_min_y: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var b_min_z: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var b_max_x: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var b_max_y: [8]f32 align(32) = [_]f32{0.0} ** 8;
        var b_max_z: [8]f32 align(32) = [_]f32{0.0} ** 8;

        var base: usize = 0;
        while (base < total) : (base += 8) {
            const rem = @min(@as(usize, 8), total - base);
            for (0..rem) |lane| {
                const idx = base + lane;
                const rel = prepareRelativeFrustumBox(
                    p.cam_x,
                    p.cam_y,
                    p.cam_z,
                    p.inflate_margin,
                    mx0[idx],
                    my0[idx],
                    mz0[idx],
                    mx1[idx],
                    my1[idx],
                    mz1[idx],
                );
                b_min_x[lane] = rel[0];
                b_min_y[lane] = rel[1];
                b_min_z[lane] = rel[2];
                b_max_x[lane] = rel[3];
                b_max_y[lane] = rel[4];
                b_max_z[lane] = rel[5];
            }
            for (rem..8) |lane| {
                b_min_x[lane] = 0.0;
                b_min_y[lane] = 0.0;
                b_min_z[lane] = 0.0;
                b_max_x[lane] = 0.0;
                b_max_y[lane] = 0.0;
                b_max_z[lane] = 0.0;
            }

            const mask = avx2_kernels.culling.evaluateFrustum8Avx2(
                &planes,
                &b_min_x,
                &b_min_y,
                &b_min_z,
                &b_max_x,
                &b_max_y,
                &b_max_z,
            );
            stats.simd_vectors_evaluated += 1;

            for (0..rem) |lane| {
                var vis: u8 = @intCast((mask >> @intCast(lane)) & 1);
                if (fault == .invert_frustum) {
                    vis ^= 1;
                }
                if (vis != 0) {
                    stats.frustum_passed += 1;
                }
                if (fault == .force_occluded) {
                    if (vis != 0) {
                        stats.occlusion_culled += 1;
                    }
                    out_flags[base + lane] = 0;
                } else {
                    out_flags[base + lane] = vis;
                }
            }
        }
    } else {
        for (0..total) |idx| {
            const rel = prepareRelativeFrustumBox(
                p.cam_x,
                p.cam_y,
                p.cam_z,
                p.inflate_margin,
                mx0[idx],
                my0[idx],
                mz0[idx],
                mx1[idx],
                my1[idx],
                mz1[idx],
            );
            var vis: u8 = if (evaluateScalarFrustum(&planes, rel)) 1 else 0;
            if (fault == .invert_frustum) {
                vis ^= 1;
            }
            if (vis != 0) {
                stats.frustum_passed += 1;
            }
            if (fault == .force_occluded) {
                if (vis != 0) {
                    stats.occlusion_culled += 1;
                }
                out_flags[idx] = 0;
            } else {
                out_flags[idx] = vis;
            }
        }
    }

    const occlusion_enabled = fault != .force_occluded and
        (p.flags & exports.ANVIL_CULL_FLAG_ENABLE_OCCLUSION) != 0 and
        section_count > 0 and
        p.max_dda_steps > 0 and
        stats.frustum_passed > 0 and
        @abs(p.cam_x) < COORD_WORLD_LIMIT and
        @abs(p.cam_y) < COORD_WORLD_LIMIT and
        @abs(p.cam_z) < COORD_WORLD_LIMIT;

    if (occlusion_enabled) {
        const secs = sorted_sections.?;
        var cache: SectionCache = .{};
        const cam_vx: i32 = @intFromFloat(@floor(p.cam_x));
        const cam_vy: i32 = @intFromFloat(@floor(p.cam_y));
        const cam_vz: i32 = @intFromFloat(@floor(p.cam_z));
        const cam_sx = cam_vx >> 4;
        const cam_sy = cam_vy >> 4;
        const cam_sz = cam_vz >> 4;
        const cam_ox: f32 = @floatCast(p.cam_x - @as(f64, @floatFromInt(cam_vx)));
        const cam_oy: f32 = @floatCast(p.cam_y - @as(f64, @floatFromInt(cam_vy)));
        const cam_oz: f32 = @floatCast(p.cam_z - @as(f64, @floatFromInt(cam_vz)));

        if (lookupVoxel(secs, section_count, &cache, cam_vx, cam_vy, cam_vz) == .transparent_voxel) {
            const exclude_target = (p.flags & exports.ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL) != 0;
            const min_dist_sq = @max(0.0, p.min_occlusion_dist_sq);

            var ray_du: [8]f32 align(32) = undefined;
            var ray_dv: [8]f32 align(32) = undefined;
            var ray_dw: [8]f32 align(32) = undefined;
            var rel_u: [8]i32 align(32) = undefined;
            var rel_v: [8]i32 align(32) = undefined;

            for (0..total) |idx| {
                if (out_flags[idx] == 0) {
                    continue;
                }
                const x0 = mx0[idx];
                const y0 = my0[idx];
                const z0 = mz0[idx];
                const x1 = mx1[idx];
                const y1 = my1[idx];
                const z1 = mz1[idx];

                if (!std.math.isFinite(x0) or !std.math.isFinite(y0) or !std.math.isFinite(z0) or
                    !std.math.isFinite(x1) or !std.math.isFinite(y1) or !std.math.isFinite(z1) or
                    x1 < x0 or y1 < y0 or z1 < z0 or
                    @abs(x0) >= COORD_WORLD_LIMIT or @abs(y0) >= COORD_WORLD_LIMIT or @abs(z0) >= COORD_WORLD_LIMIT or
                    @abs(x1) >= COORD_WORLD_LIMIT or @abs(y1) >= COORD_WORLD_LIMIT or @abs(z1) >= COORD_WORLD_LIMIT)
                {
                    continue;
                }

                if ((x1 - x0) > MAX_OCCLUSION_BOX_EXTENT or
                    (y1 - y0) > MAX_OCCLUSION_BOX_EXTENT or
                    (z1 - z0) > MAX_OCCLUSION_BOX_EXTENT)
                {
                    continue;
                }

                const dx = if (p.cam_x < x0) x0 - p.cam_x else if (p.cam_x > x1) p.cam_x - x1 else 0.0;
                const dy = if (p.cam_y < y0) y0 - p.cam_y else if (p.cam_y > y1) p.cam_y - y1 else 0.0;
                const dz = if (p.cam_z < z0) z0 - p.cam_z else if (p.cam_z > z1) p.cam_z - z1 else 0.0;
                if ((dx * dx + dy * dy + dz * dz) <= min_dist_sq) {
                    continue;
                }

                var ex_min_x: i32 = 0;
                var ex_min_y: i32 = 0;
                var ex_min_z: i32 = 0;
                var ex_max_x: i32 = 0;
                var ex_max_y: i32 = 0;
                var ex_max_z: i32 = 0;
                if (exclude_target) {
                    ex_min_x = @intFromFloat(@floor(x0));
                    ex_min_y = @intFromFloat(@floor(y0));
                    ex_min_z = @intFromFloat(@floor(z0));
                    ex_max_x = @max(ex_min_x + 1, @as(i32, @intFromFloat(@ceil(x1))));
                    ex_max_y = @max(ex_min_y + 1, @as(i32, @intFromFloat(@ceil(y1))));
                    ex_max_z = @max(ex_min_z + 1, @as(i32, @intFromFloat(@ceil(z1))));
                }

                const ecx = 0.5 * (x0 + x1);
                const ecy = 0.5 * (y0 + y1);
                const ecz = 0.5 * (z0 + z1);

                stats.dda_rays_cast += 1;
                const hit0 = traceRayOccludedDda(
                    p.cam_x,
                    p.cam_y,
                    p.cam_z,
                    cam_vx,
                    cam_vy,
                    cam_vz,
                    ecx,
                    ecy,
                    ecz,
                    p.max_dda_steps,
                    exclude_target,
                    ex_min_x,
                    ex_min_y,
                    ex_min_z,
                    ex_max_x,
                    ex_max_y,
                    ex_max_z,
                    secs,
                    section_count,
                    &cache,
                );
                if (!hit0.occluded) {
                    continue;
                }

                const ex0 = x0 - OCCLUSION_EXPAND_MARGIN;
                const ey0 = y0 - OCCLUSION_EXPAND_MARGIN;
                const ez0 = z0 - OCCLUSION_EXPAND_MARGIN;
                const ex1 = x1 + OCCLUSION_EXPAND_MARGIN;
                const ey1 = y1 + OCCLUSION_EXPAND_MARGIN;
                const ez1 = z1 + OCCLUSION_EXPAND_MARGIN;

                const corners = [8][3]f64{
                    .{ ex0, ey0, ez0 },
                    .{ ex1, ey0, ez0 },
                    .{ ex0, ey1, ez0 },
                    .{ ex1, ey1, ez0 },
                    .{ ex0, ey0, ez1 },
                    .{ ex1, ey0, ez1 },
                    .{ ex0, ey1, ez1 },
                    .{ ex1, ey1, ez1 },
                };

                var proven_mask: u8 = 0;
                if (use_avx2 and hit0.axis < 3 and hit0.step_sign != 0) {
                    const box_s0x: i32 = (@as(i32, @intFromFloat(@floor(ex0)))) >> 4;
                    const box_s1x: i32 = (@as(i32, @intFromFloat(@floor(ex1)))) >> 4;
                    const box_s0y: i32 = (@as(i32, @intFromFloat(@floor(ey0)))) >> 4;
                    const box_s1y: i32 = (@as(i32, @intFromFloat(@floor(ey1)))) >> 4;
                    const box_s0z: i32 = (@as(i32, @intFromFloat(@floor(ez0)))) >> 4;
                    const box_s1z: i32 = (@as(i32, @intFromFloat(@floor(ez1)))) >> 4;

                    const min_sx = @min(cam_sx, @min(box_s0x, box_s1x));
                    const max_sx = @max(cam_sx, @max(box_s0x, box_s1x));
                    const min_sy = @min(cam_sy, @min(box_s0y, box_s1y));
                    const max_sy = @max(cam_sy, @max(box_s0y, box_s1y));
                    const min_sz = @min(cam_sz, @min(box_s0z, box_s1z));
                    const max_sz = @max(cam_sz, @max(box_s0z, box_s1z));

                    if (verifySectionBoxAllLoaded(secs, section_count, &cache, min_sx, max_sx, min_sy, max_sy, min_sz, max_sz)) {
                        const pos_dir = hit0.step_sign > 0;
                        var orig_u: f32 = 0.0;
                        var orig_v: f32 = 0.0;
                        var orig_w: f32 = 0.0;
                        var hw: i32 = 0;
                        var cam_vu: i32 = 0;
                        var cam_vv: i32 = 0;
                        var cam_vw: i32 = 0;

                        if (hit0.axis == 2) {
                            orig_u = cam_ox;
                            orig_v = cam_oy;
                            orig_w = cam_oz;
                            hw = hit0.hz;
                            cam_vu = cam_vx;
                            cam_vv = cam_vy;
                            cam_vw = cam_vz;
                            for (0..8) |k| {
                                ray_du[k] = @floatCast(corners[k][0] - p.cam_x);
                                ray_dv[k] = @floatCast(corners[k][1] - p.cam_y);
                                ray_dw[k] = @floatCast(corners[k][2] - p.cam_z);
                            }
                        } else if (hit0.axis == 0) {
                            orig_u = cam_oy;
                            orig_v = cam_oz;
                            orig_w = cam_ox;
                            hw = hit0.hx;
                            cam_vu = cam_vy;
                            cam_vv = cam_vz;
                            cam_vw = cam_vx;
                            for (0..8) |k| {
                                ray_du[k] = @floatCast(corners[k][1] - p.cam_y);
                                ray_dv[k] = @floatCast(corners[k][2] - p.cam_z);
                                ray_dw[k] = @floatCast(corners[k][0] - p.cam_x);
                            }
                        } else {
                            orig_u = cam_ox;
                            orig_v = cam_oz;
                            orig_w = cam_oy;
                            hw = hit0.hy;
                            cam_vu = cam_vx;
                            cam_vv = cam_vz;
                            cam_vw = cam_vy;
                            for (0..8) |k| {
                                ray_du[k] = @floatCast(corners[k][0] - p.cam_x);
                                ray_dv[k] = @floatCast(corners[k][2] - p.cam_z);
                                ray_dw[k] = @floatCast(corners[k][1] - p.cam_y);
                            }
                        }

                        const w_near: f32 = if (pos_dir)
                            @floatFromInt(hw - cam_vw)
                        else
                            @floatFromInt(hw + 1 - cam_vw);
                        const w_far: f32 = if (pos_dir) (w_near + 1.0) else (w_near - 1.0);

                        const slab_mask = avx2_kernels.culling.evaluateRayPlaneSlab8Avx2(
                            orig_u,
                            orig_v,
                            orig_w,
                            w_near,
                            w_far,
                            pos_dir,
                            &ray_du,
                            &ray_dv,
                            &ray_dw,
                            &rel_u,
                            &rel_v,
                        );
                        stats.simd_vectors_evaluated += 1;

                        for (0..8) |k| {
                            const bit_k: u8 = @as(u8, 1) << @intCast(k);
                            if ((slab_mask & bit_k) == 0) {
                                continue;
                            }
                            var vx: i32 = 0;
                            var vy: i32 = 0;
                            var vz: i32 = 0;
                            if (hit0.axis == 2) {
                                vx = cam_vu + rel_u[k];
                                vy = cam_vv + rel_v[k];
                                vz = hw;
                            } else if (hit0.axis == 0) {
                                vx = hw;
                                vy = cam_vu + rel_u[k];
                                vz = cam_vv + rel_v[k];
                            } else {
                                vx = cam_vu + rel_u[k];
                                vy = hw;
                                vz = cam_vv + rel_v[k];
                            }

                            const sx = vx >> 4;
                            const sy = vy >> 4;
                            const sz = vz >> 4;
                            if (sx < min_sx or sx > max_sx or sy < min_sy or sy > max_sy or sz < min_sz or sz > max_sz) {
                                continue;
                            }
                            const manhattan: u32 = @intCast(@abs(vx - cam_vx) + @abs(vy - cam_vy) + @abs(vz - cam_vz));
                            if (manhattan + 4 >= p.max_dda_steps) {
                                continue;
                            }
                            if (exclude_target and
                                vx >= ex_min_x and vx < ex_max_x and
                                vy >= ex_min_y and vy < ex_max_y and
                                vz >= ex_min_z and vz < ex_max_z)
                            {
                                continue;
                            }
                            if (lookupVoxel(secs, section_count, &cache, vx, vy, vz) == .opaque_voxel) {
                                proven_mask |= bit_k;
                            }
                        }
                    }
                }

                var all_occluded = true;
                for (0..8) |k| {
                    stats.dda_rays_cast += 1;
                    const bit_k: u8 = @as(u8, 1) << @intCast(k);
                    if ((proven_mask & bit_k) != 0) {
                        continue;
                    }
                    const tgt = corners[k];
                    if (!isRayOccludedDda(
                        p.cam_x,
                        p.cam_y,
                        p.cam_z,
                        cam_vx,
                        cam_vy,
                        cam_vz,
                        tgt[0],
                        tgt[1],
                        tgt[2],
                        p.max_dda_steps,
                        exclude_target,
                        ex_min_x,
                        ex_min_y,
                        ex_min_z,
                        ex_max_x,
                        ex_max_y,
                        ex_max_z,
                        secs,
                        section_count,
                        &cache,
                    )) {
                        all_occluded = false;
                        break;
                    }
                }
                if (all_occluded) {
                    out_flags[idx] = 0;
                    stats.occlusion_culled += 1;
                }
            }
        }
    }

    if (out_stats) |st| {
        st.* = stats;
    }
    return @intFromEnum(abi.ErrorCode.ok);
}

fn setOpaqueVoxel(words: *[64]u64, vx: i32, vy: i32, vz: i32) void {
    const bit = voxelBitIndex(vx, vy, vz);
    const word_idx: usize = @intCast(bit >> 6);
    const shift: u6 = @intCast(bit & 63);
    words[word_idx] |= (@as(u64, 1) << shift);
}

fn testFrustumPlanesPlusZ() [24]u32 {
    const raw_planes = [6][4]f32{
        .{ 0.70710677, 0.0, 0.70710677, 0.0 },
        .{ -0.70710677, 0.0, 0.70710677, 0.0 },
        .{ 0.0, 0.70710677, 0.70710677, 0.0 },
        .{ 0.0, -0.70710677, 0.70710677, 0.0 },
        .{ 0.0, 0.0, 1.0, -0.05 },
        .{ 0.0, 0.0, -1.0, 128.0 },
    };
    var bits: [24]u32 = undefined;
    for (0..6) |p| {
        for (0..4) |c| {
            bits[p * 4 + c] = @bitCast(raw_planes[p][c]);
        }
    }
    return bits;
}

fn referenceScalarFrustum(
    planes_bits: [24]u32,
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    inflate_margin: f64,
    raw_min_x: f64,
    raw_min_y: f64,
    raw_min_z: f64,
    raw_max_x: f64,
    raw_max_y: f64,
    raw_max_z: f64,
) bool {
    const rel = prepareRelativeFrustumBox(
        cam_x,
        cam_y,
        cam_z,
        inflate_margin,
        raw_min_x,
        raw_min_y,
        raw_min_z,
        raw_max_x,
        raw_max_y,
        raw_max_z,
    );
    var planes: [24]f32 = undefined;
    for (0..24) |i| {
        planes[i] = @bitCast(planes_bits[i]);
    }
    return evaluateScalarFrustum(&planes, rel);
}

test "culling abi guards, invalid fault mode, and degenerate frustum fallback" {
    var c: [1]f64 = .{1.0};
    var vis: [1]u8 = .{0};
    var params: exports.CullParams = std.mem.zeroes(exports.CullParams);

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        exports.anvil_cull_aabbs_frustum_occlusion(null, &c, &c, &c, &c, &c, &c, 1, null, 0, &vis, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        exports.anvil_cull_aabbs_frustum_occlusion(&params, &c, &c, &c, &c, &c, &c, 1, null, 0, &vis, null),
    );

    params.planes_f32_bits = testFrustumPlanesPlusZ();
    params.fault_mode = 99;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        exports.anvil_cull_aabbs_frustum_occlusion(&params, &c, &c, &c, &c, &c, &c, 1, null, 0, &vis, null),
    );

    params.fault_mode = 0;
    params.cam_x = std.math.nan(f64);
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        exports.anvil_cull_aabbs_frustum_occlusion(&params, &c, &c, &c, &c, &c, &c, 1, null, 0, &vis, null),
    );
}

test "stage 1 frustum 8-wide avx2 vs forced baseline parity, zero/nan fallback, and invert_frustum fault" {
    defer _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));

    const cam_x: f64 = 8.5;
    const cam_y: f64 = 66.0;
    const cam_z: f64 = 8.5;
    const planes = testFrustumPlanesPlusZ();

    const n: usize = 29;
    var min_x: [n]f64 = undefined;
    var min_y: [n]f64 = undefined;
    var min_z: [n]f64 = undefined;
    var max_x: [n]f64 = undefined;
    var max_y: [n]f64 = undefined;
    var max_z: [n]f64 = undefined;

    for (0..n) |i| {
        const fi: f64 = @floatFromInt(i);
        min_x[i] = cam_x - 18.0 + fi * 1.4;
        min_y[i] = cam_y - 10.0 + @as(f64, @floatFromInt(i % 7)) * 3.1;
        min_z[i] = cam_z - 6.0 + @as(f64, @floatFromInt(i % 11)) * 14.0;
        max_x[i] = min_x[i] + 0.6;
        max_y[i] = min_y[i] + 1.8;
        max_z[i] = min_z[i] + 0.6;
    }

    min_x[24] = cam_x + 11.2;
    max_x[24] = cam_x + 11.2;
    min_y[24] = cam_y;
    max_y[24] = cam_y;
    min_z[24] = cam_z + 10.0;
    max_z[24] = cam_z + 10.0;

    min_x[25] = std.math.nan(f64);
    max_x[25] = cam_x;
    min_y[25] = cam_y;
    max_y[25] = cam_y;
    min_z[25] = cam_z + 12.0;
    max_z[25] = cam_z + 12.0;

    min_x[26] = cam_x + 50.0;
    max_x[26] = cam_x + 50.0;
    min_y[26] = cam_y;
    max_y[26] = cam_y;
    min_z[26] = cam_z + 5.0;
    max_z[26] = cam_z + 5.0;

    var params: exports.CullParams = .{
        .cam_x = cam_x,
        .cam_y = cam_y,
        .cam_z = cam_z,
        .inflate_margin = 0.0,
        .min_occlusion_dist_sq = 16.0,
        .planes_f32_bits = planes,
        .max_dda_steps = 128,
        .flags = 0,
        .fault_mode = @intFromEnum(exports.CullingFaultMode.none),
        .reserved = 0,
    };

    var vis_auto: [n]u8 = [_]u8{255} ** n;
    var stats_auto: exports.CullStats = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            n,
            null,
            0,
            &vis_auto,
            &stats_auto,
        ),
    );

    try std.testing.expectEqual(@as(u64, n), stats_auto.candidates_tested);
    if (builtin.cpu.arch == .x86_64 and cpu_features.hardwareSimdLevel() == .avx2) {
        try std.testing.expectEqual(@as(u64, 4), stats_auto.simd_vectors_evaluated);
    }

    var expected_passed: u64 = 0;
    for (0..n) |i| {
        const exp = referenceScalarFrustum(
            planes,
            cam_x,
            cam_y,
            cam_z,
            0.0,
            min_x[i],
            min_y[i],
            min_z[i],
            max_x[i],
            max_y[i],
            max_z[i],
        );
        if (exp) expected_passed += 1;
        try std.testing.expectEqual(@as(u8, if (exp) 1 else 0), vis_auto[i]);
    }
    try std.testing.expectEqual(@as(u8, 1), vis_auto[24]);
    try std.testing.expectEqual(@as(u8, 1), vis_auto[25]);
    try std.testing.expectEqual(@as(u8, 0), vis_auto[26]);
    try std.testing.expectEqual(expected_passed, stats_auto.frustum_passed);

    try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_baseline)));
    var vis_base: [n]u8 = [_]u8{255} ** n;
    var stats_base: exports.CullStats = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            n,
            null,
            0,
            &vis_base,
            &stats_base,
        ),
    );
    try std.testing.expectEqual(@as(u64, 0), stats_base.simd_vectors_evaluated);
    try std.testing.expectEqualSlices(u8, &vis_auto, &vis_base);

    _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));
    params.fault_mode = @intFromEnum(exports.CullingFaultMode.invert_frustum);
    var vis_inv: [n]u8 = [_]u8{255} ** n;
    var stats_inv: exports.CullStats = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            n,
            null,
            0,
            &vis_inv,
            &stats_inv,
        ),
    );
    for (0..n) |i| {
        try std.testing.expectEqual(@as(u8, 1 - vis_auto[i]), vis_inv[i]);
    }
}

test "stage 2 9-ray dda occludes behind solid stone wall, preserves 1-block peephole and corner graze, and honors conservative bypasses" {
    var zero_words: [64]u64 = [_]u64{0} ** 64;
    var floor_near_words: [64]u64 = [_]u64{0} ** 64;
    var floor_far_words: [64]u64 = [_]u64{0} ** 64;
    var wall_words: [64]u64 = [_]u64{0} ** 64;

    for (0..16) |x| {
        for (0..16) |z| {
            setOpaqueVoxel(&floor_near_words, @intCast(x), 63, @intCast(z));
            setOpaqueVoxel(&floor_far_words, @intCast(x), 63, @intCast(16 + z));
        }
    }

    for (1..16) |x| {
        for (64..73) |y| {
            for (21..23) |z| {
                if (x == 12 and y == 66) continue;
                setOpaqueVoxel(&wall_words, @intCast(x), @intCast(y), @intCast(z));
            }
        }
    }

    var sections = [_]exports.OpaqueSectionEntry{
        .{ .section_key = packSectionKey(0, 3, 0), .opaque_words_64 = &floor_near_words },
        .{ .section_key = packSectionKey(0, 4, 0), .opaque_words_64 = &zero_words },
        .{ .section_key = packSectionKey(0, 3, 1), .opaque_words_64 = &floor_far_words },
        .{ .section_key = packSectionKey(0, 4, 1), .opaque_words_64 = &wall_words },
    };
    std.mem.sort(exports.OpaqueSectionEntry, &sections, {}, struct {
        fn lessThan(_: void, a: exports.OpaqueSectionEntry, b: exports.OpaqueSectionEntry) bool {
            return a.section_key < b.section_key;
        }
    }.lessThan);

    var min_x = [_]f64{ 10.25, 7.25, 13.25, 8.25, 6.0, 17.25 };
    var min_y = [_]f64{ 64.0, 64.0, 65.8, 65.5, 64.0, 64.0 };
    var min_z = [_]f64{ 12.25, 25.25, 25.25, 10.5, 25.0, 18.25 };
    var max_x = [_]f64{ 10.75, 7.75, 13.75, 8.75, 7.0, 17.75 };
    var max_y = [_]f64{ 65.975, 65.975, 66.8, 66.5, 73.0, 65.975 };
    var max_z = [_]f64{ 12.75, 25.75, 25.75, 11.0, 26.0, 18.75 };

    var params: exports.CullParams = .{
        .cam_x = 8.5,
        .cam_y = 66.0,
        .cam_z = 8.5,
        .inflate_margin = 0.5,
        .min_occlusion_dist_sq = 16.0,
        .planes_f32_bits = testFrustumPlanesPlusZ(),
        .max_dda_steps = 128,
        .flags = exports.ANVIL_CULL_FLAG_ENABLE_OCCLUSION,
        .fault_mode = @intFromEnum(exports.CullingFaultMode.none),
        .reserved = 0,
    };

    var vis: [6]u8 = [_]u8{255} ** 6;
    var stats: exports.CullStats = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            6,
            &sections,
            sections.len,
            &vis,
            &stats,
        ),
    );

    try std.testing.expectEqualSlices(u8, &[_]u8{ 1, 0, 1, 1, 1, 1 }, &vis);
    try std.testing.expectEqual(@as(u64, 1), stats.occlusion_culled);
    try std.testing.expect(stats.dda_rays_cast >= 9);

    var corner_words: [64]u64 = [_]u64{0} ** 64;
    setOpaqueVoxel(&corner_words, 1, 66, 0);
    const corner_sec = [_]exports.OpaqueSectionEntry{
        .{ .section_key = packSectionKey(0, 4, 0), .opaque_words_64 = &corner_words },
    };
    var cache: SectionCache = .{};
    try std.testing.expect(!isRayOccludedDda(
        0.5,
        66.5,
        0.5,
        0,
        66,
        0,
        5.5,
        66.5,
        5.5,
        128,
        false,
        0,
        0,
        0,
        0,
        0,
        0,
        &corner_sec,
        1,
        &cache,
    ));

    params.cam_x = 5.5;
    params.cam_y = 66.5;
    params.cam_z = 21.5;
    var vis_cam_opaque: [6]u8 = [_]u8{0} ** 6;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            6,
            &sections,
            sections.len,
            &vis_cam_opaque,
            &stats,
        ),
    );
    try std.testing.expectEqual(@as(u8, 1), vis_cam_opaque[1]);
    try std.testing.expectEqual(@as(u64, 0), stats.occlusion_culled);
}

test "exclude_target_voxel prevents block entity self-occlusion while culling behind wall and force_occluded fault zeros all" {
    var zero_words: [64]u64 = [_]u64{0} ** 64;
    var sec1_words: [64]u64 = [_]u64{0} ** 64;

    setOpaqueVoxel(&sec1_words, 10, 64, 17);
    setOpaqueVoxel(&sec1_words, 8, 64, 29);
    for (1..16) |x| {
        for (64..73) |y| {
            for (21..23) |z| {
                setOpaqueVoxel(&sec1_words, @intCast(x), @intCast(y), @intCast(z));
            }
        }
    }

    var sections = [_]exports.OpaqueSectionEntry{
        .{ .section_key = packSectionKey(0, 4, 0), .opaque_words_64 = &zero_words },
        .{ .section_key = packSectionKey(0, 4, 1), .opaque_words_64 = &sec1_words },
    };
    std.mem.sort(exports.OpaqueSectionEntry, &sections, {}, struct {
        fn lessThan(_: void, a: exports.OpaqueSectionEntry, b: exports.OpaqueSectionEntry) bool {
            return a.section_key < b.section_key;
        }
    }.lessThan);

    var min_x = [_]f64{ 10.0, 8.0 };
    var min_y = [_]f64{ 64.0, 64.0 };
    var min_z = [_]f64{ 17.0, 29.0 };
    var max_x = [_]f64{ 11.0, 9.0 };
    var max_y = [_]f64{ 65.0, 65.0 };
    var max_z = [_]f64{ 18.0, 30.0 };

    var params: exports.CullParams = .{
        .cam_x = 8.5,
        .cam_y = 66.0,
        .cam_z = 8.5,
        .inflate_margin = 1.0,
        .min_occlusion_dist_sq = 16.0,
        .planes_f32_bits = testFrustumPlanesPlusZ(),
        .max_dda_steps = 128,
        .flags = exports.ANVIL_CULL_FLAG_ENABLE_OCCLUSION | exports.ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL,
        .fault_mode = @intFromEnum(exports.CullingFaultMode.none),
        .reserved = 0,
    };

    var vis: [2]u8 = [_]u8{255} ** 2;
    var stats: exports.CullStats = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            2,
            &sections,
            sections.len,
            &vis,
            &stats,
        ),
    );
    try std.testing.expectEqualSlices(u8, &[_]u8{ 1, 0 }, &vis);
    try std.testing.expectEqual(@as(u64, 1), stats.occlusion_culled);

    params.fault_mode = @intFromEnum(exports.CullingFaultMode.force_occluded);
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            2,
            &sections,
            sections.len,
            &vis,
            &stats,
        ),
    );
    try std.testing.expectEqualSlices(u8, &[_]u8{ 0, 0 }, &vis);
}

test "corner-only 1-block peephole when center ray hits wall and absent intermediate section remain visible" {
    var zero_words: [64]u64 = [_]u64{0} ** 64;
    var wall_words: [64]u64 = [_]u64{0} ** 64;

    for (1..16) |x| {
        for (64..73) |y| {
            for (21..23) |z| {
                setOpaqueVoxel(&wall_words, @intCast(x), @intCast(y), @intCast(z));
            }
        }
    }

    const bit_hole = voxelBitIndex(9, 66, 21);
    wall_words[bit_hole >> 6] &= ~(@as(u64, 1) << @intCast(bit_hole & 63));
    const bit_hole2 = voxelBitIndex(9, 66, 22);
    wall_words[bit_hole2 >> 6] &= ~(@as(u64, 1) << @intCast(bit_hole2 & 63));

    var full_sections = [_]exports.OpaqueSectionEntry{
        .{ .section_key = packSectionKey(0, 4, 0), .opaque_words_64 = &zero_words },
        .{ .section_key = packSectionKey(0, 4, 1), .opaque_words_64 = &wall_words },
    };
    std.mem.sort(exports.OpaqueSectionEntry, &full_sections, {}, struct {
        fn lessThan(_: void, a: exports.OpaqueSectionEntry, b: exports.OpaqueSectionEntry) bool {
            return a.section_key < b.section_key;
        }
    }.lessThan);

    var min_x = [_]f64{ 8.2, 4.2 };
    var min_y = [_]f64{ 64.2, 64.2 };
    var min_z = [_]f64{ 25.0, 25.0 };
    var max_x = [_]f64{ 9.6, 4.8 };
    var max_y = [_]f64{ 66.2, 65.8 };
    var max_z = [_]f64{ 25.6, 25.6 };

    var params: exports.CullParams = .{
        .cam_x = 8.5,
        .cam_y = 66.0,
        .cam_z = 8.5,
        .inflate_margin = 0.5,
        .min_occlusion_dist_sq = 16.0,
        .planes_f32_bits = testFrustumPlanesPlusZ(),
        .max_dda_steps = 128,
        .flags = exports.ANVIL_CULL_FLAG_ENABLE_OCCLUSION,
        .fault_mode = @intFromEnum(exports.CullingFaultMode.none),
        .reserved = 0,
    };

    var vis: [2]u8 = [_]u8{255} ** 2;
    var stats: exports.CullStats = undefined;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            2,
            &full_sections,
            full_sections.len,
            &vis,
            &stats,
        ),
    );
    try std.testing.expectEqual(@as(u8, 1), vis[0]);
    try std.testing.expectEqual(@as(u8, 0), vis[1]);

    const missing_near_section = [_]exports.OpaqueSectionEntry{
        .{ .section_key = packSectionKey(0, 4, 1), .opaque_words_64 = &wall_words },
    };
    var vis_missing: [2]u8 = [_]u8{0} ** 2;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            2,
            &missing_near_section,
            missing_near_section.len,
            &vis_missing,
            &stats,
        ),
    );
    try std.testing.expectEqualSlices(u8, &[_]u8{ 1, 1 }, &vis_missing);
}

test "infinite aabb passes cardinal yaw frustum and occlusion across avx2 and baseline, preserves nan fallback, honors fault modes, and keeps 2-block banner visible over 1-block parapet" {
    defer _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));

    var zero_words: [64]u64 = [_]u64{0} ** 64;
    var wall_words: [64]u64 = [_]u64{0} ** 64;
    for (0..16) |x| {
        for (64..73) |y| {
            for (21..23) |z| {
                setOpaqueVoxel(&wall_words, @intCast(x), @intCast(y), @intCast(z));
            }
        }
    }
    setOpaqueVoxel(&zero_words, 7, 64, 9);
    setOpaqueVoxel(&zero_words, 7, 65, 10);

    var sections = [_]exports.OpaqueSectionEntry{
        .{ .section_key = packSectionKey(0, 4, 0), .opaque_words_64 = &zero_words },
        .{ .section_key = packSectionKey(0, 4, 1), .opaque_words_64 = &wall_words },
    };
    std.mem.sort(exports.OpaqueSectionEntry, &sections, {}, struct {
        fn lessThan(_: void, a: exports.OpaqueSectionEntry, b: exports.OpaqueSectionEntry) bool {
            return a.section_key < b.section_key;
        }
    }.lessThan);

    const neg_inf = -std.math.inf(f64);
    const pos_inf = std.math.inf(f64);
    var min_x = [_]f64{ neg_inf, std.math.nan(f64), std.math.nan(f64), 7.0 };
    var min_y = [_]f64{ neg_inf, 63.62, 63.62, 64.0 };
    var min_z = [_]f64{ neg_inf, 12.0, -40.0, 10.0 };
    var max_x = [_]f64{ pos_inf, 7.5, 7.5, 8.0 };
    var max_y = [_]f64{ pos_inf, 63.62, 63.62, 66.0 };
    var max_z = [_]f64{ pos_inf, 12.0, -40.0, 11.0 };

    var params: exports.CullParams = .{
        .cam_x = 7.5,
        .cam_y = 63.62,
        .cam_z = 5.5,
        .inflate_margin = 1.0,
        .min_occlusion_dist_sq = 16.0,
        .planes_f32_bits = testFrustumPlanesPlusZ(),
        .max_dda_steps = 128,
        .flags = exports.ANVIL_CULL_FLAG_ENABLE_OCCLUSION | exports.ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL,
        .fault_mode = @intFromEnum(exports.CullingFaultMode.none),
        .reserved = 0,
    };

    for ([_]cpu_features.SimdOverride{ .auto, .force_baseline }) |mode| {
        try std.testing.expect(cpu_features.setSimdOverride(@intFromEnum(mode)));
        var vis: [4]u8 = [_]u8{255} ** 4;
        var stats: exports.CullStats = undefined;
        try std.testing.expectEqual(
            @intFromEnum(abi.ErrorCode.ok),
            exports.anvil_cull_aabbs_frustum_occlusion(
                &params,
                &min_x,
                &min_y,
                &min_z,
                &max_x,
                &max_y,
                &max_z,
                4,
                &sections,
                sections.len,
                &vis,
                &stats,
            ),
        );
        try std.testing.expectEqual(@as(u8, 1), vis[0]);
        try std.testing.expectEqual(@as(u8, 1), vis[1]);
        try std.testing.expectEqual(@as(u8, 0), vis[2]);
        try std.testing.expectEqual(@as(u8, 1), vis[3]);
    }

    _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));
    params.fault_mode = @intFromEnum(exports.CullingFaultMode.invert_frustum);
    var vis_inv: [4]u8 = [_]u8{255} ** 4;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            4,
            &sections,
            sections.len,
            &vis_inv,
            null,
        ),
    );
    try std.testing.expectEqual(@as(u8, 0), vis_inv[0]);

    params.fault_mode = @intFromEnum(exports.CullingFaultMode.force_occluded);
    var vis_occ: [4]u8 = [_]u8{255} ** 4;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        exports.anvil_cull_aabbs_frustum_occlusion(
            &params,
            &min_x,
            &min_y,
            &min_z,
            &max_x,
            &max_y,
            &max_z,
            4,
            &sections,
            sections.len,
            &vis_occ,
            null,
        ),
    );
    try std.testing.expectEqual(@as(u8, 0), vis_occ[0]);
}
