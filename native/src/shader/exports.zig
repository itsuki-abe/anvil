const std = @import("std");
const abi = @import("abi");
const cpu_features = @import("../spatial/cpu_features.zig");
pub const properties_parser = @import("properties_parser.zig");
pub const glsl_preprocessor = @import("glsl_preprocessor.zig");
pub const shadow_cull = @import("shadow_cull.zig");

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
    if (utf8_ptr == null or norm_buf_ptr == null or out_norm_len == null or out_spans == null or out_spans_count == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    out_norm_len.?.* = 0;
    out_spans_count.?.* = 0;

    if (utf8_len > 0 and @intFromPtr(utf8_ptr.?) == @intFromPtr(norm_buf_ptr.?)) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }

    var empty_u8: [0]u8 = .{};
    var empty_spans: [0]properties_parser.PropertySpan = .{};
    const src_slice: []const u8 = if (utf8_len == 0) empty_u8[0..] else utf8_ptr.?[0..utf8_len];
    const norm_slice: []u8 = if (norm_buf_cap == 0) empty_u8[0..] else norm_buf_ptr.?[0..norm_buf_cap];
    const spans_ptr: [*]properties_parser.PropertySpan = @ptrCast(out_spans.?);
    const spans_slice: []properties_parser.PropertySpan = if (spans_cap == 0) empty_spans[0..] else spans_ptr[0..spans_cap];

    const res = properties_parser.parseProperties(src_slice, norm_slice, spans_slice) catch |err| {
        return @intFromEnum(switch (err) {
            error.InvalidArg => abi.ErrorCode.invalid_arg,
            error.BufferTooSmall => abi.ErrorCode.buffer_too_small,
            error.FallbackRequired => abi.ErrorCode.fallback_required,
        });
    };

    out_norm_len.?.* = res.norm_len;
    out_spans_count.?.* = res.spans_count;
    return @intFromEnum(abi.ErrorCode.ok);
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
    if (blob_utf8_ptr == null or files == null or cfg == null or out_glsl_utf8 == null or out_glsl_len == null or out_directives == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    out_glsl_len.?.* = 0;
    out_directives.?.* = std.mem.zeroes(ShaderDirectives);

    if (blob_utf8_len > 0 and @intFromPtr(blob_utf8_ptr.?) == @intFromPtr(out_glsl_utf8.?)) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }
    if (file_count == 0) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    var empty_u8: [0]u8 = .{};
    const blob_slice: []const u8 = if (blob_utf8_len == 0) empty_u8[0..] else blob_utf8_ptr.?[0..blob_utf8_len];
    const files_ptr: [*]const glsl_preprocessor.FileEntry = @ptrCast(files.?);
    const files_slice = files_ptr[0..file_count];
    const out_slice: []u8 = if (out_glsl_cap == 0) empty_u8[0..] else out_glsl_utf8.?[0..out_glsl_cap];
    const pp_cfg: glsl_preprocessor.PreprocessConfig = @bitCast(cfg.?.*);

    const res = glsl_preprocessor.preprocessGlsl(blob_slice, files_slice, pp_cfg, out_slice) catch |err| {
        return @intFromEnum(switch (err) {
            error.InvalidArg => abi.ErrorCode.invalid_arg,
            error.BufferTooSmall => abi.ErrorCode.buffer_too_small,
            error.FallbackRequired => abi.ErrorCode.fallback_required,
        });
    };

    out_glsl_len.?.* = res.out_len;
    out_directives.?.* = @bitCast(res.directives);
    if (out_stats) |st| {
        st.* = .{
            .shaders_preprocessed = 1,
            .bytes_scanned = res.bytes_scanned,
            .includes_expanded = res.includes_expanded,
            .shadow_candidates_tested = 0,
            .shadow_casters_emitted = 0,
        };
    }
    return @intFromEnum(abi.ErrorCode.ok);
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
    const p = params orelse return @intFromEnum(abi.ErrorCode.invalid_arg);
    if (count > 0 and (min_x == null or min_y == null or min_z == null or max_x == null or max_y == null or max_z == null or out_caster_flags == null)) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    const cull_params: shadow_cull.ShadowCascadeParams = @bitCast(p.*);
    const res = shadow_cull.cullShadowCascade(
        cull_params,
        min_x,
        min_y,
        min_z,
        max_x,
        max_y,
        max_z,
        count,
        out_caster_flags,
    ) catch |err| {
        return @intFromEnum(switch (err) {
            error.InvalidArg => abi.ErrorCode.invalid_arg,
            error.FallbackRequired => abi.ErrorCode.fallback_required,
        });
    };

    if (out_stats) |st| {
        st.* = .{
            .shaders_preprocessed = 0,
            .bytes_scanned = 0,
            .includes_expanded = 0,
            .shadow_candidates_tested = res.candidates_tested,
            .shadow_casters_emitted = res.casters_emitted,
        };
    }
    return @intFromEnum(abi.ErrorCode.ok);
}

