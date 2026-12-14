const std = @import("std");
const abi = @import("abi");
const shader_exports = @import("exports.zig");

pub const ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS: u32 = 256;
pub const ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER: u32 = 512;
pub const ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS: u32 = 1024;
pub const ANVIL_IRIS_BUILTINS_STD140_BYTES: u32 = 480;

pub const ShaderUniformVar = extern struct {
    name_offset: u32,
    name_len: u32,
    glsl_type_id: u32,
    std140_offset: u32,
    std140_size: u32,
    array_count: u32,
};

pub const ShaderProgramLayoutV4 = extern struct {
    pack_ubo_total_bytes: u32,
    uniform_var_count: u32,
    sampled_colortex_mask: u32,
    sampled_depthtex_mask: u32,
    sampled_shadowtex_mask: u32,
    unsupported_feature_flags: u32,
};

comptime {
    std.debug.assert(@sizeOf(ShaderUniformVar) == 24);
    std.debug.assert(@alignOf(ShaderUniformVar) == 4);
    std.debug.assert(@offsetOf(ShaderUniformVar, "name_offset") == 0);
    std.debug.assert(@offsetOf(ShaderUniformVar, "name_len") == 4);
    std.debug.assert(@offsetOf(ShaderUniformVar, "glsl_type_id") == 8);
    std.debug.assert(@offsetOf(ShaderUniformVar, "std140_offset") == 12);
    std.debug.assert(@offsetOf(ShaderUniformVar, "std140_size") == 16);
    std.debug.assert(@offsetOf(ShaderUniformVar, "array_count") == 20);

    std.debug.assert(@sizeOf(ShaderProgramLayoutV4) == 24);
    std.debug.assert(@alignOf(ShaderProgramLayoutV4) == 4);
    std.debug.assert(@offsetOf(ShaderProgramLayoutV4, "pack_ubo_total_bytes") == 0);
    std.debug.assert(@offsetOf(ShaderProgramLayoutV4, "uniform_var_count") == 4);
    std.debug.assert(@offsetOf(ShaderProgramLayoutV4, "sampled_colortex_mask") == 8);
    std.debug.assert(@offsetOf(ShaderProgramLayoutV4, "sampled_depthtex_mask") == 12);
    std.debug.assert(@offsetOf(ShaderProgramLayoutV4, "sampled_shadowtex_mask") == 16);
    std.debug.assert(@offsetOf(ShaderProgramLayoutV4, "unsupported_feature_flags") == 20);
}

pub export fn anvil_shader_preprocess_glsl_v4(
    blob_utf8_ptr: ?[*]const u8,
    blob_utf8_len: u32,
    files: ?[*]const shader_exports.ShaderFileEntry,
    file_count: u32,
    cfg: ?*const shader_exports.ShaderPreprocessConfig,
    out_glsl_utf8: ?[*]u8,
    out_glsl_cap: u32,
    out_glsl_len: ?*u32,
    out_directives: ?*shader_exports.ShaderDirectives,
    out_layout: ?*ShaderProgramLayoutV4,
    out_uniforms: ?[*]ShaderUniformVar,
    out_uniforms_cap: u32,
    out_uniform_names_utf8: ?[*]u8,
    out_uniform_names_cap: u32,
    out_stats: ?*shader_exports.ShaderStats,
) callconv(.c) i32 {
    _ = blob_utf8_len;
    _ = out_glsl_cap;
    if (blob_utf8_ptr == null or
        files == null or
        file_count == 0 or
        cfg == null or
        out_glsl_utf8 == null or
        out_glsl_len == null or
        out_directives == null or
        out_layout == null)
    {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (out_uniforms_cap > 0 and out_uniforms == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }
    if (out_uniform_names_cap > 0 and out_uniform_names_utf8 == null) {
        return @intFromEnum(abi.ErrorCode.invalid_arg);
    }

    out_glsl_len.?.* = 0;
    out_directives.?.* = std.mem.zeroes(shader_exports.ShaderDirectives);
    out_layout.?.* = std.mem.zeroes(ShaderProgramLayoutV4);
    if (out_stats) |st| {
        st.* = std.mem.zeroes(shader_exports.ShaderStats);
    }
    return @intFromEnum(abi.ErrorCode.fallback_required);
}

test {
    std.testing.refAllDecls(@This());
}

test "shader_v4 stub validates null pointers and returns fallback_required" {
    var blob: [16]u8 = [_]u8{0} ** 16;
    var out_glsl: [16]u8 = [_]u8{0} ** 16;
    const files: [1]shader_exports.ShaderFileEntry = .{std.mem.zeroes(shader_exports.ShaderFileEntry)};
    const cfg: shader_exports.ShaderPreprocessConfig = std.mem.zeroes(shader_exports.ShaderPreprocessConfig);
    var out_len: u32 = 99;
    var directives: shader_exports.ShaderDirectives = std.mem.zeroes(shader_exports.ShaderDirectives);
    var layout: ShaderProgramLayoutV4 = std.mem.zeroes(ShaderProgramLayoutV4);

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_shader_preprocess_glsl_v4(null, 16, &files, 1, &cfg, &out_glsl, 16, &out_len, &directives, &layout, null, 0, null, 0, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.fallback_required),
        anvil_shader_preprocess_glsl_v4(&blob, 16, &files, 1, &cfg, &out_glsl, 16, &out_len, &directives, &layout, null, 0, null, 0, null),
    );
    try std.testing.expectEqual(@as(u32, 0), out_len);
}
