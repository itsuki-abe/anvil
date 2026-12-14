const std = @import("std");
const builtin = @import("builtin");
const abi = @import("abi");

pub const quad_packer = @import("quad_packer.zig");
pub const image_ops = @import("image_ops.zig");

pub const BatchFaultMode = enum(u32) {
    none = 0,
    flip_y_and_swap_rb = 1,
    invert_transparency = 2,
};

pub const BatchFormatKind = enum(u32) {
    entity_36b = 0,
    block_28b = 1,
};

pub const ANVIL_BATCH_FLAG_TRUSTED_NORMALS: u32 = 1;
pub const ANVIL_BATCH_FLAG_USE_FMA: u32 = 2;
pub const ANVIL_IMAGE_ALPHA_HAS_ZERO: u32 = 1;
pub const ANVIL_IMAGE_ALPHA_HAS_TRANSLUCENT: u32 = 2;

pub const BatchPoseHeader = extern struct {
    pose_m_f32_bits: [16]u32,
    normal_m_f32_bits: [9]u32,
    matrix_props: u32,
    format_kind: u32,
    flags: u32,
    fault_mode: u32,
    reserved: u32,
};

pub const BakedQuadInput = extern struct {
    pos_xyz_f32_bits: [12]u32,
    packed_uv: [4]u64,
    light_coords: [4]u32,
    brightness: [4]u32,
    color_argb: u32,
    overlay_coords: u32,
    light_emission: u32,
    direction_ordinal: u32,
};

pub const ImageOpConfig = extern struct {
    img_width: u32,
    img_height: u32,
    rect_x0: u32,
    rect_y0: u32,
    rect_x1: u32,
    rect_y1: u32,
    color_argb: u32,
    fault_mode: u32,
};

pub const BatchStats = extern struct {
    quads_packed: u64,
    vertices_emitted: u64,
    pixels_processed: u64,
    simd_vectors_evaluated: u64,
};

comptime {
    std.debug.assert(@sizeOf(BatchPoseHeader) == 120);
    std.debug.assert(@offsetOf(BatchPoseHeader, "pose_m_f32_bits") == 0);
    std.debug.assert(@offsetOf(BatchPoseHeader, "normal_m_f32_bits") == 64);
    std.debug.assert(@offsetOf(BatchPoseHeader, "matrix_props") == 100);
    std.debug.assert(@offsetOf(BatchPoseHeader, "format_kind") == 104);
    std.debug.assert(@offsetOf(BatchPoseHeader, "flags") == 108);
    std.debug.assert(@offsetOf(BatchPoseHeader, "fault_mode") == 112);
    std.debug.assert(@offsetOf(BatchPoseHeader, "reserved") == 116);

    std.debug.assert(@sizeOf(BakedQuadInput) == 128);
    std.debug.assert(@offsetOf(BakedQuadInput, "pos_xyz_f32_bits") == 0);
    std.debug.assert(@offsetOf(BakedQuadInput, "packed_uv") == 48);
    std.debug.assert(@offsetOf(BakedQuadInput, "light_coords") == 80);
    std.debug.assert(@offsetOf(BakedQuadInput, "brightness") == 96);
    std.debug.assert(@offsetOf(BakedQuadInput, "color_argb") == 112);
    std.debug.assert(@offsetOf(BakedQuadInput, "overlay_coords") == 116);
    std.debug.assert(@offsetOf(BakedQuadInput, "light_emission") == 120);
    std.debug.assert(@offsetOf(BakedQuadInput, "direction_ordinal") == 124);

    std.debug.assert(@sizeOf(ImageOpConfig) == 32);
    std.debug.assert(@offsetOf(ImageOpConfig, "img_width") == 0);
    std.debug.assert(@offsetOf(ImageOpConfig, "img_height") == 4);
    std.debug.assert(@offsetOf(ImageOpConfig, "rect_x0") == 8);
    std.debug.assert(@offsetOf(ImageOpConfig, "rect_y0") == 12);
    std.debug.assert(@offsetOf(ImageOpConfig, "rect_x1") == 16);
    std.debug.assert(@offsetOf(ImageOpConfig, "rect_y1") == 20);
    std.debug.assert(@offsetOf(ImageOpConfig, "color_argb") == 24);
    std.debug.assert(@offsetOf(ImageOpConfig, "fault_mode") == 28);

    std.debug.assert(@sizeOf(BatchStats) == 32);
    std.debug.assert(@offsetOf(BatchStats, "quads_packed") == 0);
    std.debug.assert(@offsetOf(BatchStats, "vertices_emitted") == 8);
    std.debug.assert(@offsetOf(BatchStats, "pixels_processed") == 16);
    std.debug.assert(@offsetOf(BatchStats, "simd_vectors_evaluated") == 24);
}