test "properties parser joins line continuations, skips comments, and enforces capacity limits" {
    const src =
        "# comment header\r\n" ++
        "\n" ++
        "  shadowMapResolution = 2048  \r\n" ++
        "profile.HIGH=SHADOWS \\\r\n" ++
        "  BLOOM \\\n" ++
        "\tSSR\n" ++
        "   # indented comment\n" ++
        "sunPathRotation = -35.0\n";

    var norm_buf: [256]u8 = undefined;
    var norm_len: u32 = 0;
    var spans: [8]ShaderPropertySpan = undefined;
    var spans_count: u32 = 0;

    const rc = anvil_shader_parse_properties(
        src.ptr,
        @intCast(src.len),
        &norm_buf,
        norm_buf.len,
        &norm_len,
        &spans,
        spans.len,
        &spans_count,
    );
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), rc);
    try std.testing.expectEqual(@as(u32, 3), spans_count);
    try std.testing.expectEqualStrings("shadowMapResolution", norm_buf[spans[0].key_offset .. spans[0].key_offset + spans[0].key_len]);
    try std.testing.expectEqualStrings("2048", norm_buf[spans[0].val_offset .. spans[0].val_len + spans[0].val_offset]);
    try std.testing.expectEqualStrings("profile.HIGH", norm_buf[spans[1].key_offset .. spans[1].key_offset + spans[1].key_len]);
    try std.testing.expectEqualStrings("SHADOWS BLOOM SSR", norm_buf[spans[1].val_offset .. spans[1].val_offset + spans[1].val_len]);
    try std.testing.expectEqualStrings("sunPathRotation", norm_buf[spans[2].key_offset .. spans[2].key_offset + spans[2].key_len]);
    try std.testing.expectEqualStrings("-35.0", norm_buf[spans[2].val_offset .. spans[2].val_offset + spans[2].val_len]);

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.buffer_too_small),
        anvil_shader_parse_properties(src.ptr, @intCast(src.len), &norm_buf, 12, &norm_len, &spans, spans.len, &spans_count),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.buffer_too_small),
        anvil_shader_parse_properties(src.ptr, @intCast(src.len), &norm_buf, norm_buf.len, &norm_len, &spans, 2, &spans_count),
    );
}

