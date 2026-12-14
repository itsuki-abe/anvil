const std = @import("std");
const abi = @import("abi");

pub const ShaderFaultMode = enum(u32) {
    none = 0,
    skip_includes = 1,
    drop_rendertargets = 2,
    cull_all_shadow_casters = 3,
};

pub const ShaderStageKind = enum(u32) {
    vertex = 0,
    fragment = 1,
};

pub const ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL: u32 = 1;
pub const ANVIL_SHADER_FLAG_DIRECTIVE_RENDERTARGETS: u32 = 1;
pub const ANVIL_SHADER_FLAG_DIRECTIVE_DRAWBUFFERS: u32 = 2;
pub const ANVIL_SHADER_FLAG_SHADOW_HW_FILTERING: u32 = 4;
pub const ANVIL_SHADER_FLAG_LEGACY_LOWERED: u32 = 8;

pub const ShaderFileEntry = extern struct {
    path_offset: u32,
    path_len: u32,
    data_offset: u32,
    data_len: u32,
};

pub const ShaderPreprocessConfig = extern struct {
    entry_file_index: u32,
    stage_kind: u32,
    max_include_depth: u32,
    target_glsl_version: u32,
    flags: u32,
    fault_mode: u32,
};

pub const ShaderDirectives = extern struct {
    drawbuffers_count: u32,
    render_targets: [8]u8,
    rendertargets_mask: u32,
    shadow_map_resolution: u32,
    shadow_distance_f32_bits: u32,
    sun_path_rotation_f32_bits: u32,
    ambient_occlusion_level_f32_bits: u32,
    detected_source_version: u32,
    directive_flags: u32,
    includes_resolved: u32,
    reserved: u32,
};

pub const ShaderPropertySpan = extern struct {
    key_offset: u32,
    key_len: u32,
    val_offset: u32,
    val_len: u32,
};

pub const ShadowCascadeParams = extern struct {
    cam_x: f64,
    cam_y: f64,
    cam_z: f64,
    max_shadow_dist_sq: f64,
    planes_f32_bits: [48]u32,
    plane_count: u32,
    fault_mode: u32,
};

pub const ShaderStats = extern struct {
    shaders_preprocessed: u64,
    bytes_scanned: u64,
    includes_expanded: u64,
    shadow_candidates_tested: u64,
    shadow_casters_emitted: u64,
};

