const std = @import("std");
const abi = @import("abi");
const shader_exports = @import("exports.zig");
const glsl_preprocessor = shader_exports.glsl_preprocessor;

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

    if (blob_utf8_len > 0 and @intFromPtr(blob_utf8_ptr.?) == @intFromPtr(out_glsl_utf8.?)) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }
    if (blob_utf8_len > 0 and out_uniform_names_utf8 != null and @intFromPtr(blob_utf8_ptr.?) == @intFromPtr(out_uniform_names_utf8.?)) {
        return @intFromEnum(abi.ErrorCode.fallback_required);
    }

    var empty_u8: [0]u8 = .{};
    var empty_uniforms: [0]glsl_preprocessor.UniformVarV4 = .{};
    const blob_slice: []const u8 = if (blob_utf8_len == 0) empty_u8[0..] else blob_utf8_ptr.?[0..blob_utf8_len];
    const files_ptr: [*]const glsl_preprocessor.FileEntry = @ptrCast(files.?);
    const files_slice = files_ptr[0..file_count];
    const out_slice: []u8 = if (out_glsl_cap == 0) empty_u8[0..] else out_glsl_utf8.?[0..out_glsl_cap];
    const uniforms_slice: []glsl_preprocessor.UniformVarV4 = if (out_uniforms_cap == 0 or out_uniforms == null)
        empty_uniforms[0..]
    else
        @as([*]glsl_preprocessor.UniformVarV4, @ptrCast(out_uniforms.?))[0..out_uniforms_cap];
    const names_slice: []u8 = if (out_uniform_names_cap == 0 or out_uniform_names_utf8 == null)
        empty_u8[0..]
    else
        out_uniform_names_utf8.?[0..out_uniform_names_cap];
    const pp_cfg: glsl_preprocessor.PreprocessConfig = @bitCast(cfg.?.*);

    const res = glsl_preprocessor.preprocessGlslV4(
        blob_slice,
        files_slice,
        pp_cfg,
        out_slice,
        uniforms_slice,
        names_slice,
    ) catch |err| {
        return @intFromEnum(switch (err) {
            error.InvalidArg => abi.ErrorCode.invalid_arg,
            error.BufferTooSmall => abi.ErrorCode.buffer_too_small,
            error.FallbackRequired => abi.ErrorCode.fallback_required,
        });
    };

    out_glsl_len.?.* = res.out_len;
    out_directives.?.* = @bitCast(res.directives);
    out_layout.?.* = @bitCast(res.layout);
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