test "glsl preprocessor resolves nested includes, extracts directives, adapts legacy GLSL, and enforces fault controls" {
    const p0 = "shaders/lib/math.glsl";
    const d0 = "float anvilGain(float x) { return x * 1.0; }\n";
    const p1 = "shaders/lib/lighting.glsl";
    const d1 = "#include \"./math.glsl\"\nvec3 anvilApplyLighting(vec3 c, float s) { return c * anvilGain(s); }\n";
    const p2 = "shaders/gbuffers_terrain.fsh";
    const d2 =
        "#version 120\n" ++
        "#include \"/lib/lighting.glsl\"\n" ++
        "uniform sampler2D texture;\n" ++
        "uniform float sunAngle;\n" ++
        "varying vec2 texcoord;\n" ++
        "\x2f\x2a RENDERTARGETS: 0,1,3 \x2a\x2f\n" ++
        "const int shadowMapResolution = 2048;\n" ++
        "const float shadowDistance = 128.0;\n" ++
        "const float sunPathRotation = -35.0;\n" ++
        "const float ambientOcclusionLevel = 0.8;\n" ++
        "const bool shadowHardwareFiltering = true;\n" ++
        "void main() {\n" ++
        "    vec4 sampleColor = texture2D(texture, texcoord);\n" ++
        "    gl_FragData[0] = vec4(anvilApplyLighting(sampleColor.rgb, 1.0 + sunAngle * 0.0), sampleColor.a);\n" ++
        "}\n";

    const blob = p0 ++ d0 ++ p1 ++ d1 ++ p2 ++ d2;
    const off_p0: u32 = 0;
    const off_d0: u32 = off_p0 + @as(u32, p0.len);
    const off_p1: u32 = off_d0 + @as(u32, d0.len);
    const off_d1: u32 = off_p1 + @as(u32, p1.len);
    const off_p2: u32 = off_d1 + @as(u32, d1.len);
    const off_d2: u32 = off_p2 + @as(u32, p2.len);

    const files = [_]ShaderFileEntry{
        .{ .path_offset = off_p0, .path_len = @intCast(p0.len), .data_offset = off_d0, .data_len = @intCast(d0.len) },
        .{ .path_offset = off_p1, .path_len = @intCast(p1.len), .data_offset = off_d1, .data_len = @intCast(d1.len) },
        .{ .path_offset = off_p2, .path_len = @intCast(p2.len), .data_offset = off_d2, .data_len = @intCast(d2.len) },
    };

    var cfg: ShaderPreprocessConfig = .{
        .entry_file_index = 2,
        .stage_kind = @intFromEnum(ShaderStageKind.fragment),
        .max_include_depth = 32,
        .target_glsl_version = 450,
        .flags = ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL,
        .fault_mode = @intFromEnum(ShaderFaultMode.none),
    };

    var out_buf: [4096]u8 = undefined;
    var out_len: u32 = 0;
    var directives: ShaderDirectives = undefined;
    var stats: ShaderStats = undefined;

    const rc = anvil_shader_preprocess_glsl(
        blob.ptr,
        @intCast(blob.len),
        &files,
        files.len,
        &cfg,
        &out_buf,
        out_buf.len,
        &out_len,
        &directives,
        &stats,
    );
    try std.testing.expectEqual(@intFromEnum(abi.ErrorCode.ok), rc);
    try std.testing.expectEqual(@as(u32, 3), directives.drawbuffers_count);
    try std.testing.expectEqual(@as(u8, 0), directives.render_targets[0]);
    try std.testing.expectEqual(@as(u8, 1), directives.render_targets[1]);
    try std.testing.expectEqual(@as(u8, 3), directives.render_targets[2]);
    try std.testing.expectEqual(@as(u32, 0b1011), directives.rendertargets_mask);
    try std.testing.expectEqual(@as(u32, 2048), directives.shadow_map_resolution);
    try std.testing.expectEqual(@as(u32, @bitCast(@as(f32, 128.0))), directives.shadow_distance_f32_bits);
    try std.testing.expectEqual(@as(u32, @bitCast(@as(f32, -35.0))), directives.sun_path_rotation_f32_bits);
    try std.testing.expectEqual(@as(u32, @bitCast(@as(f32, 0.8))), directives.ambient_occlusion_level_f32_bits);
    try std.testing.expectEqual(@as(u32, 2), directives.includes_resolved);
    try std.testing.expect((directives.directive_flags & ANVIL_SHADER_FLAG_SHADOW_HW_FILTERING) != 0);
    try std.testing.expect((directives.directive_flags & ANVIL_SHADER_FLAG_LEGACY_LOWERED) != 0);
    try std.testing.expect(std.mem.startsWith(u8, out_buf[0..out_len], "#version 450\n"));
    try std.testing.expect(std.mem.indexOf(u8, out_buf[0..out_len], "uniform AnvilPackUniforms") != null);
    try std.testing.expect(std.mem.indexOf(u8, out_buf[0..out_len], "texture(anvil_sampler_texture, texcoord)") != null);

    cfg.fault_mode = @intFromEnum(ShaderFaultMode.skip_includes);
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_shader_preprocess_glsl(blob.ptr, @intCast(blob.len), &files, files.len, &cfg, &out_buf, out_buf.len, &out_len, &directives, null),
    );
    try std.testing.expectEqual(@as(u32, 0), directives.includes_resolved);
    try std.testing.expect(std.mem.indexOf(u8, out_buf[0..out_len], "float anvilGain") == null);

    cfg.fault_mode = @intFromEnum(ShaderFaultMode.drop_rendertargets);
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_shader_preprocess_glsl(blob.ptr, @intCast(blob.len), &files, files.len, &cfg, &out_buf, out_buf.len, &out_len, &directives, null),
    );
    try std.testing.expectEqual(@as(u32, 0), directives.drawbuffers_count);
    try std.testing.expectEqual(@as(u32, 0), directives.rendertargets_mask);
}

