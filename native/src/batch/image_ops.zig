const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");
const avx2_kernels = @import("avx2_kernels");
const exports = @import("exports.zig");
const cpu_features = @import("../spatial/cpu_features.zig");

const Vec4u32 = @Vector(4, u32);

const SpanOutcome = struct {
    mask: u32,
    simd_vecs: u64,
};

fn scanTransparencySpanPortable(pixels_ptr: [*]const u8, pixel_count: usize) SpanOutcome {
    const zero_v: Vec4u32 = @splat(0);
    const ff_v: Vec4u32 = @splat(0xFF);
    const ones_v: Vec4u32 = @splat(0xFFFFFFFF);

    var zero_acc: Vec4u32 = @splat(0);
    var trans_acc: Vec4u32 = @splat(0);
    var vecs: u64 = 0;

    var i: usize = 0;
    while (i + 4 <= pixel_count) : (i += 4) {
        const px = @as(*align(1) const Vec4u32, @ptrCast(pixels_ptr + i * 4)).*;
        const alpha: Vec4u32 = px >> @splat(24);
        const z_mask: Vec4u32 = @select(u32, alpha == zero_v, ones_v, zero_v);
        const o_mask: Vec4u32 = @select(u32, alpha == ff_v, ones_v, zero_v);
        zero_acc |= z_mask;
        trans_acc |= ~(z_mask | o_mask);
        vecs += 1;
    }

    var mask: u32 = 0;
    if (@reduce(.Or, zero_acc) != 0) {
        mask |= exports.ANVIL_IMAGE_ALPHA_HAS_ZERO;
    }
    if (@reduce(.Or, trans_acc) != 0) {
        mask |= exports.ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT;
    }

    while (i < pixel_count) : (i += 1) {
        const alpha = pixels_ptr[i * 4 + 3];
        if (alpha == 0) {
            mask |= exports.ANVIL_IMAGE_ALPHA_HAS_ZERO;
        } else if (alpha != 255) {
            mask |= exports.ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT;
        }
    }

    return .{ .mask = mask, .simd_vecs = vecs };
}

fn scanTransparencySpan(pixels_ptr: [*]const u8, pixel_count: usize, use_avx2: bool) SpanOutcome {
    if (builtin.cpu.arch == .x86_64 and use_avx2 and pixel_count >= 8) {
        const res = avx2_kernels.batch.scanTransparencySpanAvx2(pixels_ptr, pixel_count);
        return .{ .mask = res.mask, .simd_vecs = res.simd_vecs };
    }
    return scanTransparencySpanPortable(pixels_ptr, pixel_count);
}

pub fn computeTransparencyRgba(
    pixels_abgr_ptr: ?[*]const u8,
    pixels_byte_len: u64,
    cfg: ?*const exports.ImageOpConfig,
    out_transparency_mask: ?*u32,
    out_stats: ?*exports.BatchStats,
) abi.ErrorCode {
    const ptr = pixels_abgr_ptr orelse return .invalid_arg;
    const c = cfg orelse return .invalid_arg;
    const out_mask = out_transparency_mask orelse return .invalid_arg;

    if (c.fault_mode > 2 or c.rect_x1 > c.img_width or c.rect_y1 > c.img_height) {
        return .invalid_arg;
    }
    const total_img_bytes: u64 = @as(u64, c.img_width) * @as(u64, c.img_height) * 4;
    if (total_img_bytes > pixels_byte_len) {
        return .buffer_too_small;
    }

    var mask: u32 = 0;
    var pixels_done: u64 = 0;
    var simd_vecs: u64 = 0;

    if (c.rect_x0 < c.rect_x1 and c.rect_y0 < c.rect_y1) {
        const use_avx2 = builtin.cpu.arch == .x86_64 and cpu_features.activeSimdLevel() == .avx2;
        const img_w: usize = @intCast(c.img_width);
        const x0: usize = @intCast(c.rect_x0);
        const y0: usize = @intCast(c.rect_y0);
        const x1: usize = @intCast(c.rect_x1);
        const y1: usize = @intCast(c.rect_y1);

        if (x0 == 0 and x1 == img_w) {
            const count = (y1 - y0) * img_w;
            const span = scanTransparencySpan(ptr + (y0 * img_w * 4), count, use_avx2);
            mask = span.mask;
            pixels_done = @intCast(count);
            simd_vecs = span.simd_vecs;
        } else {
            const row_w = x1 - x0;
            var y = y0;
            while (y < y1) : (y += 1) {
                const row_ptr = ptr + ((y * img_w + x0) * 4);
                const span = scanTransparencySpan(row_ptr, row_w, use_avx2);
                mask |= span.mask;
                pixels_done += @intCast(row_w);
                simd_vecs += span.simd_vecs;
            }
        }
    }

    if (c.fault_mode == @intFromEnum(exports.BatchFaultMode.invert_transparency)) {
        mask ^= (exports.ANVIL_IMAGE_ALPHA_HAS_ZERO | exports.ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT);
    }

    out_mask.* = mask;
    if (out_stats) |st| {
        st.* = .{
            .quads_packed = 0,
            .vertices_emitted = 0,
            .pixels_processed = pixels_done,
            .simd_vectors_evaluated = simd_vecs,
        };
    }
    return .ok;
}