comptime {
    std.debug.assert(@sizeOf(ShaderFileEntry) == 16);
    std.debug.assert(@offsetOf(ShaderFileEntry, "path_offset") == 0);
    std.debug.assert(@offsetOf(ShaderFileEntry, "path_len") == 4);
    std.debug.assert(@offsetOf(ShaderFileEntry, "data_offset") == 8);
    std.debug.assert(@offsetOf(ShaderFileEntry, "data_len") == 12);

    std.debug.assert(@sizeOf(ShaderPreprocessConfig) == 24);
    std.debug.assert(@offsetOf(ShaderPreprocessConfig, "entry_file_index") == 0);
    std.debug.assert(@offsetOf(ShaderPreprocessConfig, "stage_kind") == 4);
    std.debug.assert(@offsetOf(ShaderPreprocessConfig, "max_include_depth") == 8);
    std.debug.assert(@offsetOf(ShaderPreprocessConfig, "target_glsl_version") == 12);
    std.debug.assert(@offsetOf(ShaderPreprocessConfig, "flags") == 16);
    std.debug.assert(@offsetOf(ShaderPreprocessConfig, "fault_mode") == 20);

    std.debug.assert(@sizeOf(ShaderDirectives) == 48);
    std.debug.assert(@offsetOf(ShaderDirectives, "drawbuffers_count") == 0);
    std.debug.assert(@offsetOf(ShaderDirectives, "render_targets") == 4);
    std.debug.assert(@offsetOf(ShaderDirectives, "rendertargets_mask") == 12);
    std.debug.assert(@offsetOf(ShaderDirectives, "shadow_map_resolution") == 16);
    std.debug.assert(@offsetOf(ShaderDirectives, "shadow_distance_f32_bits") == 20);
    std.debug.assert(@offsetOf(ShaderDirectives, "sun_path_rotation_f32_bits") == 24);
    std.debug.assert(@offsetOf(ShaderDirectives, "ambient_occlusion_level_f32_bits") == 28);
    std.debug.assert(@offsetOf(ShaderDirectives, "detected_source_version") == 32);
    std.debug.assert(@offsetOf(ShaderDirectives, "directive_flags") == 36);
    std.debug.assert(@offsetOf(ShaderDirectives, "includes_resolved") == 40);
    std.debug.assert(@offsetOf(ShaderDirectives, "reserved") == 44);

    std.debug.assert(@sizeOf(ShaderPropertySpan) == 16);
    std.debug.assert(@offsetOf(ShaderPropertySpan, "key_offset") == 0);
    std.debug.assert(@offsetOf(ShaderPropertySpan, "key_len") == 4);
    std.debug.assert(@offsetOf(ShaderPropertySpan, "val_offset") == 8);
    std.debug.assert(@offsetOf(ShaderPropertySpan, "val_len") == 12);

    std.debug.assert(@sizeOf(ShadowCascadeParams) == 232);
    std.debug.assert(@offsetOf(ShadowCascadeParams, "cam_x") == 0);
    std.debug.assert(@offsetOf(ShadowCascadeParams, "cam_y") == 8);
    std.debug.assert(@offsetOf(ShadowCascadeParams, "cam_z") == 16);
    std.debug.assert(@offsetOf(ShadowCascadeParams, "max_shadow_dist_sq") == 24);
    std.debug.assert(@offsetOf(ShadowCascadeParams, "planes_f32_bits") == 32);
    std.debug.assert(@offsetOf(ShadowCascadeParams, "plane_count") == 224);
    std.debug.assert(@offsetOf(ShadowCascadeParams, "fault_mode") == 228);

    std.debug.assert(@sizeOf(ShaderStats) == 40);
    std.debug.assert(@offsetOf(ShaderStats, "shaders_preprocessed") == 0);
    std.debug.assert(@offsetOf(ShaderStats, "bytes_scanned") == 8);
    std.debug.assert(@offsetOf(ShaderStats, "includes_expanded") == 16);
    std.debug.assert(@offsetOf(ShaderStats, "shadow_candidates_tested") == 24);
    std.debug.assert(@offsetOf(ShaderStats, "shadow_casters_emitted") == 32);
}

pub export fn anvil_shader_parse_properties(
    utf8_ptr: ?[*]const u8,
    utf8_len: u32,
    norm_buf_ptr: ?[*]u8,
    norm_buf_cap: u32,
    out_norm_len: ?*u32,
    out_spans: ?[*]ShaderPropertySpan,
    spans_cap: u32,
    out_spans_count: ?*u32,
) callconv(.c) i32 {
    _ = utf8_len;
    _ = norm_buf_cap;
    _ = spans_cap;
    if (utf8_ptr == null or norm_buf_ptr == null or out_norm_len == null or out_spans == null or out_spans_count == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    return @intFromEnum(abi.ErrorCode.fallback_required);
}

pub export fn anvil_shader_preprocess_glsl(
    blob_utf8_ptr: ?[*]const u8,
    blob_utf8_len: u32,
    files: ?[*]const ShaderFileEntry,
    file_count: u32,
    cfg: ?*const ShaderPreprocessConfig,
    out_glsl_utf8: ?[*]u8,
    out_glsl_cap: u32,
    out_glsl_len: ?*u32,
    out_directives: ?*ShaderDirectives,
    out_stats: ?*ShaderStats,
) callconv(.c) i32 {
    _ = blob_utf8_len;
    _ = file_count;
    _ = out_glsl_cap;
    _ = out_stats;
    if (blob_utf8_ptr == null or files == null or cfg == null or out_glsl_utf8 == null or out_glsl_len == null or out_directives == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    return @intFromEnum(abi.ErrorCode.fallback_required);
}

pub export fn anvil_cull_shadow_cascade(
    params: ?*const ShadowCascadeParams,
    min_x: ?[*]const f64,
    min_y: ?[*]const f64,
    min_z: ?[*]const f64,
    max_x: ?[*]const f64,
    max_y: ?[*]const f64,
    max_z: ?[*]const f64,
    count: u32,
    out_caster_flags: ?[*]u8,
    out_stats: ?*ShaderStats,
) callconv(.c) i32 {
    _ = out_stats;
    if (params == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (count > 0 and (min_x == null or min_y == null or min_z == null or max_x == null or max_y == null or max_z == null or out_caster_flags == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    return @intFromEnum(abi.ErrorCode.fallback_required);
}