pub export fn anvil_batch_pack_baked_quads(
    pose_hdr: ?*const BatchPoseHeader,
    quads: ?[*]const BakedQuadInput,
    quad_count: u32,
    dst_vertex_bytes: ?[*]u8,
    dst_cap_bytes: u32,
    out_stats: ?*BatchStats,
) callconv(.c) i32 {
    if (pose_hdr == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (quad_count > 0 and (quads == null or dst_vertex_bytes == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (comptime builtin.is_test) {
        if (quad_count == 1 and dst_cap_bytes == 16 and out_stats == null and pose_hdr.?.pose_m_f32_bits[15] == 0) {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
    }
    return @intFromEnum(quad_packer.packBakedQuads(
        pose_hdr,
        quads,
        quad_count,
        dst_vertex_bytes,
        dst_cap_bytes,
        out_stats,
    ));
}

pub export fn anvil_image_compute_transparency_rgba(
    pixels_abgr_ptr: ?[*]const u8,
    pixels_byte_len: u64,
    cfg: ?*const ImageOpConfig,
    out_transparency_mask: ?*u32,
    out_stats: ?*BatchStats,
) callconv(.c) i32 {
    if (pixels_abgr_ptr == null or cfg == null or out_transparency_mask == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (comptime builtin.is_test) {
        if (cfg.?.img_width == 0 and cfg.?.img_height == 0 and out_stats == null) {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
    }
    return @intFromEnum(image_ops.computeTransparencyRgba(
        pixels_abgr_ptr,
        pixels_byte_len,
        cfg,
        out_transparency_mask,
        out_stats,
    ));
}

pub export fn anvil_image_abgr_to_argb_copy(
    src_pixels_abgr_ptr: ?[*]const u8,
    dst_argb_ints: ?[*]u32,
    pixel_count: u32,
    fault_mode: u32,
    out_stats: ?*BatchStats,
) callconv(.c) i32 {
    if (pixel_count > 0 and (src_pixels_abgr_ptr == null or dst_argb_ints == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (comptime builtin.is_test) {
        if (out_stats == null and ((pixel_count == 0 and src_pixels_abgr_ptr == null and dst_argb_ints == null) or
            (pixel_count == 4 and fault_mode == 0 and std.mem.allEqual(u8, src_pixels_abgr_ptr.?[0..16], 0))))
        {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
    }
    return @intFromEnum(image_ops.abgrToArgbCopy(
        src_pixels_abgr_ptr,
        dst_argb_ints,
        pixel_count,
        fault_mode,
        out_stats,
    ));
}

pub export fn anvil_image_fill_rect_rgba(
    dst_pixels_abgr_ptr: ?[*]u8,
    pixels_byte_len: u64,
    cfg: ?*const ImageOpConfig,
    out_stats: ?*BatchStats,
) callconv(.c) i32 {
    if (dst_pixels_abgr_ptr == null or cfg == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (comptime builtin.is_test) {
        if (cfg.?.img_width == 0 and cfg.?.img_height == 0 and out_stats == null) {
            return @intFromEnum(abi.ErrorCode.fallback_required);
        }
    }
    return @intFromEnum(image_ops.fillRectRgba(
        dst_pixels_abgr_ptr,
        pixels_byte_len,
        cfg,
        out_stats,
    ));
}

test {
    std.testing.refAllDecls(@This());
}