test "shader_v4 reflects std140 uniforms and sampler masks, lowers shadow2D and fullscreen triangle, and flags unsupported stages" {
    const p0 = "shaders/lib/shadow.glsl";
    const d0 =
        "uniform sampler2DShadow shadowtex0;\n" ++
        "float evalShadow(vec3 sc) { return shadow2D(shadowtex0, sc).r; }\n";
    const p1 = "shaders/composite.vsh";
    const d1 =
        "#version 120\n" ++
        "attribute vec4 mc_Entity;\n" ++
        "varying vec2 texcoord;\n" ++
        "void main() {\n" ++
        "    texcoord = gl_MultiTexCoord0.xy + mc_Entity.xy * 0.0;\n" ++
        "    gl_Position = ftransform();\n" ++
        "}\n";
    const p2 = "shaders/composite.fsh";
    const d2 =
        "#version 120\n" ++
        "#include \"/lib/shadow.glsl\"\n" ++
        "uniform sampler2D colortex0;\n" ++
        "uniform sampler2D colortex2;\n" ++
        "uniform sampler2D depthtex0;\n" ++
        "uniform vec3 sunPosition;\n" ++
        "uniform float viewWidth;\n" ++
        "uniform float viewHeight;\n" ++
        "uniform float near;\n" ++
        "uniform float far;\n" ++
        "uniform float rainStrength;\n" ++
        "uniform mat4 shadowModelView;\n" ++
        "uniform mat4 shadowProjection;\n" ++
        "uniform mat3 normalMat;\n" ++
        "uniform vec2 texelSize[3];\n" ++
        "varying vec2 texcoord;\n" ++
        "\x2f\x2a RENDERTARGETS: 0,1 \x2a\x2f\n" ++
        "void main() {\n" ++
        "    vec4 base = texture2D(colortex0, texcoord) + texture2D(colortex2, texcoord) * 0.0;\n" ++
        "    float d = texture2D(depthtex0, texcoord).r;\n" ++
        "    float vis = evalShadow(vec3(texcoord, d));\n" ++
        "    float k = viewWidth + viewHeight + near + far + rainStrength + texelSize[0].x;\n" ++
        "    vec4 p = shadowProjection * (shadowModelView * vec4(normalMat * sunPosition, 1.0));\n" ++
        "    gl_FragData[0] = vec4(base.rgb * vis + p.rgb * (k * 0.0), 1.0);\n" ++
        "    gl_FragData[1] = vec4(d, vis, 0.0, 1.0);\n" ++
        "}\n";
    const p3 = "shaders/unsupported.fsh";
    const d3 =
        "#version 330 compatibility\n" ++
        "#extension GL_EXT_geometry_shader : enable\n" ++
        "void main() { gl_FragColor = vec4(1.0); }\n";

    const blob = p0 ++ d0 ++ p1 ++ d1 ++ p2 ++ d2 ++ p3 ++ d3;
    const off_p0: u32 = 0;
    const off_d0: u32 = off_p0 + @as(u32, p0.len);
    const off_p1: u32 = off_d0 + @as(u32, d0.len);
    const off_d1: u32 = off_p1 + @as(u32, p1.len);
    const off_p2: u32 = off_d1 + @as(u32, d1.len);
    const off_d2: u32 = off_p2 + @as(u32, p2.len);
    const off_p3: u32 = off_d2 + @as(u32, d2.len);
    const off_d3: u32 = off_p3 + @as(u32, p3.len);

    const files = [_]shader_exports.ShaderFileEntry{
        .{ .path_offset = off_p0, .path_len = @intCast(p0.len), .data_offset = off_d0, .data_len = @intCast(d0.len) },
        .{ .path_offset = off_p1, .path_len = @intCast(p1.len), .data_offset = off_d1, .data_len = @intCast(d1.len) },
        .{ .path_offset = off_p2, .path_len = @intCast(p2.len), .data_offset = off_d2, .data_len = @intCast(d2.len) },
        .{ .path_offset = off_p3, .path_len = @intCast(p3.len), .data_offset = off_d3, .data_len = @intCast(d3.len) },
    };

    var out_glsl: [8192]u8 = undefined;
    var out_len: u32 = 0;
    var directives: shader_exports.ShaderDirectives = undefined;
    var layout: ShaderProgramLayoutV4 = undefined;
    var uniforms: [32]ShaderUniformVar = undefined;
    var names_buf: [512]u8 = undefined;
    var stats: shader_exports.ShaderStats = undefined;

    var fsh_cfg: shader_exports.ShaderPreprocessConfig = .{
        .entry_file_index = 2,
        .stage_kind = @intFromEnum(shader_exports.ShaderStageKind.fragment),
        .max_include_depth = 32,
        .target_glsl_version = 450,
        .flags = shader_exports.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL | ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER,
        .fault_mode = @intFromEnum(shader_exports.ShaderFaultMode.none),
    };

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_shader_preprocess_glsl_v4(
            blob.ptr,
            @intCast(blob.len),
            &files,
            files.len,
            &fsh_cfg,
            &out_glsl,
            out_glsl.len,
            &out_len,
            &directives,
            &layout,
            &uniforms,
            uniforms.len,
            &names_buf,
            names_buf.len,
            &stats,
        ),
    );

    const fsh_src = out_glsl[0..out_len];
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "mat4 anvil_GbufferProjectionInverse;") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "mat4 anvil_ShadowModelViewProjection;") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "float anvil_ShadowBias;") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "uniform sampler2D shadowtex0;") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "sampler2DShadow") == null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "- anvil_ShadowBias ? 1.0 : 0.0") != null);

    try std.testing.expectEqual(@as(u32, 10), layout.uniform_var_count);
    try std.testing.expectEqual(@as(u32, 256), layout.pack_ubo_total_bytes);
    try std.testing.expectEqual(@as(u32, 0b0101), layout.sampled_colortex_mask);
    try std.testing.expectEqual(@as(u32, 0b0001), layout.sampled_depthtex_mask);
    try std.testing.expectEqual(@as(u32, 0b0001), layout.sampled_shadowtex_mask);
    try std.testing.expectEqual(@as(u32, 0), layout.unsupported_feature_flags);

    try std.testing.expectEqualStrings("sunPosition", names_buf[uniforms[0].name_offset .. uniforms[0].name_offset + uniforms[0].name_len]);
    try std.testing.expectEqual(@as(u32, 0), uniforms[0].std140_offset);
    try std.testing.expectEqual(@as(u32, 12), uniforms[0].std140_size);
    try std.testing.expectEqual(@as(u32, 12), uniforms[1].std140_offset);
    try std.testing.expectEqual(@as(u32, 4), uniforms[1].std140_size);
    try std.testing.expectEqual(@as(u32, 32), uniforms[6].std140_offset);
    try std.testing.expectEqual(@as(u32, 64), uniforms[6].std140_size);
    try std.testing.expectEqual(@as(u32, 96), uniforms[7].std140_offset);
    try std.testing.expectEqual(@as(u32, 64), uniforms[7].std140_size);
    try std.testing.expectEqual(@as(u32, 160), uniforms[8].std140_offset);
    try std.testing.expectEqual(@as(u32, 48), uniforms[8].std140_size);
    try std.testing.expectEqual(@as(u32, 208), uniforms[9].std140_offset);
    try std.testing.expectEqual(@as(u32, 48), uniforms[9].std140_size);
    try std.testing.expectEqual(@as(u32, 3), uniforms[9].array_count);

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.buffer_too_small),
        anvil_shader_preprocess_glsl_v4(blob.ptr, @intCast(blob.len), &files, files.len, &fsh_cfg, &out_glsl, out_glsl.len, &out_len, &directives, &layout, &uniforms, 4, &names_buf, names_buf.len, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.buffer_too_small),
        anvil_shader_preprocess_glsl_v4(blob.ptr, @intCast(blob.len), &files, files.len, &fsh_cfg, &out_glsl, out_glsl.len, &out_len, &directives, &layout, &uniforms, uniforms.len, &names_buf, 8, null),
    );
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.invalid_arg),
        anvil_shader_preprocess_glsl_v4(null, 16, &files, 1, &fsh_cfg, &out_glsl, 16, &out_len, &directives, &layout, null, 0, null, 0, null),
    );

    var vsh_cfg: shader_exports.ShaderPreprocessConfig = .{
        .entry_file_index = 1,
        .stage_kind = @intFromEnum(shader_exports.ShaderStageKind.vertex),
        .max_include_depth = 32,
        .target_glsl_version = 450,
        .flags = shader_exports.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL | ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS,
        .fault_mode = @intFromEnum(shader_exports.ShaderFaultMode.none),
    };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_shader_preprocess_glsl_v4(blob.ptr, @intCast(blob.len), &files, files.len, &vsh_cfg, &out_glsl, out_glsl.len, &out_len, &directives, &layout, null, 0, null, 0, null),
    );
    const vsh_src = out_glsl[0..out_len];
    try std.testing.expect(std.mem.indexOf(u8, vsh_src, "gl_VertexIndex") != null);
    try std.testing.expect(std.mem.indexOf(u8, vsh_src, ") in ") == null);

    var unsup_cfg = fsh_cfg;
    unsup_cfg.entry_file_index = 3;
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_shader_preprocess_glsl_v4(blob.ptr, @intCast(blob.len), &files, files.len, &unsup_cfg, &out_glsl, out_glsl.len, &out_len, &directives, &layout, null, 0, null, 0, null),
    );
    try std.testing.expect(layout.unsupported_feature_flags != 0);
}

