const std = @import("std");

pub const FAULT_NONE: u32 = 0;
pub const FAULT_SKIP_INCLUDES: u32 = 1;
pub const FAULT_DROP_RENDERTARGETS: u32 = 2;
pub const FAULT_CULL_ALL_SHADOW_CASTERS: u32 = 3;

pub const STAGE_VERTEX: u32 = 0;
pub const STAGE_FRAGMENT: u32 = 1;

pub const FLAG_ADAPT_LEGACY_GLSL: u32 = 1;
pub const FLAG_DIRECTIVE_RENDERTARGETS: u32 = 1;
pub const FLAG_DIRECTIVE_DRAWBUFFERS: u32 = 2;
pub const FLAG_SHADOW_HW_FILTERING: u32 = 4;
pub const FLAG_LEGACY_LOWERED: u32 = 8;

pub const FileEntry = extern struct {
    path_offset: u32,
    path_len: u32,
    data_offset: u32,
    data_len: u32,
};

pub const PreprocessConfig = extern struct {
    entry_file_index: u32,
    stage_kind: u32,
    max_include_depth: u32,
    target_glsl_version: u32,
    flags: u32,
    fault_mode: u32,
};

pub const Directives = extern struct {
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

pub const PreprocessError = error{
    InvalidArg,
    BufferTooSmall,
    FallbackRequired,
};

pub const PreprocessResult = struct {
    out_len: u32,
    directives: Directives,
    bytes_scanned: u64,
    includes_expanded: u64,
};

const Vec16u8 = @Vector(16, u8);
const MAX_INCLUDE_STACK: usize = 64;
const MAX_UNIFORMS: usize = 128;

const OutWriter = struct {
    buf: []u8,
    pos: usize = 0,

    fn writeAll(self: *OutWriter, s: []const u8) PreprocessError!void {
        if (self.pos + s.len > self.buf.len) return error.BufferTooSmall;
        @memcpy(self.buf[self.pos .. self.pos + s.len], s);
        self.pos += s.len;
    }

    fn writeByte(self: *OutWriter, b: u8) PreprocessError!void {
        if (self.pos + 1 > self.buf.len) return error.BufferTooSmall;
        self.buf[self.pos] = b;
        self.pos += 1;
    }

    fn writeU32(self: *OutWriter, v: u32) PreprocessError!void {
        var tmp: [16]u8 = undefined;
        var val = v;
        var idx: usize = tmp.len;
        if (val == 0) {
            return self.writeByte('0');
        }
        while (val > 0) {
            idx -= 1;
            tmp[idx] = @intCast('0' + (val % 10));
            val /= 10;
        }
        return self.writeAll(tmp[idx..]);
    }
};

const UniformField = struct {
    type_name: []const u8,
    name: []const u8,
    array_suffix: []const u8,
};

const Pass1State = struct {
    fault_mode: u32,
    directives: Directives = std.mem.zeroes(Directives),
    saw_compatibility: bool = false,
    frag_outputs_mask: u8 = 0,
    bytes_scanned: u64 = 0,
    uniforms: [MAX_UNIFORMS]UniformField = undefined,
    uniform_count: usize = 0,
    uniform_arena: [4096]u8 = undefined,
    uniform_arena_pos: usize = 0,

    fn copyToArena(self: *Pass1State, s: []const u8) PreprocessError![]const u8 {
        if (s.len == 0) return s[0..0];
        if (self.uniform_arena_pos + s.len > self.uniform_arena.len) return error.FallbackRequired;
        const dst = self.uniform_arena[self.uniform_arena_pos .. self.uniform_arena_pos + s.len];
        @memcpy(dst, s);
        self.uniform_arena_pos += s.len;
        return dst;
    }

    fn addUniformIfAbsent(
        self: *Pass1State,
        type_raw: []const u8,
        name_raw: []const u8,
        arr_raw: []const u8,
    ) PreprocessError!void {
        const eff_name = if (std.mem.eql(u8, name_raw, "texture")) "anvil_sampler_texture" else name_raw;
        for (self.uniforms[0..self.uniform_count]) |existing| {
            if (std.mem.eql(u8, existing.name, eff_name)) return;
        }
        if (self.uniform_count >= MAX_UNIFORMS) return error.FallbackRequired;
        const t_saved = try self.copyToArena(type_raw);
        const n_saved = try self.copyToArena(eff_name);
        const a_saved = try self.copyToArena(arr_raw);
        self.uniforms[self.uniform_count] = .{
            .type_name = t_saved,
            .name = n_saved,
            .array_suffix = a_saved,
        };
        self.uniform_count += 1;
    }
};

const Pass2State = struct {
    stage_kind: u32,
    fault_mode: u32,
    do_adapt: bool,
    next_attr_location: u32 = 5,
    used_varying_mask: u32 = 0,
};

fn isDigit(b: u8) bool {
    return b >= '0' and b <= '9';
}

fn isIdentStart(b: u8) bool {
    return (b >= 'a' and b <= 'z') or (b >= 'A' and b <= 'Z') or b == '_';
}

fn isIdentPart(b: u8) bool {
    return isIdentStart(b) or isDigit(b);
}

fn isHorizontal(b: u8) bool {
    return b == ' ' or b == '\t';
}

fn isTrimSpace(b: u8) bool {
    return b == ' ' or b == '\t' or b == '\r';
}

fn skipHorizontal(s: []const u8, from: usize) usize {
    var i = from;
    while (i < s.len and isHorizontal(s[i])) : (i += 1) {}
    return i;
}

fn trimLeadingHorizontal(s: []const u8) []const u8 {
    return s[skipHorizontal(s, 0)..];
}

fn trimHorizontal(s: []const u8) []const u8 {
    var start: usize = 0;
    var end: usize = s.len;
    while (start < end and isTrimSpace(s[start])) : (start += 1) {}
    while (end > start and isTrimSpace(s[end - 1])) : (end -= 1) {}
    return s[start..end];
}

fn findFirstWhitespace(s: []const u8) ?usize {
    for (s, 0..) |b, idx| {
        if (b == ' ' or b == '\t') return idx;
    }
    return null;
}

fn startsWithKeyword(s: []const u8, kw: []const u8) bool {
    if (!std.mem.startsWith(u8, s, kw)) return false;
    return s.len == kw.len or !isIdentPart(s[kw.len]);
}

fn containsIdentifier(s: []const u8, kw: []const u8) bool {
    var pos: usize = 0;
    while (std.mem.indexOfPos(u8, s, pos, kw)) |idx| {
        const ok_before = (idx == 0) or !isIdentPart(s[idx - 1]);
        const end = idx + kw.len;
        const ok_after = (end == s.len) or !isIdentPart(s[end]);
        if (ok_before and ok_after) return true;
        pos = end;
    }
    return false;
}

fn findNextLineFeedSimd16(s: []const u8) ?usize {
    const nl_vec: Vec16u8 = @splat('\n');
    var i: usize = 0;
    while (i + 16 <= s.len) : (i += 16) {
        const chunk: Vec16u8 = s[i..][0..16].*;
        const mask: u16 = @bitCast(chunk == nl_vec);
        if (mask != 0) {
            return i + @ctz(mask);
        }
    }
    while (i < s.len) : (i += 1) {
        if (s[i] == '\n') return i;
    }
    return null;
}

fn countDelimiterHitsSimd16(s: []const u8) u64 {
    const slash_v: Vec16u8 = @splat(0x2f);
    const hash_v: Vec16u8 = @splat('#');
    const nl_v: Vec16u8 = @splat('\n');
    var acc: u64 = 0;
    var i: usize = 0;
    while (i + 16 <= s.len) : (i += 16) {
        const chunk: Vec16u8 = s[i..][0..16].*;
        const m = (chunk == slash_v) | (chunk == hash_v) | (chunk == nl_v);
        const bits: u16 = @bitCast(m);
        acc += @popCount(bits);
    }
    while (i < s.len) : (i += 1) {
        const b = s[i];
        if (b == 0x2f or b == '#' or b == '\n') acc += 1;
    }
    return acc;
}

fn nextPhysicalLine(src: []const u8, cursor: *usize) ?[]const u8 {
    if (cursor.* >= src.len) return null;
    const start = cursor.*;
    const rel_nl = findNextLineFeedSimd16(src[start..]);
    const end = if (rel_nl) |rel| start + rel else src.len;
    cursor.* = if (rel_nl != null) end + 1 else src.len;
    const clean_end = if (end > start and src[end - 1] == '\r') end - 1 else end;
    return src[start..clean_end];
}

pub fn canonicalizePath(raw: []const u8, out_buf: *[512]u8) ?[]const u8 {
    var seg_starts: [64]usize = undefined;
    var seg_lens: [64]usize = undefined;
    var seg_count: usize = 0;

    var tmp: [512]u8 = undefined;
    if (raw.len > tmp.len) return null;
    for (raw, 0..) |b, idx| {
        tmp[idx] = if (b == '\\') 0x2f else b;
    }
    const norm = tmp[0..raw.len];

    var start: usize = 0;
    while (start <= norm.len) {
        const rel_slash = std.mem.indexOfScalar(u8, norm[start..], 0x2f);
        const seg = if (rel_slash) |rel| norm[start .. start + rel] else norm[start..];
        if (seg.len > 0 and !std.mem.eql(u8, seg, ".")) {
            if (std.mem.eql(u8, seg, "..")) {
                if (seg_count == 0) return null;
                seg_count -= 1;
            } else {
                if (seg_count >= seg_starts.len) return null;
                seg_starts[seg_count] = @intFromPtr(seg.ptr) - @intFromPtr(norm.ptr);
                seg_lens[seg_count] = seg.len;
                seg_count += 1;
            }
        }
        if (rel_slash) |rel| {
            start += rel + 1;
        } else {
            break;
        }
    }

    if (seg_count == 0) {
        out_buf[0] = 0x2f;
        return out_buf[0..1];
    }

    var pos: usize = 0;
    for (0..seg_count) |idx| {
        const s_off = seg_starts[idx];
        const s_len = seg_lens[idx];
        if (pos + 1 + s_len > out_buf.len) return null;
        out_buf[pos] = 0x2f;
        pos += 1;
        @memcpy(out_buf[pos .. pos + s_len], norm[s_off .. s_off + s_len]);
        pos += s_len;
    }
    return out_buf[0..pos];
}

fn findCanonicalMatch(
    blob: []const u8,
    files: []const FileEntry,
    candidate: []const u8,
) ?u32 {
    var entry_buf: [512]u8 = undefined;
    for (files, 0..) |f, idx| {
        const raw_p = blob[f.path_offset .. f.path_offset + f.path_len];
        const canon_p = canonicalizePath(raw_p, &entry_buf) orelse continue;
        if (std.mem.eql(u8, canon_p, candidate)) {
            return @intCast(idx);
        }
    }
    return null;
}

fn resolveIncludeIndex(
    blob: []const u8,
    files: []const FileEntry,
    cur_canon_path: []const u8,
    raw_target: []const u8,
) ?u32 {
    const trimmed = trimHorizontal(raw_target);
    if (trimmed.len == 0 or trimmed.len > 480) return null;

    var target_norm_buf: [480]u8 = undefined;
    for (trimmed, 0..) |b, i| {
        target_norm_buf[i] = if (b == '\\') 0x2f else b;
    }
    const target = target_norm_buf[0..trimmed.len];

    var cand1_buf: [512]u8 = undefined;
    if (target[0] == 0x2f) {
        const cand1 = canonicalizePath(target, &cand1_buf) orelse return null;
        if (findCanonicalMatch(blob, files, cand1)) |hit| return hit;

        var cand2_buf: [512]u8 = undefined;
        var cand2: []const u8 = undefined;
        if (std.mem.eql(u8, cand1, "/shaders")) {
            cand2 = "/";
        } else if (std.mem.startsWith(u8, cand1, "/shaders/")) {
            cand2 = cand1["/shaders".len..];
        } else if (std.mem.eql(u8, cand1, "/")) {
            cand2 = "/shaders";
        } else {
            const prefix = "/shaders";
            if (prefix.len + cand1.len > cand2_buf.len) return null;
            @memcpy(cand2_buf[0..prefix.len], prefix);
            @memcpy(cand2_buf[prefix.len .. prefix.len + cand1.len], cand1);
            cand2 = cand2_buf[0 .. prefix.len + cand1.len];
        }
        return findCanonicalMatch(blob, files, cand2);
    }

    const last_slash = std.mem.lastIndexOfScalar(u8, cur_canon_path, 0x2f) orelse 0;
    const base_dir = if (last_slash == 0) "" else cur_canon_path[0..last_slash];
    var joined_buf: [512]u8 = undefined;
    if (base_dir.len + 1 + target.len > joined_buf.len) return null;
    @memcpy(joined_buf[0..base_dir.len], base_dir);
    joined_buf[base_dir.len] = 0x2f;
    @memcpy(joined_buf[base_dir.len + 1 .. base_dir.len + 1 + target.len], target);
    const cand = canonicalizePath(joined_buf[0 .. base_dir.len + 1 + target.len], &cand1_buf) orelse return null;
    return findCanonicalMatch(blob, files, cand);
}

fn parseIncludeTarget(after_kw: []const u8) ?[]const u8 {
    const s = trimHorizontal(after_kw);
    if (s.len < 3) return null;
    const open = s[0];
    const close: u8 = if (open == '"') '"' else if (open == '<') '>' else return null;
    const end = std.mem.indexOfScalarPos(u8, s, 1, close) orelse return null;
    if (end <= 1) return null;
    return s[1..end];
}

fn scanBlockCommentDirectives(comment_text: []const u8, state: *Pass1State) void {
    if (std.mem.indexOf(u8, comment_text, "RENDERTARGETS:")) |rt_idx| {
        if (state.fault_mode != FAULT_DROP_RENDERTARGETS) {
            var pos = rt_idx + "RENDERTARGETS:".len;
            var count: u32 = 0;
            var parsed: [8]u32 = [_]u32{0} ** 8;
            while (pos < comment_text.len and count < 8) {
                while (pos < comment_text.len and (comment_text[pos] == ' ' or comment_text[pos] == '\t' or comment_text[pos] == ',')) : (pos += 1) {}
                if (pos >= comment_text.len or !isDigit(comment_text[pos])) break;
                var val: u32 = 0;
                while (pos < comment_text.len and isDigit(comment_text[pos])) : (pos += 1) {
                    val = val * 10 + @as(u32, comment_text[pos] - '0');
                }
                parsed[count] = val;
                count += 1;
            }
            if (count > 0) {
                state.directives.drawbuffers_count = count;
                state.directives.rendertargets_mask = 0;
                for (0..8) |k| {
                    if (k < count) {
                        state.directives.render_targets[k] = @intCast(parsed[k] & 0xFF);
                        if (parsed[k] < 32) {
                            state.directives.rendertargets_mask |= (@as(u32, 1) << @intCast(parsed[k]));
                        }
                    } else {
                        state.directives.render_targets[k] = 0;
                    }
                }
                state.directives.directive_flags |= FLAG_DIRECTIVE_RENDERTARGETS;
            }
        }
    }

    if (std.mem.indexOf(u8, comment_text, "DRAWBUFFERS:")) |db_idx| {
        var pos = db_idx + "DRAWBUFFERS:".len;
        while (pos < comment_text.len and isHorizontal(comment_text[pos])) : (pos += 1) {}
        var count: u32 = 0;
        var parsed: [8]u8 = [_]u8{0} ** 8;
        while (pos < comment_text.len and count < 8 and isDigit(comment_text[pos])) : (pos += 1) {
            parsed[count] = comment_text[pos] - '0';
            count += 1;
        }
        if (count > 0) {
            state.directives.directive_flags |= FLAG_DIRECTIVE_DRAWBUFFERS;
            if ((state.directives.directive_flags & FLAG_DIRECTIVE_RENDERTARGETS) == 0) {
                state.directives.drawbuffers_count = count;
                state.directives.rendertargets_mask = 0;
                for (0..8) |k| {
                    if (k < count) {
                        state.directives.render_targets[k] = parsed[k];
                        state.directives.rendertargets_mask |= (@as(u32, 1) << @intCast(parsed[k]));
                    } else {
                        state.directives.render_targets[k] = 0;
                    }
                }
            }
        }
    }
}

fn stripCommentsAndScanDirectives(
    raw_line: []const u8,
    in_block: *bool,
    code_buf: *[8192]u8,
    pass1: ?*Pass1State,
) PreprocessError![]const u8 {
    const slash_v: Vec16u8 = @splat(0x2f);
    var code_len: usize = 0;
    var comment_start: usize = if (in_block.*) 0 else raw_line.len;
    var i: usize = 0;
    const n = raw_line.len;

    while (i < n) {
        if (in_block.*) {
            if (raw_line[i] == 0x2a and i + 1 < n and raw_line[i + 1] == 0x2f) {
                if (pass1) |st| {
                    scanBlockCommentDirectives(raw_line[comment_start..i], st);
                }
                in_block.* = false;
                if (code_len >= code_buf.len) return error.FallbackRequired;
                code_buf[code_len] = ' ';
                code_len += 1;
                i += 2;
            } else {
                i += 1;
            }
        } else {
            if (i + 16 <= n) {
                const chunk: Vec16u8 = raw_line[i..][0..16].*;
                const slash_mask: u16 = @bitCast(chunk == slash_v);
                if (slash_mask == 0) {
                    if (code_len + 16 > code_buf.len) return error.FallbackRequired;
                    @memcpy(code_buf[code_len .. code_len + 16], raw_line[i .. i + 16]);
                    code_len += 16;
                    i += 16;
                    continue;
                }
            }
            const c = raw_line[i];
            if (c == 0x2f and i + 1 < n and raw_line[i + 1] == 0x2f) {
                break;
            }
            if (c == 0x2f and i + 1 < n and raw_line[i + 1] == 0x2a) {
                in_block.* = true;
                i += 2;
                comment_start = i;
            } else {
                if (code_len >= code_buf.len) return error.FallbackRequired;
                code_buf[code_len] = c;
                code_len += 1;
                i += 1;
            }
        }
    }

    if (in_block.*) {
        if (pass1) |st| {
            if (comment_start < n) {
                scanBlockCommentDirectives(raw_line[comment_start..n], st);
            }
        }
    }
    return code_buf[0..code_len];
}

fn parseVersionDirective(rest: []const u8, state: *Pass1State) void {
    const s = trimLeadingHorizontal(rest);
    var i: usize = 0;
    var val: u32 = 0;
    while (i < s.len and isDigit(s[i])) : (i += 1) {
        val = val * 10 + @as(u32, s[i] - '0');
    }
    if (val > 0 and state.directives.detected_source_version == 0) {
        state.directives.detected_source_version = val;
    }
    const tail = trimHorizontal(s[i..]);
    if (containsIdentifier(tail, "compatibility")) {
        state.saw_compatibility = true;
    }
}

fn parseConstDirective(trimmed: []const u8, state: *Pass1State) void {
    if (!startsWithKeyword(trimmed, "const") or trimmed.len == 0 or trimmed[trimmed.len - 1] != ';') {
        return;
    }
    const body = trimHorizontal(trimmed[5 .. trimmed.len - 1]);
    const eq_idx = std.mem.indexOfScalar(u8, body, '=') orelse return;
    const lhs = trimHorizontal(body[0..eq_idx]);
    const rhs = trimHorizontal(body[eq_idx + 1 ..]);
    const sp = findFirstWhitespace(lhs) orelse return;
    const type_name = trimHorizontal(lhs[0..sp]);
    const var_name = trimHorizontal(lhs[sp + 1 ..]);

    if (std.mem.eql(u8, type_name, "int") and std.mem.eql(u8, var_name, "shadowMapResolution")) {
        if (std.fmt.parseUnsigned(u32, rhs, 10)) |res| {
            state.directives.shadow_map_resolution = res;
        } else |_| {}
    } else if (std.mem.eql(u8, type_name, "float")) {
        const num = if (rhs.len > 0 and (rhs[rhs.len - 1] == 'f' or rhs[rhs.len - 1] == 'F'))
            rhs[0 .. rhs.len - 1]
        else
            rhs;
        if (std.fmt.parseFloat(f32, num)) |fval| {
            const bits: u32 = @bitCast(fval);
            if (std.mem.eql(u8, var_name, "shadowDistance")) {
                state.directives.shadow_distance_f32_bits = bits;
            } else if (std.mem.eql(u8, var_name, "sunPathRotation")) {
                state.directives.sun_path_rotation_f32_bits = bits;
            } else if (std.mem.eql(u8, var_name, "ambientOcclusionLevel")) {
                state.directives.ambient_occlusion_level_f32_bits = bits;
            }
        } else |_| {}
    } else if (std.mem.eql(u8, type_name, "bool") and std.mem.eql(u8, var_name, "shadowHardwareFiltering")) {
        if (std.mem.eql(u8, rhs, "true")) {
            state.directives.directive_flags |= FLAG_SHADOW_HW_FILTERING;
        } else if (std.mem.eql(u8, rhs, "false")) {
            state.directives.directive_flags &= ~FLAG_SHADOW_HW_FILTERING;
        }
    }
}

fn stripPrecisionQualifier(s: []const u8) []const u8 {
    if (startsWithKeyword(s, "highp")) return trimHorizontal(s[5..]);
    if (startsWithKeyword(s, "mediump")) return trimHorizontal(s[7..]);
    if (startsWithKeyword(s, "lowp")) return trimHorizontal(s[4..]);
    return s;
}

fn isOpaqueGlslType(t: []const u8) bool {
    return std.mem.startsWith(u8, t, "sampler") or
        std.mem.startsWith(u8, t, "isampler") or
        std.mem.startsWith(u8, t, "usampler") or
        std.mem.startsWith(u8, t, "image") or
        std.mem.startsWith(u8, t, "iimage") or
        std.mem.startsWith(u8, t, "uimage") or
        std.mem.eql(u8, t, "atomic_uint") or
        std.mem.startsWith(u8, t, "subpassInput");
}

fn collectLooseUniforms(trimmed: []const u8, state: *Pass1State) PreprocessError!void {
    if (!startsWithKeyword(trimmed, "uniform") or trimmed[trimmed.len - 1] != ';' or std.mem.indexOfScalar(u8, trimmed, '{') != null) {
        return;
    }
    var rest = trimHorizontal(trimmed[7 .. trimmed.len - 1]);
    rest = stripPrecisionQualifier(rest);
    const sp = findFirstWhitespace(rest) orelse return;
    const type_name = rest[0..sp];
    if (isOpaqueGlslType(type_name)) return;

    const decls = rest[sp + 1 ..];
    var start: usize = 0;
    var bracket_depth: i32 = 0;
    var paren_depth: i32 = 0;
    var i: usize = 0;
    while (i <= decls.len) : (i += 1) {
        const ch: u8 = if (i < decls.len) decls[i] else ',';
        if (ch == '[') {
            bracket_depth += 1;
        } else if (ch == ']') {
            bracket_depth -= 1;
        } else if (ch == '(') {
            paren_depth += 1;
        } else if (ch == ')') {
            paren_depth -= 1;
        } else if (ch == ',' and bracket_depth == 0 and paren_depth == 0) {
            var item = trimHorizontal(decls[start..i]);
            if (std.mem.indexOfScalar(u8, item, '=')) |eq| {
                item = trimHorizontal(item[0..eq]);
            }
            if (item.len > 0) {
                if (std.mem.indexOfScalar(u8, item, '[')) |br| {
                    const name = trimHorizontal(item[0..br]);
                    const arr = trimHorizontal(item[br..]);
                    try state.addUniformIfAbsent(type_name, name, arr);
                } else {
                    try state.addUniformIfAbsent(type_name, item, "");
                }
            }
            start = i + 1;
        }
    }
}

fn scanFragOutputs(trimmed: []const u8, state: *Pass1State) void {
    var i: usize = 0;
    while (i < trimmed.len) {
        if (isIdentStart(trimmed[i])) {
            const start = i;
            i += 1;
            while (i < trimmed.len and isIdentPart(trimmed[i])) : (i += 1) {}
            const ident = trimmed[start..i];
            if (std.mem.eql(u8, ident, "gl_FragColor")) {
                state.frag_outputs_mask |= 1;
            } else if (std.mem.eql(u8, ident, "gl_FragData")) {
                const j = skipHorizontal(trimmed, i);
                if (j < trimmed.len and trimmed[j] == '[') {
                    const d_pos = skipHorizontal(trimmed, j + 1);
                    if (d_pos < trimmed.len and trimmed[d_pos] >= '0' and trimmed[d_pos] <= '7') {
                        const slot: u3 = @intCast(trimmed[d_pos] - '0');
                        const k = skipHorizontal(trimmed, d_pos + 1);
                        if (k < trimmed.len and trimmed[k] == ']') {
                            state.frag_outputs_mask |= (@as(u8, 1) << slot);
                            i = k + 1;
                        }
                    }
                }
            }
        } else {
            i += 1;
        }
    }
}

fn stackContains(stack: []const u32, needle: u32) bool {
    for (stack) |v| {
        if (v == needle) return true;
    }
    return false;
}

fn walkPass1(
    blob: []const u8,
    files: []const FileEntry,
    file_index: u32,
    depth: u32,
    max_depth: u32,
    active_stack: *[MAX_INCLUDE_STACK]u32,
    active_len: usize,
    state: *Pass1State,
) PreprocessError!void {
    const entry = files[file_index];
    var cur_canon_buf: [512]u8 = undefined;
    const cur_canon = canonicalizePath(blob[entry.path_offset .. entry.path_offset + entry.path_len], &cur_canon_buf) orelse
        return error.InvalidArg;

    const content = blob[entry.data_offset .. entry.data_offset + entry.data_len];
    _ = countDelimiterHitsSimd16(content);
    state.bytes_scanned += content.len;

    var cursor: usize = 0;
    var in_block = false;
    var code_buf: [8192]u8 = undefined;

    while (nextPhysicalLine(content, &cursor)) |raw_line| {
        const stripped = try stripCommentsAndScanDirectives(raw_line, &in_block, &code_buf, state);
        const trimmed = trimHorizontal(stripped);
        if (trimmed.len == 0) continue;

        if (trimmed[0] == '#') {
            const after_hash = trimLeadingHorizontal(trimmed[1..]);
            if (startsWithKeyword(after_hash, "include")) {
                const inc_target = parseIncludeTarget(after_hash[7..]) orelse return error.InvalidArg;
                if (state.fault_mode == FAULT_SKIP_INCLUDES) continue;

                const target_idx = resolveIncludeIndex(blob, files, cur_canon, inc_target) orelse
                    return error.FallbackRequired;
                if (stackContains(active_stack[0..active_len], target_idx) or depth + 1 > max_depth or active_len >= MAX_INCLUDE_STACK) {
                    return error.InvalidArg;
                }
                state.directives.includes_resolved += 1;
                active_stack[active_len] = target_idx;
                try walkPass1(blob, files, target_idx, depth + 1, max_depth, active_stack, active_len + 1, state);
                continue;
            }
            if (startsWithKeyword(after_hash, "version")) {
                parseVersionDirective(after_hash[7..], state);
                continue;
            }
            continue;
        }

        parseConstDirective(trimmed, state);
        try collectLooseUniforms(trimmed, state);
        scanFragOutputs(trimmed, state);
    }
}

fn prevNonSpaceChar(s: []const u8, idx: usize) u8 {
    var k = idx;
    while (k > 0 and isHorizontal(s[k - 1])) : (k -= 1) {}
    return if (k > 0) s[k - 1] else 0;
}

fn writeRewrittenExpressions(out: *OutWriter, line: []const u8) PreprocessError!void {
    var i: usize = 0;
    const n = line.len;
    while (i < n) {
        const c = line[i];
        if (isIdentStart(c)) {
            const preceded_by_dot = (prevNonSpaceChar(line, i) == '.');
            const start = i;
            i += 1;
            while (i < n and isIdentPart(line[i])) : (i += 1) {}
            const ident = line[start..i];
            const after_sp = skipHorizontal(line, i);
            const followed_by_call = (after_sp < n and line[after_sp] == '(');

            if (std.mem.eql(u8, ident, "gl_FragColor")) {
                try out.writeAll("anvil_fragData0");
                continue;
            }
            if (std.mem.eql(u8, ident, "gl_FragData")) {
                if (after_sp < n and line[after_sp] == '[') {
                    const d_pos = skipHorizontal(line, after_sp + 1);
                    if (d_pos < n and line[d_pos] >= '0' and line[d_pos] <= '7') {
                        const close_pos = skipHorizontal(line, d_pos + 1);
                        if (close_pos < n and line[close_pos] == ']') {
                            try out.writeAll("anvil_fragData");
                            try out.writeByte(line[d_pos]);
                            i = close_pos + 1;
                            continue;
                        }
                    }
                }
            }
            if (!preceded_by_dot and followed_by_call) {
                if (std.mem.eql(u8, ident, "texture2D") or std.mem.eql(u8, ident, "texture3D") or std.mem.eql(u8, ident, "textureCube")) {
                    try out.writeAll("texture");
                    continue;
                }
                if (std.mem.eql(u8, ident, "texture2DLod") or std.mem.eql(u8, ident, "texture3DLod") or std.mem.eql(u8, ident, "textureCubeLod")) {
                    try out.writeAll("textureLod");
                    continue;
                }
                if (std.mem.eql(u8, ident, "texture2DProj")) {
                    try out.writeAll("textureProj");
                    continue;
                }
                if (std.mem.eql(u8, ident, "shadow2D")) {
                    try out.writeAll("anvil_shadow2D");
                    continue;
                }
                if (std.mem.eql(u8, ident, "shadow2DLod")) {
                    try out.writeAll("anvil_shadow2DLod");
                    continue;
                }
            }
            if (!preceded_by_dot and !followed_by_call and std.mem.eql(u8, ident, "texture")) {
                try out.writeAll("anvil_sampler_texture");
                continue;
            }
            try out.writeAll(ident);
        } else {
            try out.writeByte(c);
            i += 1;
        }
    }
}

fn locationSlotsForType(t: []const u8) u32 {
    if (std.mem.eql(u8, t, "mat4") or std.mem.eql(u8, t, "mat4x4") or std.mem.eql(u8, t, "dmat4")) return 4;
    if (std.mem.eql(u8, t, "mat3") or std.mem.eql(u8, t, "mat3x3") or std.mem.eql(u8, t, "mat3x4") or std.mem.eql(u8, t, "dmat3")) return 3;
    if (std.mem.eql(u8, t, "mat2") or std.mem.eql(u8, t, "mat2x2") or std.mem.eql(u8, t, "mat2x3") or std.mem.eql(u8, t, "mat2x4") or std.mem.eql(u8, t, "dmat2")) return 2;
    return 1;
}

fn fnv1a32(s: []const u8) u32 {
    var h: u32 = 0x811c9dc5;
    for (s) |b| {
        h ^= @as(u32, b);
        h *%= 0x01000193;
    }
    return h;
}

fn assignVaryingLocation(name: []const u8, slots: u32, state: *Pass2State) u32 {
    const preferred: u32 = if (std.mem.eql(u8, name, "texcoord") or std.mem.eql(u8, name, "vTexCoord"))
        0
    else if (std.mem.eql(u8, name, "lmcoord") or std.mem.eql(u8, name, "vLmCoord"))
        1
    else if (std.mem.eql(u8, name, "color") or std.mem.eql(u8, name, "glcolor") or std.mem.eql(u8, name, "vColor"))
        2
    else if (std.mem.eql(u8, name, "normal") or std.mem.eql(u8, name, "vNormal"))
        3
    else if (std.mem.eql(u8, name, "tangent") or std.mem.eql(u8, name, "vTangent"))
        4
    else if (std.mem.eql(u8, name, "binormal"))
        5
    else if (std.mem.eql(u8, name, "viewVector"))
        6
    else if (std.mem.eql(u8, name, "worldPos"))
        7
    else
        8 + (fnv1a32(name) % 8);

    const slot_mask_base: u32 = (@as(u32, 1) << @intCast(slots)) - 1;
    var probe: u32 = 0;
    while (probe < 16) : (probe += 1) {
        const cand = (preferred + probe) & 15;
        if (cand + slots > 16) continue;
        const needed: u32 = slot_mask_base << @intCast(cand);
        if ((state.used_varying_mask & needed) == 0) {
            state.used_varying_mask |= needed;
            return cand;
        }
    }
    return preferred & 15;
}

fn tryRewriteUniformLine(trimmed: []const u8, out: *OutWriter) PreprocessError!bool {
    if (!startsWithKeyword(trimmed, "uniform") or trimmed[trimmed.len - 1] != ';' or std.mem.indexOfScalar(u8, trimmed, '{') != null) {
        return false;
    }
    var rest = trimHorizontal(trimmed[7 .. trimmed.len - 1]);
    rest = stripPrecisionQualifier(rest);
    const sp = findFirstWhitespace(rest) orelse return false;
    const type_name = rest[0..sp];
    if (!isOpaqueGlslType(type_name)) {
        return true;
    }
    const decls = trimHorizontal(rest[sp + 1 ..]);
    try out.writeAll("uniform ");
    try out.writeAll(type_name);
    try out.writeByte(' ');
    try writeRewrittenExpressions(out, decls);
    try out.writeAll(";\n");
    return true;
}

fn tryRewriteAttributeLine(trimmed: []const u8, state: *Pass2State, out: *OutWriter) PreprocessError!bool {
    if (!startsWithKeyword(trimmed, "attribute") or trimmed[trimmed.len - 1] != ';') {
        return false;
    }
    var rest = trimHorizontal(trimmed[9 .. trimmed.len - 1]);
    rest = stripPrecisionQualifier(rest);
    const sp = findFirstWhitespace(rest) orelse return false;
    const type_name = rest[0..sp];
    var decl = trimHorizontal(rest[sp + 1 ..]);
    if (std.mem.indexOfScalar(u8, decl, '=')) |eq| {
        decl = trimHorizontal(decl[0..eq]);
    }
    const loc = state.next_attr_location;
    state.next_attr_location += locationSlotsForType(type_name);
    try out.writeAll("layout(location = ");
    try out.writeU32(loc);
    try out.writeAll(") in ");
    try out.writeAll(type_name);
    try out.writeByte(' ');
    try writeRewrittenExpressions(out, decl);
    try out.writeAll(";\n");
    return true;
}

fn tryRewriteVaryingLine(trimmed: []const u8, state: *Pass2State, out: *OutWriter) PreprocessError!bool {
    if (trimmed[trimmed.len - 1] != ';') return false;
    const body = trimHorizontal(trimmed[0 .. trimmed.len - 1]);
    var quals_buf: [64]u8 = undefined;
    var quals_len: usize = 0;
    var cursor = body;

    while (true) {
        const sp = findFirstWhitespace(cursor) orelse return false;
        const word = cursor[0..sp];
        if (std.mem.eql(u8, word, "varying")) {
            cursor = trimHorizontal(cursor[sp + 1 ..]);
            break;
        }
        if (std.mem.eql(u8, word, "flat") or std.mem.eql(u8, word, "noperspective") or std.mem.eql(u8, word, "smooth") or std.mem.eql(u8, word, "centroid")) {
            if (quals_len > 0) {
                if (quals_len + 1 > quals_buf.len) return false;
                quals_buf[quals_len] = ' ';
                quals_len += 1;
            }
            if (quals_len + word.len > quals_buf.len) return false;
            @memcpy(quals_buf[quals_len .. quals_len + word.len], word);
            quals_len += word.len;
            cursor = trimHorizontal(cursor[sp + 1 ..]);
        } else {
            return false;
        }
    }

    cursor = stripPrecisionQualifier(cursor);
    const sp = findFirstWhitespace(cursor) orelse return false;
    const type_name = cursor[0..sp];
    const decl = trimHorizontal(cursor[sp + 1 ..]);
    const var_name = if (std.mem.indexOfScalar(u8, decl, '[')) |br| trimHorizontal(decl[0..br]) else decl;
    const slots = locationSlotsForType(type_name);
    const loc = assignVaryingLocation(var_name, slots, state);
    const dir = if (state.stage_kind == STAGE_VERTEX) "out" else "in";

    try out.writeAll("layout(location = ");
    try out.writeU32(loc);
    try out.writeAll(") ");
    if (quals_len > 0) {
        try out.writeAll(quals_buf[0..quals_len]);
        try out.writeByte(' ');
    }
    try out.writeAll(dir);
    try out.writeByte(' ');
    try out.writeAll(type_name);
    try out.writeByte(' ');
    try writeRewrittenExpressions(out, decl);
    try out.writeAll(";\n");
    return true;
}

fn emitAdaptedHeader(
    out: *OutWriter,
    target_version: u32,
    stage_kind: u32,
    frag_outputs_mask: u8,
    uniforms: []const UniformField,
) PreprocessError!void {
    try out.writeAll("#version ");
    try out.writeU32(target_version);
    try out.writeByte('\n');
    try out.writeAll(
        "layout(std140, binding = 0) uniform AnvilIrisBuiltins {\n" ++
            "    mat4 anvil_ModelViewMatrix;\n" ++
            "    mat4 anvil_ProjectionMatrix;\n" ++
            "    mat4 anvil_ModelViewProjectionMatrix;\n" ++
            "    mat3 anvil_NormalMatrix;\n" ++
            "    vec4 anvil_ChunkOffset;\n" ++
            "    vec3 anvil_CameraPosition;\n" ++
            "    float anvil_FrameTimeCounter;\n" ++
            "};\n" ++
            "#define gl_ModelViewMatrix anvil_ModelViewMatrix\n" ++
            "#define gl_ProjectionMatrix anvil_ProjectionMatrix\n" ++
            "#define gl_ModelViewProjectionMatrix anvil_ModelViewProjectionMatrix\n" ++
            "#define gl_NormalMatrix anvil_NormalMatrix\n" ++
            "vec4 anvil_shadow2D(sampler2DShadow s, vec3 c) { return vec4(texture(s, c)); }\n" ++
            "vec4 anvil_shadow2DLod(sampler2DShadow s, vec3 c, float l) { return vec4(textureLod(s, c, l)); }\n",
    );

    if (stage_kind == STAGE_VERTEX) {
        try out.writeAll(
            "layout(location = 0) in vec4 anvil_in_Position;\n" ++
                "layout(location = 1) in vec4 anvil_in_Color;\n" ++
                "layout(location = 2) in vec3 anvil_in_Normal;\n" ++
                "layout(location = 3) in vec4 anvil_in_TexCoord0;\n" ++
                "layout(location = 4) in vec4 anvil_in_TexCoord1;\n" ++
                "#define gl_Vertex anvil_in_Position\n" ++
                "#define gl_Color anvil_in_Color\n" ++
                "#define gl_Normal anvil_in_Normal\n" ++
                "#define gl_MultiTexCoord0 anvil_in_TexCoord0\n" ++
                "#define gl_MultiTexCoord1 anvil_in_TexCoord1\n" ++
                "#define ftransform() (anvil_ModelViewProjectionMatrix * anvil_in_Position)\n",
        );
    } else {
        try out.writeAll("#define gl_Color vec4(1.0, 1.0, 1.0, 1.0)\n");
        var k: u32 = 0;
        while (k < 8) : (k += 1) {
            if ((frag_outputs_mask & (@as(u8, 1) << @intCast(k))) != 0) {
                try out.writeAll("layout(location = ");
                try out.writeU32(k);
                try out.writeAll(") out vec4 anvil_fragData");
                try out.writeU32(k);
                try out.writeAll(";\n");
            }
        }
    }

    if (uniforms.len > 0) {
        try out.writeAll("layout(std140, binding = 1) uniform AnvilPackUniforms {\n");
        for (uniforms) |uf| {
            try out.writeAll("    ");
            try out.writeAll(uf.type_name);
            try out.writeByte(' ');
            try out.writeAll(uf.name);
            try out.writeAll(uf.array_suffix);
            try out.writeAll(";\n");
        }
        try out.writeAll("};\n");
    }
}

fn walkPass2(
    blob: []const u8,
    files: []const FileEntry,
    file_index: u32,
    depth: u32,
    max_depth: u32,
    active_stack: *[MAX_INCLUDE_STACK]u32,
    active_len: usize,
    state: *Pass2State,
    out: *OutWriter,
) PreprocessError!void {
    const entry = files[file_index];
    var cur_canon_buf: [512]u8 = undefined;
    const cur_canon = canonicalizePath(blob[entry.path_offset .. entry.path_offset + entry.path_len], &cur_canon_buf) orelse
        return error.InvalidArg;

    const content = blob[entry.data_offset .. entry.data_offset + entry.data_len];
    var cursor: usize = 0;
    var in_block = false;
    var code_buf: [8192]u8 = undefined;

    while (nextPhysicalLine(content, &cursor)) |raw_line| {
        const stripped = try stripCommentsAndScanDirectives(raw_line, &in_block, &code_buf, null);
        const trimmed = trimHorizontal(stripped);

        if (trimmed.len > 0 and trimmed[0] == '#') {
            const after_hash = trimLeadingHorizontal(trimmed[1..]);
            if (startsWithKeyword(after_hash, "include")) {
                const inc_target = parseIncludeTarget(after_hash[7..]) orelse return error.InvalidArg;
                if (state.fault_mode == FAULT_SKIP_INCLUDES) continue;

                const target_idx = resolveIncludeIndex(blob, files, cur_canon, inc_target) orelse
                    return error.FallbackRequired;
                if (stackContains(active_stack[0..active_len], target_idx) or depth + 1 > max_depth or active_len >= MAX_INCLUDE_STACK) {
                    return error.InvalidArg;
                }
                active_stack[active_len] = target_idx;
                try walkPass2(blob, files, target_idx, depth + 1, max_depth, active_stack, active_len + 1, state, out);
                continue;
            }
            if (startsWithKeyword(after_hash, "version")) {
                if (!state.do_adapt) {
                    try out.writeAll(raw_line);
                    try out.writeByte('\n');
                }
                continue;
            }
            if (state.do_adapt) {
                try writeRewrittenExpressions(out, trimmed);
                try out.writeByte('\n');
            } else {
                try out.writeAll(raw_line);
                try out.writeByte('\n');
            }
            continue;
        }

        if (!state.do_adapt) {
            try out.writeAll(raw_line);
            try out.writeByte('\n');
            continue;
        }

        if (trimmed.len == 0) continue;

        if (try tryRewriteUniformLine(trimmed, out)) continue;
        if (try tryRewriteAttributeLine(trimmed, state, out)) continue;
        if (try tryRewriteVaryingLine(trimmed, state, out)) continue;

        try writeRewrittenExpressions(out, trimmed);
        try out.writeByte('\n');
    }
}

pub fn preprocessGlsl(
    blob: []const u8,
    files: []const FileEntry,
    cfg: PreprocessConfig,
    out_glsl: []u8,
) PreprocessError!PreprocessResult {
    if (files.len == 0 or cfg.entry_file_index >= files.len) {
        return error.InvalidArg;
    }
    if (cfg.stage_kind > STAGE_FRAGMENT or cfg.fault_mode > FAULT_CULL_ALL_SHADOW_CASTERS) {
        return error.InvalidArg;
    }

    var check_buf: [512]u8 = undefined;
    for (files) |f| {
        const p_end: u64 = @as(u64, f.path_offset) + @as(u64, f.path_len);
        const d_end: u64 = @as(u64, f.data_offset) + @as(u64, f.data_len);
        if (p_end > blob.len or d_end > blob.len) return error.InvalidArg;
        if (f.path_len > 0) {
            if (canonicalizePath(blob[f.path_offset .. f.path_offset + f.path_len], &check_buf) == null) {
                return error.InvalidArg;
            }
        }
    }

    if (files[cfg.entry_file_index].path_len == 0) {
        return error.FallbackRequired;
    }

    const eff_max_depth: u32 = if (cfg.max_include_depth == 0)
        32
    else
        @min(cfg.max_include_depth, @as(u32, MAX_INCLUDE_STACK - 1));

    var pass1: Pass1State = .{ .fault_mode = cfg.fault_mode };
    var active_stack: [MAX_INCLUDE_STACK]u32 = undefined;
    active_stack[0] = cfg.entry_file_index;
    try walkPass1(blob, files, cfg.entry_file_index, 0, eff_max_depth, &active_stack, 1, &pass1);

    const ver = pass1.directives.detected_source_version;
    const is_legacy = pass1.saw_compatibility or
        ver == 0 or ver == 110 or ver == 120 or ver == 130 or ver == 140 or ver == 150 or ver == 330;
    const do_adapt = ((cfg.flags & FLAG_ADAPT_LEGACY_GLSL) != 0) and is_legacy;
    if (do_adapt) {
        pass1.directives.directive_flags |= FLAG_LEGACY_LOWERED;
    }

    var writer: OutWriter = .{ .buf = out_glsl };
    if (do_adapt) {
        const target_ver: u32 = if (cfg.target_glsl_version == 0) 450 else cfg.target_glsl_version;
        try emitAdaptedHeader(
            &writer,
            target_ver,
            cfg.stage_kind,
            pass1.frag_outputs_mask,
            pass1.uniforms[0..pass1.uniform_count],
        );
    }

    var pass2: Pass2State = .{
        .stage_kind = cfg.stage_kind,
        .fault_mode = cfg.fault_mode,
        .do_adapt = do_adapt,
    };
    active_stack[0] = cfg.entry_file_index;
    try walkPass2(blob, files, cfg.entry_file_index, 0, eff_max_depth, &active_stack, 1, &pass2, &writer);

    return .{
        .out_len = @intCast(writer.pos),
        .directives = pass1.directives,
        .bytes_scanned = pass1.bytes_scanned,
        .includes_expanded = pass1.directives.includes_resolved,
    };
}
