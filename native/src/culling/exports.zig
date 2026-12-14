const std = @import("std");
pub const frustum_dda = @import("frustum_dda.zig");

pub const CullingFaultMode = enum(u32) {
    none = 0,
    invert_frustum = 1,
    force_occluded = 2,

    pub fn fromRaw(raw: u32) ?CullingFaultMode {
        return switch (raw) {
            0 => .none,
            1 => .invert_frustum,
            2 => .force_occluded,
            else => null,
        };
    }
};

pub const ANVIL_CULL_FLAG_ENABLE_OCCLUSION: u32 = 1;
pub const ANVIL_CULL_FLAG_EXCLUDE_TARGET_VOXEL: u32 = 2;

pub const OpaqueSectionEntry = extern struct {
    section_key: i64,
    opaque_words_64: ?[*]const u64,
};

pub const CullParams = extern struct {
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    inflate_margin: f64,
    min_occlusion_dist_sq: f64,
    planes_f32_bits: [24]u32,
    max_dda_steps: u32,
    flags: u32,
    fault_mode: u32,
    reserved: u32,
};

pub const CullStats = extern struct {
    candidates_tested: u64,
    frustum_passed: u64,
    occlusion_culled: u64,
    dda_rays_cast: u64,
    simd_vectors_evaluated: u64,
};

comptime {
    if (@sizeOf(usize) == 8) {
        std.debug.assert(@sizeOf(OpaqueSectionEntry) == 16);
        std.debug.assert(@offsetOf(OpaqueSectionEntry, "section_key") == 0);
        std.debug.assert(@offsetOf(OpaqueSectionEntry, "opaque_words_64") == 8);
    }

    std.debug.assert(@sizeOf(CullParams) == 152);
    std.debug.assert(@offsetOf(CullParams, "cam_x") == 0);
    std.debug.assert(@offsetOf(CullParams, "cam_y") == 8);
    std.debug.assert(@offsetOf(CullParams, "cam_z") == 16);
    std.debug.assert(@offsetOf(CullParams, "inflate_margin") == 24);
    std.debug.assert(@offsetOf(CullParams, "min_occlusion_dist_sq") == 32);
    std.debug.assert(@offsetOf(CullParams, "planes_f32_bits") == 40);
    std.debug.assert(@offsetOf(CullParams, "max_dda_steps") == 136);
    std.debug.assert(@offsetOf(CullParams, "flags") == 140);
    std.debug.assert(@offsetOf(CullParams, "fault_mode") == 144);
    std.debug.assert(@offsetOf(CullParams, "reserved") == 148);

    std.debug.assert(@sizeOf(CullStats) == 40);
    std.debug.assert(@offsetOf(CullStats, "candidates_tested") == 0);
    std.debug.assert(@offsetOf(CullStats, "frustum_passed") == 8);
    std.debug.assert(@offsetOf(CullStats, "occlusion_culled") == 16);
    std.debug.assert(@offsetOf(CullStats, "dda_rays_cast") == 24);
    std.debug.assert(@offsetOf(CullStats, "simd_vectors_evaluated") == 32);
}

pub export fn anvil_cull_aabbs_frustum_occlusion(
    params: ?*const CullParams,
    min_x: ?[*]const f64,
    min_y: ?[*]const f64,
    min_z: ?[*]const f64,
    max_x: ?[*]const f64,
    max_y: ?[*]const f64,
    max_z: ?[*]const f64,
    count: u32,
    sorted_sections: ?[*]const OpaqueSectionEntry,
    section_count: u32,
    out_visible_flags: ?[*]u8,
    out_stats: ?*CullStats,
) callconv(.c) i32 {
    return frustum_dda.cullAabbsFrustumOcclusion(
        params,
        min_x,
        min_y,
        min_z,
        max_x,
        max_y,
        max_z,
        count,
        sorted_sections,
        section_count,
        out_visible_flags,
        out_stats,
    );
}

test {
    std.testing.refAllDecls(@This());
}