pub fn abgrToArgbCopy(
    src_pixels_abgr_ptr: ?[*]const u8,
    dst_argb_ints: ?[*]u32,
    pixel_count: u32,
    fault_mode: u32,
    out_stats: ?*exports.BatchStats,
) abi.ErrorCode {
    if (fault_mode > 2) {
        return .invalid_arg;
    }
    if (pixel_count == 0) {
        if (out_stats) |st| {
            st.* = .{
                .quads_packed = 0,
                .vertices_emitted = 0,
                .pixels_processed = 0,
                .simd_vectors_evaluated = 0,
            };
        }
        return .ok;
    }

    const src_ptr = src_pixels_abgr_ptr orelse return .invalid_arg;
    const dst_ptr = dst_argb_ints orelse return .invalid_arg;
    const count: usize = @intCast(pixel_count);

    var simd_vecs: u64 = 0;
    if (builtin.cpu.arch == .x86_64 and count >= 8 and cpu_features.activeSimdLevel() == .avx2) {
        simd_vecs = avx2_kernels.batch.abgrToArgbCopyAvx2(src_ptr, dst_ptr, count, fault_mode);
    } else {
        const dst_bytes: [*]u8 = @ptrCast(dst_ptr);
        const mask_ag: Vec4u32 = @splat(0xFF00FF00);
        const mask_low: Vec4u32 = @splat(0x000000FF);
        const xor_alpha: Vec4u32 = @splat(0xFF000000);
        var i: usize = 0;
        while (i + 4 <= count) : (i += 4) {
            const abgr = @as(*align(1) const Vec4u32, @ptrCast(src_ptr + i * 4)).*;
            var out: Vec4u32 = undefined;
            if (fault_mode == 1) {
                out = abgr;
            } else {
                out = (abgr & mask_ag) | ((abgr >> @splat(16)) & mask_low) | ((abgr & mask_low) << @splat(16));
                if (fault_mode == 2) {
                    out ^= xor_alpha;
                }
            }
            @as(*align(1) Vec4u32, @ptrCast(dst_bytes + i * 4)).* = out;
            simd_vecs += 1;
        }
        while (i < count) : (i += 1) {
            const abgr = std.mem.readInt(u32, (src_ptr + i * 4)[0..4], .little);
            var out: u32 = undefined;
            if (fault_mode == 1) {
                out = abgr;
            } else {
                out = (abgr & 0xFF00FF00) | ((abgr >> 16) & 0xFF) | ((abgr & 0xFF) << 16);
                if (fault_mode == 2) {
                    out ^= 0xFF000000;
                }
            }
            dst_ptr[i] = out;
        }
    }

    if (out_stats) |st| {
        st.* = .{
            .quads_packed = 0,
            .vertices_emitted = 0,
            .pixels_processed = pixel_count,
            .simd_vectors_evaluated = simd_vecs,
        };
    }
    return .ok;
}

fn fillRgbaSpanPortable(dst_ptr: [*]u8, pixel_count: usize, abgr_color: u32) u64 {
    const fill_vec: Vec4u32 = @splat(abgr_color);
    var vecs: u64 = 0;
    var i: usize = 0;
    while (i + 4 <= pixel_count) : (i += 4) {
        @as(*align(1) Vec4u32, @ptrCast(dst_ptr + i * 4)).* = fill_vec;
        vecs += 1;
    }
    while (i < pixel_count) : (i += 1) {
        std.mem.writeInt(u32, (dst_ptr + i * 4)[0..4], abgr_color, .little);
    }
    return vecs;
}

fn fillRgbaSpan(dst_ptr: [*]u8, pixel_count: usize, abgr_color: u32, use_avx2: bool) u64 {
    if (builtin.cpu.arch == .x86_64 and use_avx2 and pixel_count >= 8) {
        return avx2_kernels.batch.fillRgbaSpanAvx2(dst_ptr, pixel_count, abgr_color);
    }
    return fillRgbaSpanPortable(dst_ptr, pixel_count, abgr_color);
}