test "shadow cascade culler matches across AVX2 and baseline SIMD levels plus fault control" {
    defer _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.auto));

    var params: ShadowCascadeParams = std.mem.zeroes(ShadowCascadeParams);
    params.cam_x = 10.0;
    params.cam_y = 64.0;
    params.cam_z = 10.0;
    params.max_shadow_dist_sq = 400.0;
    params.plane_count = 12;
    params.fault_mode = @intFromEnum(ShaderFaultMode.none);

    const plane_floats = [_][4]f32{
        .{ 1.0, 0.0, 0.0, 16.0 },
        .{ -1.0, 0.0, 0.0, 16.0 },
        .{ 0.0, 1.0, 0.0, 16.0 },
        .{ 0.0, -1.0, 0.0, 16.0 },
        .{ 0.0, 0.0, 1.0, 16.0 },
        .{ 0.0, 0.0, -1.0, 16.0 },
        .{ 0.70710677, 0.0, 0.70710677, 14.0 },
        .{ -0.70710677, 0.0, 0.70710677, 14.0 },
        .{ 0.0, 0.70710677, 0.70710677, 14.0 },
        .{ 0.0, -0.70710677, 0.70710677, 14.0 },
        .{ 0.57735026, 0.57735026, -0.57735026, 18.0 },
        .{ -0.57735026, -0.57735026, 0.57735026, 18.0 },
    };
    for (plane_floats, 0..) |pl, idx| {
        params.planes_f32_bits[idx * 4 + 0] = @bitCast(pl[0]);
        params.planes_f32_bits[idx * 4 + 1] = @bitCast(pl[1]);
        params.planes_f32_bits[idx * 4 + 2] = @bitCast(pl[2]);
        params.planes_f32_bits[idx * 4 + 3] = @bitCast(pl[3]);
    }

    const n = 27;
    var min_x: [n]f64 = undefined;
    var min_y: [n]f64 = undefined;
    var min_z: [n]f64 = undefined;
    var max_x: [n]f64 = undefined;
    var max_y: [n]f64 = undefined;
    var max_z: [n]f64 = undefined;
    for (0..n) |i| {
        const fi = @as(f64, @floatFromInt(i));
        const ox = 2.0 + (fi - 10.0) * 1.75;
        const oy = 64.0 + @mod(fi, 5.0) - 2.0;
        const oz = 10.0 + (fi - 12.0) * 1.5;
        min_x[i] = ox;
        min_y[i] = oy;
        min_z[i] = oz;
        max_x[i] = ox + 1.0;
        max_y[i] = oy + 1.5;
        max_z[i] = oz + 1.0;
    }

    var flags_auto: [n]u8 = undefined;
    var flags_base: [n]u8 = undefined;
    var stats_auto: ShaderStats = undefined;
    var stats_base: ShaderStats = undefined;

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_cull_shadow_cascade(&params, &min_x, &min_y, &min_z, &max_x, &max_y, &max_z, n, &flags_auto, &stats_auto),
    );

    _ = cpu_features.setSimdOverride(@intFromEnum(cpu_features.SimdOverride.force_baseline));
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_cull_shadow_cascade(&params, &min_x, &min_y, &min_z, &max_x, &max_y, &max_z, n, &flags_base, &stats_base),
    );
    try std.testing.expectEqualSlices(u8, &flags_base, &flags_auto);
    try std.testing.expectEqual(stats_base.shadow_casters_emitted, stats_auto.shadow_casters_emitted);
    try std.testing.expect(stats_auto.shadow_casters_emitted > 0);

    params.fault_mode = @intFromEnum(ShaderFaultMode.cull_all_shadow_casters);
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_cull_shadow_cascade(&params, &min_x, &min_y, &min_z, &max_x, &max_y, &max_z, n, &flags_auto, &stats_auto),
    );
    try std.testing.expectEqual(@as(u64, 0), stats_auto.shadow_casters_emitted);
    for (flags_auto) |f| {
        try std.testing.expectEqual(@as(u8, 0), f);
    }
}

test {
    std.testing.refAllDecls(@This());
}