test "shader_v4 handles SEUS conditionals, 160 uniforms, legacy varyings, shadow2DProj, and sequential DRAWBUFFERS" {
    const alloc = std.testing.allocator;

    const p_cfg = "shaders/lib/cfg.glsl";
    const d_cfg =
        "#define ENABLE_ACTIVE 1\r\n" ++
        "#define QUALITY 3\r\n" ++
        "#define TEMP_OFF 1\r\n" ++
        "#undef TEMP_OFF\r\n";

    var big_inc: std.ArrayList(u8) = .empty;
    defer big_inc.deinit(alloc);
    for (0..160) |idx| {
        var ubuf: [64]u8 = undefined;
        const uline = try std.fmt.bufPrint(&ubuf, "uniform float u_seus_{d};\n", .{idx});
        try big_inc.appendSlice(alloc, uline);
    }
    const pad_line = "float seus_pad_helper(float x) { return x * 1.0001 + 0.0002; }\n";
    while (big_inc.items.len < 205 * 1024) {
        try big_inc.appendSlice(alloc, pad_line);
    }

    const p_inc = "shaders/lib/big.glsl";
    const d_inc = big_inc.items;

    const p_vsh = "shaders/composite.vsh";
    const d_vsh =
        "#version 120\r\n" ++
        "#include \"/lib/cfg.glsl\"\r\n" ++
        "attribute vec4 mc_Entity, at_tangent;\r\n" ++
        "varying vec4 texcoord, lmcoord;\r\n" ++
        "void main() {\r\n" ++
        "    texcoord = gl_TextureMatrix[0] * gl_MultiTexCoord0 + mc_Entity * 0.0 + at_tangent * 0.0;\r\n" ++
        "    lmcoord = gl_MultiTexCoord1 + gl_MultiTexCoord2 * 0.0 + gl_MultiTexCoord3 * 0.0;\r\n" ++
        "    gl_TexCoord[0] = texcoord;\r\n" ++
        "    gl_Position = gl_ProjectionMatrixInverse * gl_ModelViewMatrixInverse * ftransform();\r\n" ++
        "}\r\n";

    const p_fsh = "shaders/composite.fsh";
    const d_fsh =
        "#version 120\r\n" ++
        "#include \"/lib/cfg.glsl\"\r\n" ++
        "#include \"/lib/big.glsl\"\r\n" ++
        "#if 0\r\n" ++
        "#include \"/lib/nonexistent_dead.glsl\"\r\n" ++
        "void deadPtgi() { imageStore(img0, ivec2(0), vec4(1.0)); }\r\n" ++
        "#endif\r\n" ++
        "#ifdef ENABLE_PTGI_COMPUTE\r\n" ++
        "#include \"/lib/missing_ptgi_compute.glsl\"\r\n" ++
        "layout(local_size_x = 8) in;\r\n" ++
        "#endif\r\n" ++
        "#ifdef TEMP_OFF\r\n" ++
        "void deadUndef() { EmitVertex(); }\r\n" ++
        "#endif\r\n" ++
        "#if defined(ENABLE_ACTIVE) && (QUALITY >= 2 && QUALITY < 5)\r\n" ++
        "uniform sampler2DShadow shadowtex0;\r\n" ++
        "#else\r\n" ++
        "#include \"/lib/also_missing.glsl\"\r\n" ++
        "#endif\r\n" ++
        "varying vec4 texcoord, lmcoord;\r\n" ++
        "\x2f\x2a DRAWBUFFERS:035 \x2a\x2f\r\n" ++
        "void main() {\r\n" ++
        "    float s = shadow2DProj(shadowtex0, vec4(gl_TexCoord[0].xy, 0.5, 1.0)).r;\r\n" ++
        "    float sl = shadow2DProjLod(shadowtex0, vec4(texcoord.xy, 0.5, 1.0), 0.0).r;\r\n" ++
        "    vec4 c = vec4(s + sl + u_seus_0 + u_seus_159, 0.0, 0.0, 1.0) + lmcoord * 0.0;\r\n" ++
        "    gl_FragData[0] = c;\r\n" ++
        "    gl_FragData[3] = c;\r\n" ++
        "    gl_FragData[5] = c;\r\n" ++
        "}\r\n";

    var blob: std.ArrayList(u8) = .empty;
    defer blob.deinit(alloc);

    var entries: [4]shader_exports.ShaderFileEntry = undefined;
    const items = [_]struct { p: []const u8, d: []const u8 }{
        .{ .p = p_cfg, .d = d_cfg },
        .{ .p = p_inc, .d = d_inc },
        .{ .p = p_vsh, .d = d_vsh },
        .{ .p = p_fsh, .d = d_fsh },
    };
    for (items, 0..) |it, i| {
        const p_off: u32 = @intCast(blob.items.len);
        try blob.appendSlice(alloc, it.p);
        const d_off: u32 = @intCast(blob.items.len);
        try blob.appendSlice(alloc, it.d);
        entries[i] = .{
            .path_offset = p_off,
            .path_len = @intCast(it.p.len),
            .data_offset = d_off,
            .data_len = @intCast(it.d.len),
        };
    }

    const out_glsl = try alloc.alloc(u8, 512 * 1024);
    defer alloc.free(out_glsl);
    const uniforms = try alloc.alloc(ShaderUniformVar, 512);
    defer alloc.free(uniforms);
    const names_buf = try alloc.alloc(u8, 16384);
    defer alloc.free(names_buf);

    var out_len: u32 = 0;
    var directives: shader_exports.ShaderDirectives = undefined;
    var layout: ShaderProgramLayoutV4 = undefined;
    var stats: shader_exports.ShaderStats = undefined;

    const fsh_cfg: shader_exports.ShaderPreprocessConfig = .{
        .entry_file_index = 3,
        .stage_kind = @intFromEnum(shader_exports.ShaderStageKind.fragment),
        .max_include_depth = 32,
        .target_glsl_version = 450,
        .flags = shader_exports.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL | ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER,
        .fault_mode = @intFromEnum(shader_exports.ShaderFaultMode.none),
    };

    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_shader_preprocess_glsl_v4(
            blob.items.ptr,
            @intCast(blob.items.len),
            &entries,
            entries.len,
            &fsh_cfg,
            out_glsl.ptr,
            @intCast(out_glsl.len),
            &out_len,
            &directives,
            &layout,
            uniforms.ptr,
            @intCast(uniforms.len),
            names_buf.ptr,
            @intCast(names_buf.len),
            &stats,
        ),
    );

    const fsh_src = out_glsl[0..out_len];
    try std.testing.expectEqual(@as(u32, 160), layout.uniform_var_count);
    try std.testing.expectEqual(@as(u32, 0), layout.unsupported_feature_flags);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "layout(location = 0) out vec4 anvil_fragData0;") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "layout(location = 1) out vec4 anvil_fragData3;") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "layout(location = 2) out vec4 anvil_fragData5;") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "anvil_shadow2DProj") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "anvil_shadow2DProjLod") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "layout(location = 0) in vec4 texcoord;") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "layout(location = 1) in vec4 lmcoord;") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "anvil_TexCoord[8]") != null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "deadPtgi") == null);
    try std.testing.expect(std.mem.indexOf(u8, fsh_src, "deadUndef") == null);
    try std.testing.expect(out_len > 200 * 1024);

    const vsh_cfg: shader_exports.ShaderPreprocessConfig = .{
        .entry_file_index = 2,
        .stage_kind = @intFromEnum(shader_exports.ShaderStageKind.vertex),
        .max_include_depth = 32,
        .target_glsl_version = 450,
        .flags = shader_exports.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL | ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER,
        .fault_mode = @intFromEnum(shader_exports.ShaderFaultMode.none),
    };
    try std.testing.expectEqual(
        @intFromEnum(abi.ErrorCode.ok),
        anvil_shader_preprocess_glsl_v4(
            blob.items.ptr,
            @intCast(blob.items.len),
            &entries,
            entries.len,
            &vsh_cfg,
            out_glsl.ptr,
            @intCast(out_glsl.len),
            &out_len,
            &directives,
            &layout,
            uniforms.ptr,
            @intCast(uniforms.len),
            names_buf.ptr,
            @intCast(names_buf.len),
            &stats,
        ),
    );
    const vsh_src = out_glsl[0..out_len];
    try std.testing.expect(std.mem.indexOf(u8, vsh_src, "layout(location = 5) in vec4 mc_Entity;") != null);
    try std.testing.expect(std.mem.indexOf(u8, vsh_src, "layout(location = 6) in vec4 at_tangent;") != null);
    try std.testing.expect(std.mem.indexOf(u8, vsh_src, "layout(location = 0) out vec4 texcoord;") != null);
    try std.testing.expect(std.mem.indexOf(u8, vsh_src, "layout(location = 1) out vec4 lmcoord;") != null);
    try std.testing.expect(std.mem.indexOf(u8, vsh_src, "anvil_TexCoord[8]") != null);
}

test {
    std.testing.refAllDecls(@This());
}