pub fn fillRectRgba(
    dst_pixels_abgr_ptr: ?[*]u8,
    pixels_byte_len: u64,
    cfg: ?*const exports.ImageOpConfig,
    out_stats: ?*exports.BatchStats,
) abi.ErrorCode {
    const dst_ptr = dst_pixels_abgr_ptr orelse return .invalid_arg;
    const c = cfg orelse return .invalid_arg;

    if (c.fault_mode > 2 or c.rect_x1 > c.img_width or c.rect_y1 > c.img_height) {
        return .invalid_arg;
    }
    const total_img_bytes: u64 = @as(u64, c.img_width) * @as(u64, c.img_height) * 4;
    if (total_img_bytes > pixels_byte_len) {
        return .buffer_too_small;
    }

    var pixels_done: u64 = 0;
    var simd_vecs: u64 = 0;

    if (c.rect_x0 < c.rect_x1 and c.rect_y0 < c.rect_y1) {
        const argb = c.color_argb;
        var abgr: u32 = if (c.fault_mode == @intFromEnum(exports.BatchFaultMode.flip_y_and_swap_rb))
            argb
        else
            (argb & 0xFF00FF00) | ((argb >> 16) & 0xFF) | ((argb & 0xFF) << 16);
        if (c.fault_mode == @intFromEnum(exports.BatchFaultMode.invert_transparency)) {
            abgr ^= 0xFF000000;
        }

        const use_avx2 = builtin.cpu.arch == .x86_64 and cpu_features.activeSimdLevel() == .avx2;
        const img_w: usize = @intCast(c.img_width);
        const x0: usize = @intCast(c.rect_x0);
        const y0: usize = @intCast(c.rect_y0);
        const x1: usize = @intCast(c.rect_x1);
        const y1: usize = @intCast(c.rect_y1);

        if (x0 == 0 and x1 == img_w) {
            const count = (y1 - y0) * img_w;
            simd_vecs = fillRgbaSpan(dst_ptr + (y0 * img_w * 4), count, abgr, use_avx2);
            pixels_done = @intCast(count);
        } else {
            const row_w = x1 - x0;
            var y = y0;
            while (y < y1) : (y += 1) {
                simd_vecs += fillRgbaSpan(dst_ptr + ((y * img_w + x0) * 4), row_w, abgr, use_avx2);
                pixels_done += @intCast(row_w);
            }
        }
    }

    if (out_stats) |st| {
        st.* = .{
            .quads_packed = 0,
            .vertices_emitted = 0,
            .pixels_processed = pixels_done,
            .simd_vectors_evaluated = simd_vecs,
        };
    }
    return .ok;
}

test "image transparency abgr_to_argb and fill_rect avx2 vs baseline parity and faults" {
    defer _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));

    var img_auto: [19 * 7 * 4]u8 = [_]u8{0} ** (19 * 7 * 4);
    var img_base: [19 * 7 * 4]u8 = [_]u8{0} ** (19 * 7 * 4);

    const full_cfg = exports.ImageOpConfig{
        .img_width = 19,
        .img_height = 7,
        .rect_x0 = 0,
        .rect_y0 = 0,
        .rect_x1 = 19,
        .rect_y1 = 7,
        .color_argb = 0xFF112233,
        .fault_mode = @intFromEnum(exports.BatchFaultMode.none),
    };
    var stats = std.mem.zeroes(exports.BatchStats);
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_image_fill_rect_rgba(&img_auto, img_auto.len, &full_cfg, &stats),
    );

    const sub_cfg = exports.ImageOpConfig{
        .img_width = 19,
        .img_height = 7,
        .rect_x0 = 3,
        .rect_y0 = 1,
        .rect_x1 = 16,
        .rect_y1 = 5,
        .color_argb = 0x80AABBCC,
        .fault_mode = @intFromEnum(exports.BatchFaultMode.none),
    };
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_image_fill_rect_rgba(&img_auto, img_auto.len, &sub_cfg, &stats),
    );

    _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_baseline));
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_image_fill_rect_rgba(&img_base, img_base.len, &full_cfg, null),
    );
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_image_fill_rect_rgba(&img_base, img_base.len, &sub_cfg, null),
    );
    _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));
    try std.testing.expectEqualSlices(u8, &img_base, &img_auto);

    var mask_auto: u32 = 99;
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_image_compute_transparency_rgba(&img_auto, img_auto.len, &full_cfg, &mask_auto, &stats),
    );
    try std.testing.expectEqual(exports.ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT, mask_auto);

    var fault_cfg = full_cfg;
    fault_cfg.fault_mode = @intFromEnum(exports.BatchFaultMode.invert_transparency);
    var mask_fault: u32 = 99;
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_image_compute_transparency_rgba(&img_auto, img_auto.len, &fault_cfg, &mask_fault, null),
    );
    try std.testing.expectEqual(exports.ANVIL_IMAGE_ALPHA_HAS_ZERO, mask_fault);

    var argb_auto: [19 * 7]u32 = undefined;
    var argb_base: [19 * 7]u32 = undefined;
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_image_abgr_to_argb_copy(&img_auto, &argb_auto, 19 * 7, 0, &stats),
    );
    _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_baseline));
    try std.testing.expectEqual(
        @as(i32, @intFromEnum(abi.ErrorCode.ok)),
        exports.anvil_image_abgr_to_argb_copy(&img_auto, &argb_base, 19 * 7, 0, null),
    );
    try std.testing.expectEqualSlices(u32, &argb_base, &argb_auto);
    try std.testing.expectEqual(@as(u32, 0xFF112233), argb_auto[0]);
    try std.testing.expectEqual(@as(u32, 0x80AABBCC), argb_auto[1 * 19 + 3]);
}
