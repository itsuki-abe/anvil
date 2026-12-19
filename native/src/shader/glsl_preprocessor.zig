const std = @import("std");

const FAULT_NONE: u32 = 0;
const FAULT_SKIP_INCLUDES: u32 = 1;
const FAULT_DROP_RENDERTARGETS: u32 = 2;
const FAULT_CULL_ALL_SHADOW_CASTERS: u32 = 3;

const STAGE_VERTEX: u32 = 0;
const STAGE_FRAGMENT: u32 = 1;

const FLAG_ADAPT_LEGACY_GLSL: u32 = 1;
const FLAG_DIRECTIVE_RENDERTARGETS: u32 = 1;
const FLAG_DIRECTIVE_DRAWBUFFERS: u32 = 2;
const FLAG_SHADOW_HW_FILTERING: u32 = 4;
const FLAG_LEGACY_LOWERED: u32 = 8;

const FLAG_V4_FULLSCREEN_PASS: u32 = 256;
const FLAG_V4_LOWER_SHADOW_SAMPLER: u32 = 512;
const FLAG_V4_PULLED_TERRAIN_PASS: u32 = 1024;

const GLSL_TYPE_UNKNOWN: u32 = 0;
const GLSL_TYPE_FLOAT: u32 = 1;
const GLSL_TYPE_VEC2: u32 = 2;
const GLSL_TYPE_VEC3: u32 = 3;
const GLSL_TYPE_VEC4: u32 = 4;
const GLSL_TYPE_INT: u32 = 5;
const GLSL_TYPE_IVEC2: u32 = 6;
const GLSL_TYPE_IVEC3: u32 = 7;
const GLSL_TYPE_IVEC4: u32 = 8;
const GLSL_TYPE_UINT: u32 = 9;
const GLSL_TYPE_UVEC2: u32 = 10;
const GLSL_TYPE_UVEC3: u32 = 11;
const GLSL_TYPE_UVEC4: u32 = 12;
const GLSL_TYPE_BOOL: u32 = 13;
const GLSL_TYPE_BVEC2: u32 = 14;
const GLSL_TYPE_BVEC3: u32 = 15;
const GLSL_TYPE_BVEC4: u32 = 16;
const GLSL_TYPE_MAT2: u32 = 17;
const GLSL_TYPE_MAT3: u32 = 18;
const GLSL_TYPE_MAT4: u32 = 19;

const UNSUPPORTED_GEOMETRY: u32 = 1;
const UNSUPPORTED_TESSELLATION: u32 = 2;
const UNSUPPORTED_COMPUTE: u32 = 4;
const UNSUPPORTED_EXT: u32 = 8;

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

pub const UniformVarV4 = extern struct {
    name_offset: u32,
    name_len: u32,
    glsl_type_id: u32,
    std140_offset: u32,
    std140_size: u32,
    array_count: u32,
};

pub const ProgramLayoutV4 = extern struct {
    pack_ubo_total_bytes: u32,
    uniform_var_count: u32,
    sampled_colortex_mask: u32,
    sampled_depthtex_mask: u32,
    sampled_shadowtex_mask: u32,
    unsupported_feature_flags: u32,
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

pub const PreprocessResultV4 = struct {
    out_len: u32,
    directives: Directives,
    layout: ProgramLayoutV4,
    bytes_scanned: u64,
    includes_expanded: u64,
};

const Vec16u8 = @Vector(16, u8);
const MAX_INCLUDE_STACK: usize = 64;
const MAX_UNIFORMS: usize = 512;
const MAX_MACROS: usize = 512;
const MACRO_ARENA_BYTES: usize = 16384;
const MAX_COND_DEPTH: usize = 64;

const MacroEntry = struct {
    name: []const u8,
    value: []const u8,
    has_params: bool,
    defined: bool,
};

const CondFrame = struct {
    parent_active: bool,
    branch_taken: bool,
    current_active: bool,
    saw_else: bool,
};

const MacroTable = struct {
    entries: [MAX_MACROS]MacroEntry = undefined,
    count: usize = 0,
    arena: [MACRO_ARENA_BYTES]u8 = undefined,
    arena_pos: usize = 0,

    fn copy(self: *MacroTable, s: []const u8) []const u8 {
        if (s.len == 0) return s[0..0];
        if (self.arena_pos + s.len > self.arena.len) return s[0..0];
        const dst = self.arena[self.arena_pos .. self.arena_pos + s.len];
        @memcpy(dst, s);
        self.arena_pos += s.len;
        return dst;
    }

    fn define(self: *MacroTable, name: []const u8, value: []const u8, has_params: bool) void {
        if (name.len == 0) return;
        for (self.entries[0..self.count]) |*e| {
            if (std.mem.eql(u8, e.name, name)) {
                if (value.len <= self.arena.len - self.arena_pos or value.len == 0) {
                    e.value = self.copy(value);
                } else {
                    e.value = "";
                }
                e.has_params = has_params;
                e.defined = true;
                return;
            }
        }
        if (self.count >= MAX_MACROS) return;
        if (self.arena_pos + name.len > self.arena.len) return;
        const saved_name = self.copy(name);
        const saved_val = if (self.arena_pos + value.len <= self.arena.len) self.copy(value) else "";
        self.entries[self.count] = .{
            .name = saved_name,
            .value = saved_val,
            .has_params = has_params,
            .defined = true,
        };
        self.count += 1;
    }

    fn undef(self: *MacroTable, name: []const u8) void {
        for (self.entries[0..self.count]) |*e| {
            if (std.mem.eql(u8, e.name, name)) {
                e.defined = false;
                return;
            }
        }
    }

    fn get(self: *const MacroTable, name: []const u8) ?MacroEntry {
        for (self.entries[0..self.count]) |e| {
            if (e.defined and std.mem.eql(u8, e.name, name)) return e;
        }
        return null;
    }

    fn isDefined(self: *const MacroTable, name: []const u8) bool {
        return self.get(name) != null or builtinMacroValue(name, 450) != null;
    }
};

fn builtinMacroValue(name: []const u8, target_version: u32) ?i64 {
    if (std.mem.eql(u8, name, "__VERSION__")) return @intCast(if (target_version == 0) 450 else target_version);
    if (std.mem.eql(u8, name, "GL_core_profile")) return 1;
    if (std.mem.eql(u8, name, "MC_VERSION")) return 12104;
    if (std.mem.eql(u8, name, "MC_GL_VERSION")) return @intCast(if (target_version == 0) 450 else target_version);
    if (std.mem.eql(u8, name, "MC_GLSL_VERSION")) return @intCast(if (target_version == 0) 450 else target_version);
    if (std.mem.eql(u8, name, "MC_RENDER_QUALITY")) return 1;
    if (std.mem.eql(u8, name, "MC_SHADOW_QUALITY")) return 1;
    return null;
}

fn isCondActive(cond_depth: usize, cond_stack: *const [MAX_COND_DEPTH]CondFrame) bool {
    if (cond_depth == 0) return true;
    return cond_stack[cond_depth - 1].current_active;
}

const CondParser = struct {
    src: []const u8,
    pos: usize = 0,
    macros: *const MacroTable,
    target_version: u32,
    depth: u32 = 0,

    fn skipWs(self: *CondParser) void {
        while (self.pos < self.src.len and isTrimSpace(self.src[self.pos])) : (self.pos += 1) {}
    }

    fn matchStr(self: *CondParser, tok: []const u8) bool {
        self.skipWs();
        if (std.mem.startsWith(u8, self.src[self.pos..], tok)) {
            self.pos += tok.len;
            return true;
        }
        return false;
    }

    fn parseIdent(self: *CondParser) []const u8 {
        self.skipWs();
        const start = self.pos;
        if (self.pos < self.src.len and isIdentStart(self.src[self.pos])) {
            self.pos += 1;
            while (self.pos < self.src.len and isIdentPart(self.src[self.pos])) : (self.pos += 1) {}
        }
        return self.src[start..self.pos];
    }

    fn parseInt(self: *CondParser) i64 {
        self.skipWs();
        const start = self.pos;
        var base: u8 = 10;
        if (self.pos + 1 < self.src.len and self.src[self.pos] == '0' and (self.src[self.pos + 1] == 'x' or self.src[self.pos + 1] == 'X')) {
            base = 16;
            self.pos += 2;
        } else if (self.pos < self.src.len and self.src[self.pos] == '0') {
            base = 8;
        }
        const num_start = self.pos;
        while (self.pos < self.src.len) : (self.pos += 1) {
            const c = self.src[self.pos];
            const ok = if (base == 16)
                isDigit(c) or (c >= 'a' and c <= 'f') or (c >= 'A' and c <= 'F')
            else if (base == 8)
                c >= '0' and c <= '7'
            else
                isDigit(c);
            if (!ok) break;
        }
        const digits = self.src[num_start..self.pos];
        while (self.pos < self.src.len and (self.src[self.pos] == 'u' or self.src[self.pos] == 'U' or self.src[self.pos] == 'l' or self.src[self.pos] == 'L')) : (self.pos += 1) {}
        if (digits.len == 0) {
            if (base == 8 and self.pos > start) return 0;
            return 0;
        }
        return std.fmt.parseInt(i64, digits, base) catch 0;
    }

    fn evalMacroValue(self: *CondParser, raw: []const u8) i64 {
        const trimmed = trimHorizontal(raw);
        if (trimmed.len == 0) return 0;
        if (self.depth >= 8) return 0;
        var sub: CondParser = .{
            .src = trimmed,
            .macros = self.macros,
            .target_version = self.target_version,
            .depth = self.depth + 1,
        };
        return sub.parseOr();
    }

    fn parsePrimary(self: *CondParser) i64 {
        self.skipWs();
        if (self.pos >= self.src.len) return 0;
        const c = self.src[self.pos];
        if (c == '(') {
            self.pos += 1;
            const v = self.parseOr();
            _ = self.matchStr(")");
            return v;
        }
        if (isDigit(c)) {
            return self.parseInt();
        }
        if (isIdentStart(c)) {
            const id = self.parseIdent();
            if (std.mem.eql(u8, id, "defined")) {
                self.skipWs();
                const has_paren = self.matchStr("(");
                const m_name = self.parseIdent();
                if (has_paren) _ = self.matchStr(")");
                return if (self.macros.isDefined(m_name)) 1 else 0;
            }
            if (self.macros.get(id)) |entry| {
                if (entry.has_params) {
                    return 1;
                }
                return self.evalMacroValue(entry.value);
            }
            if (builtinMacroValue(id, self.target_version)) |bv| {
                return bv;
            }
            return 0;
        }
        self.pos += 1;
        return 0;
    }

    fn parseUnary(self: *CondParser) i64 {
        self.skipWs();
        if (self.matchStr("!")) return if (self.parseUnary() == 0) 1 else 0;
        if (self.matchStr("~")) return ~self.parseUnary();
        if (self.matchStr("+")) return self.parseUnary();
        if (self.matchStr("-")) return -%self.parseUnary();
        return self.parsePrimary();
    }

    fn parseMul(self: *CondParser) i64 {
        var left = self.parseUnary();
        while (true) {
            if (self.matchStr("*")) {
                left = left *% self.parseUnary();
            } else if (self.matchStr("/")) {
                const rhs = self.parseUnary();
                left = if (rhs == 0) 0 else @divTrunc(left, rhs);
            } else if (self.matchStr("%")) {
                const rhs = self.parseUnary();
                left = if (rhs == 0) 0 else @rem(left, rhs);
            } else break;
        }
        return left;
    }

    fn parseAdd(self: *CondParser) i64 {
        var left = self.parseMul();
        while (true) {
            if (self.matchStr("+")) {
                left = left +% self.parseMul();
            } else if (self.matchStr("-")) {
                left = left -% self.parseMul();
            } else break;
        }
        return left;
    }

    fn parseShift(self: *CondParser) i64 {
        var left = self.parseAdd();
        while (true) {
            if (self.matchStr("<<")) {
                const rhs = self.parseAdd();
                const sh: u6 = @intCast(@max(@as(i64, 0), @min(rhs, @as(i64, 63))));
                left = left << sh;
            } else if (self.matchStr(">>")) {
                const rhs = self.parseAdd();
                const sh: u6 = @intCast(@max(@as(i64, 0), @min(rhs, @as(i64, 63))));
                left = left >> sh;
            } else break;
        }
        return left;
    }

    fn parseRel(self: *CondParser) i64 {
        var left = self.parseShift();
        while (true) {
            if (self.matchStr("<=")) {
                left = if (left <= self.parseShift()) 1 else 0;
            } else if (self.matchStr(">=")) {
                left = if (left >= self.parseShift()) 1 else 0;
            } else if (self.matchStr("<")) {
                left = if (left < self.parseShift()) 1 else 0;
            } else if (self.matchStr(">")) {
                left = if (left > self.parseShift()) 1 else 0;
            } else break;
        }
        return left;
    }

    fn parseEq(self: *CondParser) i64 {
        var left = self.parseRel();
        while (true) {
            if (self.matchStr("==")) {
                left = if (left == self.parseRel()) 1 else 0;
            } else if (self.matchStr("!=")) {
                left = if (left != self.parseRel()) 1 else 0;
            } else break;
        }
        return left;
    }

    fn parseBitAnd(self: *CondParser) i64 {
        var left = self.parseEq();
        while (true) {
            self.skipWs();
            if (std.mem.startsWith(u8, self.src[self.pos..], "&") and !std.mem.startsWith(u8, self.src[self.pos..], "&&")) {
                self.pos += 1;
                left = left & self.parseEq();
            } else break;
        }
        return left;
    }

    fn parseBitXor(self: *CondParser) i64 {
        var left = self.parseBitAnd();
        while (self.matchStr("^")) {
            left = left ^ self.parseBitAnd();
        }
        return left;
    }

    fn parseBitOr(self: *CondParser) i64 {
        var left = self.parseBitXor();
        while (true) {
            self.skipWs();
            if (std.mem.startsWith(u8, self.src[self.pos..], "|") and !std.mem.startsWith(u8, self.src[self.pos..], "||")) {
                self.pos += 1;
                left = left | self.parseBitXor();
            } else break;
        }
        return left;
    }

    fn parseAnd(self: *CondParser) i64 {
        var left = self.parseBitOr();
        while (self.matchStr("&&")) {
            const rhs = self.parseBitOr();
            left = if (left != 0 and rhs != 0) 1 else 0;
        }
        return left;
    }

    fn parseOr(self: *CondParser) i64 {
        var left = self.parseAnd();
        while (self.matchStr("||")) {
            const rhs = self.parseAnd();
            left = if (left != 0 or rhs != 0) 1 else 0;
        }
        return left;
    }
};

fn evalCondExpr(expr: []const u8, macros: *const MacroTable, target_version: u32) bool {
    var parser: CondParser = .{
        .src = trimHorizontal(expr),
        .macros = macros,
        .target_version = target_version,
    };
    return parser.parseOr() != 0;
}

fn handleDefineDirective(rest: []const u8, macros: *MacroTable) void {
    const s = trimLeadingHorizontal(rest);
    if (s.len == 0 or !isIdentStart(s[0])) return;
    var i: usize = 1;
    while (i < s.len and isIdentPart(s[i])) : (i += 1) {}
    const name = s[0..i];
    if (i < s.len and s[i] == '(') {
        var p_depth: i32 = 0;
        var j = i;
        while (j < s.len) : (j += 1) {
            if (s[j] == '(') p_depth += 1 else if (s[j] == ')') {
                p_depth -= 1;
                if (p_depth == 0) {
                    j += 1;
                    break;
                }
            }
        }
        const body = trimHorizontal(if (j <= s.len) s[j..] else "");
        macros.define(name, body, true);
    } else {
        const val = trimHorizontal(s[i..]);
        macros.define(name, if (val.len == 0) "1" else val, false);
    }
}

fn handleUndefDirective(rest: []const u8, macros: *MacroTable) void {
    const s = trimLeadingHorizontal(rest);
    if (s.len == 0 or !isIdentStart(s[0])) return;
    var i: usize = 1;
    while (i < s.len and isIdentPart(s[i])) : (i += 1) {}
    macros.undef(s[0..i]);
}

fn handleCondDirective(
    after_hash: []const u8,
    cond_stack: *[MAX_COND_DEPTH]CondFrame,
    cond_depth: *usize,
    macros: *const MacroTable,
    target_version: u32,
) bool {
    if (startsWithKeyword(after_hash, "ifdef")) {
        const parent_act = isCondActive(cond_depth.*, cond_stack);
        const name_s = trimLeadingHorizontal(after_hash[5..]);
        var len: usize = 0;
        while (len < name_s.len and isIdentPart(name_s[len])) : (len += 1) {}
        const cond_ok = parent_act and len > 0 and macros.isDefined(name_s[0..len]);
        if (cond_depth.* < MAX_COND_DEPTH) {
            cond_stack[cond_depth.*] = .{
                .parent_active = parent_act,
                .branch_taken = cond_ok,
                .current_active = cond_ok,
                .saw_else = false,
            };
            cond_depth.* += 1;
        }
        return true;
    }
    if (startsWithKeyword(after_hash, "ifndef")) {
        const parent_act = isCondActive(cond_depth.*, cond_stack);
        const name_s = trimLeadingHorizontal(after_hash[6..]);
        var len: usize = 0;
        while (len < name_s.len and isIdentPart(name_s[len])) : (len += 1) {}
        const cond_ok = parent_act and (len == 0 or !macros.isDefined(name_s[0..len]));
        if (cond_depth.* < MAX_COND_DEPTH) {
            cond_stack[cond_depth.*] = .{
                .parent_active = parent_act,
                .branch_taken = cond_ok,
                .current_active = cond_ok,
                .saw_else = false,
            };
            cond_depth.* += 1;
        }
        return true;
    }
    if (startsWithKeyword(after_hash, "if")) {
        const parent_act = isCondActive(cond_depth.*, cond_stack);
        const cond_ok = parent_act and evalCondExpr(after_hash[2..], macros, target_version);
        if (cond_depth.* < MAX_COND_DEPTH) {
            cond_stack[cond_depth.*] = .{
                .parent_active = parent_act,
                .branch_taken = cond_ok,
                .current_active = cond_ok,
                .saw_else = false,
            };
            cond_depth.* += 1;
        }
        return true;
    }
    if (startsWithKeyword(after_hash, "elif")) {
        if (cond_depth.* > 0) {
            var frame = &cond_stack[cond_depth.* - 1];
            if (!frame.saw_else and frame.parent_active and !frame.branch_taken) {
                const cond_ok = evalCondExpr(after_hash[4..], macros, target_version);
                frame.current_active = cond_ok;
                if (cond_ok) frame.branch_taken = true;
            } else {
                frame.current_active = false;
            }
        }
        return true;
    }
    if (startsWithKeyword(after_hash, "else")) {
        if (cond_depth.* > 0) {
            var frame = &cond_stack[cond_depth.* - 1];
            if (!frame.saw_else) {
                frame.saw_else = true;
                frame.current_active = frame.parent_active and !frame.branch_taken;
                if (frame.current_active) frame.branch_taken = true;
            } else {
                frame.current_active = false;
            }
        }
        return true;
    }
    if (startsWithKeyword(after_hash, "endif")) {
        if (cond_depth.* > 0) {
            cond_depth.* -= 1;
        }
        return true;
    }
    return false;
}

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

const MAX_VARYINGS: usize = 64;

const UniformField = struct {
    type_name: []const u8,
    name: []const u8,
    array_suffix: []const u8,
};

const VaryingEntry = struct {
    name: []const u8,
    slots: u32,
};

const AssignedVarying = struct {
    name: []const u8,
    location: u32,
};

const Std140TypeInfo = struct {
    type_id: u32,
    base_align: u32,
    elem_size: u32,
    is_matrix: bool,
    matrix_cols: u32,
};

const Pass1State = struct {
    fault_mode: u32,
    directives: Directives = std.mem.zeroes(Directives),
    saw_compatibility: bool = false,
    frag_outputs_mask: u8 = 0,
    bytes_scanned: u64 = 0,
    sampled_colortex_mask: u32 = 0,
    sampled_depthtex_mask: u32 = 0,
    sampled_shadowtex_mask: u32 = 0,
    unsupported_feature_flags: u32 = 0,
    target_version: u32 = 450,
    uses_gl_texcoord: bool = false,
    uses_gl_front_color: bool = false,
    uses_gl_fog_frag_coord: bool = false,
    ext_buf: [2048]u8 = undefined,
    ext_len: usize = 0,
    macros: MacroTable = .{},
    uniforms: [MAX_UNIFORMS]UniformField = undefined,
    uniform_count: usize = 0,
    uniform_arena: [32768]u8 = undefined,
    uniform_arena_pos: usize = 0,
    varyings: [MAX_VARYINGS]VaryingEntry = undefined,
    varying_count: usize = 0,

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
    flags: u32,
    v4_mode: bool,
    do_adapt: bool,
    target_version: u32 = 450,
    macros: MacroTable = .{},
    next_attr_location: u32 = 5,
    used_varying_mask: u32 = 0,
    assigned_varyings: [MAX_VARYINGS]AssignedVarying = undefined,
    assigned_varying_count: usize = 0,
};

fn alignUp(v: u32, alignment: u32) u32 {
    const mask = alignment - 1;
    return (v + mask) & ~mask;
}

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

fn endsWithIgnoreCase(s: []const u8, suffix: []const u8) bool {
    if (s.len < suffix.len) return false;
    const tail = s[s.len - suffix.len ..];
    for (tail, suffix) |a, b| {
        const la: u8 = if (a >= 'A' and a <= 'Z') a + 32 else a;
        const lb: u8 = if (b >= 'A' and b <= 'Z') b + 32 else b;
        if (la != lb) return false;
    }
    return true;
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

fn canonicalizePath(raw: []const u8, out_buf: *[512]u8) ?[]const u8 {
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

fn isCoreIn450Extension(ext_name: []const u8) bool {
    const list = [_][]const u8{
        "GL_ARB_shader_texture_lod",
        "GL_EXT_gpu_shader4",
        "GL_ARB_gpu_shader5",
        "GL_ARB_explicit_attrib_location",
        "GL_ARB_shading_language_420pack",
        "GL_ARB_uniform_buffer_object",
        "GL_ARB_draw_buffers",
        "GL_ARB_texture_rg",
        "GL_ARB_texture_float",
        "GL_ARB_framebuffer_object",
        "GL_ARB_shading_language_packing",
        "GL_ARB_arrays_of_arrays",
        "GL_ARB_derivative_control",
        "GL_ARB_shader_image_load_store",
        "GL_ARB_shader_storage_buffer_object",
    };
    for (list) |item| {
        if (std.mem.eql(u8, ext_name, item)) return true;
    }
    return false;
}

fn recordHoistedExtension(rest: []const u8, state: *Pass1State) void {
    const s = trimHorizontal(rest);
    if (s.len == 0) return;
    var name_end: usize = 0;
    while (name_end < s.len and (isIdentPart(s[name_end]) or s[name_end] == '_')) : (name_end += 1) {}
    const ext_name = s[0..name_end];
    if (ext_name.len == 0 or isCoreIn450Extension(ext_name)) return;
    if (std.mem.indexOf(u8, state.ext_buf[0..state.ext_len], ext_name) != null) return;
    const prefix = "#extension ";
    const needed = prefix.len + s.len + 1;
    if (state.ext_len + needed > state.ext_buf.len) return;
    @memcpy(state.ext_buf[state.ext_len .. state.ext_len + prefix.len], prefix);
    state.ext_len += prefix.len;
    @memcpy(state.ext_buf[state.ext_len .. state.ext_len + s.len], s);
    state.ext_len += s.len;
    state.ext_buf[state.ext_len] = '\n';
    state.ext_len += 1;
}

fn parseExtensionDirective(rest: []const u8, state: *Pass1State) void {
    const s = trimHorizontal(rest);
    if (std.mem.indexOf(u8, s, "geometry_shader") != null) {
        state.unsupported_feature_flags |= UNSUPPORTED_GEOMETRY;
    }
    if (std.mem.indexOf(u8, s, "tessellation_shader") != null) {
        state.unsupported_feature_flags |= UNSUPPORTED_TESSELLATION;
    }
    if (std.mem.indexOf(u8, s, "compute_shader") != null) {
        state.unsupported_feature_flags |= UNSUPPORTED_COMPUTE;
    }
    if (std.mem.indexOf(u8, s, "ray_tracing") != null or
        std.mem.indexOf(u8, s, "ray_query") != null or
        std.mem.indexOf(u8, s, "mesh_shader") != null)
    {
        state.unsupported_feature_flags |= UNSUPPORTED_EXT;
    }
    recordHoistedExtension(s, state);
}

fn scanUnsupportedTokens(trimmed: []const u8, state: *Pass1State) void {
    if (containsIdentifier(trimmed, "EmitVertex") or containsIdentifier(trimmed, "EndPrimitive")) {
        state.unsupported_feature_flags |= UNSUPPORTED_GEOMETRY;
    }
    if (containsIdentifier(trimmed, "gl_TessLevelOuter") or containsIdentifier(trimmed, "gl_TessLevelInner")) {
        state.unsupported_feature_flags |= UNSUPPORTED_TESSELLATION;
    }
    if (containsIdentifier(trimmed, "local_size_x") or
        containsIdentifier(trimmed, "imageStore") or
        containsIdentifier(trimmed, "imageLoad"))
    {
        state.unsupported_feature_flags |= UNSUPPORTED_COMPUTE;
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

fn recordSamplerName(name: []const u8, state: *Pass1State) void {
    if (std.mem.startsWith(u8, name, "colortex")) {
        const suffix = name["colortex".len..];
        if (std.fmt.parseUnsigned(u32, suffix, 10)) |idx| {
            if (idx < 32) state.sampled_colortex_mask |= (@as(u32, 1) << @intCast(idx));
        } else |_| {}
    } else if (std.mem.eql(u8, name, "gcolor")) {
        state.sampled_colortex_mask |= 1;
    } else if (std.mem.eql(u8, name, "gdepth")) {
        state.sampled_colortex_mask |= 2;
    } else if (std.mem.eql(u8, name, "gnormal")) {
        state.sampled_colortex_mask |= 4;
    } else if (std.mem.eql(u8, name, "composite")) {
        state.sampled_colortex_mask |= 8;
    } else if (std.mem.eql(u8, name, "gaux1")) {
        state.sampled_colortex_mask |= 16;
    } else if (std.mem.eql(u8, name, "gaux2")) {
        state.sampled_colortex_mask |= 32;
    } else if (std.mem.eql(u8, name, "gaux3")) {
        state.sampled_colortex_mask |= 64;
    } else if (std.mem.eql(u8, name, "gaux4")) {
        state.sampled_colortex_mask |= 128;
    } else if (std.mem.startsWith(u8, name, "depthtex")) {
        const suffix = name["depthtex".len..];
        if (std.fmt.parseUnsigned(u32, suffix, 10)) |idx| {
            if (idx < 32) state.sampled_depthtex_mask |= (@as(u32, 1) << @intCast(idx));
        } else |_| {}
    } else if (std.mem.eql(u8, name, "gdepthtex")) {
        state.sampled_depthtex_mask |= 1;
    } else if (std.mem.startsWith(u8, name, "shadowtex")) {
        const suffix = name["shadowtex".len..];
        if (std.fmt.parseUnsigned(u32, suffix, 10)) |idx| {
            if (idx < 32) state.sampled_shadowtex_mask |= (@as(u32, 1) << @intCast(idx));
        } else |_| {}
    } else if (std.mem.eql(u8, name, "shadow") or std.mem.eql(u8, name, "watershadow")) {
        state.sampled_shadowtex_mask |= 1;
    }
}

fn collectUniformsAndSamplers(trimmed: []const u8, state: *Pass1State) PreprocessError!void {
    if (!startsWithKeyword(trimmed, "uniform") or trimmed[trimmed.len - 1] != ';' or std.mem.indexOfScalar(u8, trimmed, '{') != null) {
        return;
    }
    var rest = trimHorizontal(trimmed[7 .. trimmed.len - 1]);
    rest = stripPrecisionQualifier(rest);
    const sp = findFirstWhitespace(rest) orelse return;
    const type_name = rest[0..sp];
    const opaque_type = isOpaqueGlslType(type_name);
    if (opaque_type) {
        if (std.mem.startsWith(u8, type_name, "image") or
            std.mem.startsWith(u8, type_name, "iimage") or
            std.mem.startsWith(u8, type_name, "uimage") or
            std.mem.eql(u8, type_name, "atomic_uint"))
        {
            state.unsupported_feature_flags |= UNSUPPORTED_COMPUTE;
        }
    }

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
                    if (opaque_type) {
                        recordSamplerName(name, state);
                    } else {
                        try state.addUniformIfAbsent(type_name, name, arr);
                    }
                } else {
                    if (opaque_type) {
                        recordSamplerName(item, state);
                    } else {
                        try state.addUniformIfAbsent(type_name, item, "");
                    }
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

    if (endsWithIgnoreCase(cur_canon, ".gsh")) {
        state.unsupported_feature_flags |= UNSUPPORTED_GEOMETRY;
    } else if (endsWithIgnoreCase(cur_canon, ".tcs") or endsWithIgnoreCase(cur_canon, ".tes")) {
        state.unsupported_feature_flags |= UNSUPPORTED_TESSELLATION;
    } else if (endsWithIgnoreCase(cur_canon, ".csh")) {
        state.unsupported_feature_flags |= UNSUPPORTED_COMPUTE;
    }

    const content = blob[entry.data_offset .. entry.data_offset + entry.data_len];
    _ = countDelimiterHitsSimd16(content);
    state.bytes_scanned += content.len;

    var cursor: usize = 0;
    var in_block = false;
    var code_buf: [8192]u8 = undefined;
    var cond_stack: [MAX_COND_DEPTH]CondFrame = undefined;
    var cond_depth: usize = 0;

    while (nextPhysicalLine(content, &cursor)) |raw_line| {
        const active = isCondActive(cond_depth, &cond_stack);
        const stripped = try stripCommentsAndScanDirectives(raw_line, &in_block, &code_buf, if (active) state else null);
        const trimmed = trimHorizontal(stripped);
        if (trimmed.len == 0) continue;

        if (trimmed[0] == '#') {
            const after_hash = trimLeadingHorizontal(trimmed[1..]);
            if (handleCondDirective(after_hash, &cond_stack, &cond_depth, &state.macros, state.target_version)) {
                continue;
            }
            if (!active) continue;
            if (startsWithKeyword(after_hash, "define")) {
                handleDefineDirective(after_hash[6..], &state.macros);
                continue;
            }
            if (startsWithKeyword(after_hash, "undef")) {
                handleUndefDirective(after_hash[5..], &state.macros);
                continue;
            }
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
            if (startsWithKeyword(after_hash, "extension")) {
                parseExtensionDirective(after_hash[9..], state);
                continue;
            }
            continue;
        }

        if (!active) continue;
        if (containsIdentifier(trimmed, "gl_TexCoord")) state.uses_gl_texcoord = true;
        if (containsIdentifier(trimmed, "gl_FrontColor")) state.uses_gl_front_color = true;
        if (containsIdentifier(trimmed, "gl_FogFragCoord")) state.uses_gl_fog_frag_coord = true;
        parseConstDirective(trimmed, state);
        try collectUniformsAndSamplers(trimmed, state);
        try collectVaryings(trimmed, state);
        scanFragOutputs(trimmed, state);
        scanUnsupportedTokens(trimmed, state);
    }
}

fn prevNonSpaceChar(s: []const u8, idx: usize) u8 {
    var k = idx;
    while (k > 0 and isHorizontal(s[k - 1])) : (k -= 1) {}
    return if (k > 0) s[k - 1] else 0;
}

fn writeRewrittenExpressions(out: *OutWriter, line: []const u8, lower_shadow_sampler: bool) PreprocessError!void {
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

            if (lower_shadow_sampler and !preceded_by_dot and std.mem.eql(u8, ident, "sampler2DShadow")) {
                try out.writeAll("sampler2D");
                continue;
            }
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
                if (std.mem.eql(u8, ident, "texture2DLod") or std.mem.eql(u8, ident, "texture3DLod") or std.mem.eql(u8, ident, "textureCubeLod") or std.mem.eql(u8, ident, "texture2DLodARB") or std.mem.eql(u8, ident, "texture3DLodARB") or std.mem.eql(u8, ident, "textureCubeLodARB") or std.mem.eql(u8, ident, "texture2DLodEXT")) {
                    try out.writeAll("textureLod");
                    continue;
                }
                if (std.mem.eql(u8, ident, "texture2DGradARB") or std.mem.eql(u8, ident, "texture3DGradARB") or std.mem.eql(u8, ident, "textureCubeGradARB") or std.mem.eql(u8, ident, "texture2DGradEXT")) {
                    try out.writeAll("textureGrad");
                    continue;
                }
                if (std.mem.eql(u8, ident, "texture2DProjLod") or std.mem.eql(u8, ident, "texture2DProjLodARB")) {
                    try out.writeAll("textureProjLod");
                    continue;
                }
                if (std.mem.eql(u8, ident, "texture2DProjGradARB")) {
                    try out.writeAll("textureProjGrad");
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
                if (std.mem.eql(u8, ident, "shadow2DGradARB")) {
                    try out.writeAll("anvil_shadow2DGrad");
                    continue;
                }
                if (std.mem.eql(u8, ident, "shadow2DProj")) {
                    try out.writeAll("anvil_shadow2DProj");
                    continue;
                }
                if (std.mem.eql(u8, ident, "shadow2DProjLod")) {
                    try out.writeAll("anvil_shadow2DProjLod");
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

fn fixedVaryingLocation(name: []const u8) ?u32 {
    if (std.mem.eql(u8, name, "texcoord") or std.mem.eql(u8, name, "vTexCoord")) return 0;
    if (std.mem.eql(u8, name, "lmcoord") or std.mem.eql(u8, name, "vLmCoord")) return 1;
    if (std.mem.eql(u8, name, "color") or std.mem.eql(u8, name, "glcolor") or std.mem.eql(u8, name, "vColor")) return 2;
    if (std.mem.eql(u8, name, "normal") or std.mem.eql(u8, name, "vNormal")) return 3;
    if (std.mem.eql(u8, name, "tangent") or std.mem.eql(u8, name, "vTangent")) return 4;
    if (std.mem.eql(u8, name, "binormal")) return 5;
    if (std.mem.eql(u8, name, "viewVector")) return 6;
    if (std.mem.eql(u8, name, "worldPos")) return 7;
    return null;
}

fn addVaryingIfAbsent(state: *Pass1State, name: []const u8, slots: u32) PreprocessError!void {
    for (state.varyings[0..state.varying_count]) |*existing| {
        if (std.mem.eql(u8, existing.name, name)) {
            if (slots > existing.slots) existing.slots = slots;
            return;
        }
    }
    if (state.varying_count >= MAX_VARYINGS) return;
    const saved = try state.copyToArena(name);
    state.varyings[state.varying_count] = .{ .name = saved, .slots = slots };
    state.varying_count += 1;
}

fn collectVaryings(trimmed: []const u8, state: *Pass1State) PreprocessError!void {
    if (trimmed.len == 0 or trimmed[trimmed.len - 1] != ';') return;
    const body = trimHorizontal(trimmed[0 .. trimmed.len - 1]);
    var cursor = body;
    while (true) {
        const sp = findFirstWhitespace(cursor) orelse return;
        const word = cursor[0..sp];
        if (std.mem.eql(u8, word, "varying") or std.mem.eql(u8, word, "in") or std.mem.eql(u8, word, "out")) {
            cursor = trimHorizontal(cursor[sp + 1 ..]);
            break;
        }
        if (std.mem.eql(u8, word, "flat") or std.mem.eql(u8, word, "noperspective") or std.mem.eql(u8, word, "smooth") or std.mem.eql(u8, word, "centroid")) {
            cursor = trimHorizontal(cursor[sp + 1 ..]);
        } else {
            return;
        }
    }
    cursor = stripPrecisionQualifier(cursor);
    const sp = findFirstWhitespace(cursor) orelse return;
    const type_name = cursor[0..sp];
    const decls = trimHorizontal(cursor[sp + 1 ..]);
    const slots = locationSlotsForType(type_name);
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
            var decl = trimHorizontal(decls[start..i]);
            if (std.mem.indexOfScalar(u8, decl, '=')) |eq| {
                decl = trimHorizontal(decl[0..eq]);
            }
            if (decl.len > 0) {
                const var_name = if (std.mem.indexOfScalar(u8, decl, '[')) |br| trimHorizontal(decl[0..br]) else decl;
                if (var_name.len > 0) {
                    try addVaryingIfAbsent(state, var_name, slots);
                }
            }
            start = i + 1;
        }
    }
}

fn allocateCustomVaryingLocation(name: []const u8, slots: u32, state: *Pass2State) u32 {
    const clamped_slots: u32 = if (slots == 0) 1 else if (slots > 8) 8 else slots;
    const slot_mask_base: u32 = (@as(u32, 1) << @intCast(clamped_slots)) - 1;
    const preferred: u32 = 8 + (fnv1a32(name) % 16);
    var probe: u32 = 0;
    while (probe < 16) : (probe += 1) {
        const cand = 8 + ((preferred - 8 + probe) & 15);
        if (cand + clamped_slots > 24) continue;
        const needed: u32 = slot_mask_base << @intCast(cand);
        if ((state.used_varying_mask & needed) == 0) {
            state.used_varying_mask |= needed;
            return cand;
        }
    }
    var hi: u32 = 24;
    while (hi + clamped_slots <= 32) : (hi += 1) {
        const needed: u32 = slot_mask_base << @intCast(hi);
        if ((state.used_varying_mask & needed) == 0) {
            state.used_varying_mask |= needed;
            return hi;
        }
    }
    return preferred;
}

fn finalizeVaryingLocations(pass1: *const Pass1State, pass2: *Pass2State) void {
    pass2.used_varying_mask |= 0xFF;
    if (pass1.uses_gl_fog_frag_coord) pass2.used_varying_mask |= (@as(u32, 1) << 16);
    if (pass1.uses_gl_front_color) pass2.used_varying_mask |= (@as(u32, 1) << 17);
    if (pass1.uses_gl_texcoord) pass2.used_varying_mask |= (@as(u32, 0xFF) << 18);

    var custom: [MAX_VARYINGS]VaryingEntry = undefined;
    var custom_count: usize = 0;
    for (pass1.varyings[0..pass1.varying_count]) |v| {
        if (fixedVaryingLocation(v.name)) |fixed_loc| {
            if (pass2.assigned_varying_count < MAX_VARYINGS) {
                pass2.assigned_varyings[pass2.assigned_varying_count] = .{
                    .name = v.name,
                    .location = fixed_loc,
                };
                pass2.assigned_varying_count += 1;
            }
        } else {
            custom[custom_count] = v;
            custom_count += 1;
        }
    }

    var a: usize = 1;
    while (a < custom_count) : (a += 1) {
        const key = custom[a];
        var b: usize = a;
        while (b > 0 and std.mem.lessThan(u8, key.name, custom[b - 1].name)) : (b -= 1) {
            custom[b] = custom[b - 1];
        }
        custom[b] = key;
    }

    for (custom[0..custom_count]) |v| {
        const loc = allocateCustomVaryingLocation(v.name, v.slots, pass2);
        if (pass2.assigned_varying_count < MAX_VARYINGS) {
            pass2.assigned_varyings[pass2.assigned_varying_count] = .{
                .name = v.name,
                .location = loc,
            };
            pass2.assigned_varying_count += 1;
        }
    }
}

fn assignVaryingLocation(name: []const u8, slots: u32, state: *Pass2State) u32 {
    if (fixedVaryingLocation(name)) |fixed_loc| {
        return fixed_loc;
    }
    for (state.assigned_varyings[0..state.assigned_varying_count]) |entry| {
        if (std.mem.eql(u8, entry.name, name)) {
            return entry.location;
        }
    }
    return allocateCustomVaryingLocation(name, slots, state);
}

fn tryRewriteUniformLine(trimmed: []const u8, state: *const Pass2State, out: *OutWriter) PreprocessError!bool {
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
    const lower_shadow = state.v4_mode and ((state.flags & FLAG_V4_LOWER_SHADOW_SAMPLER) != 0);
    const emitted_type = if (lower_shadow and std.mem.eql(u8, type_name, "sampler2DShadow")) "sampler2D" else type_name;
    const decls = trimHorizontal(rest[sp + 1 ..]);
    try out.writeAll("uniform ");
    try out.writeAll(emitted_type);
    try out.writeByte(' ');
    try writeRewrittenExpressions(out, decls, lower_shadow);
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
    const decls = trimHorizontal(rest[sp + 1 ..]);
    const lower_shadow = state.v4_mode and ((state.flags & FLAG_V4_LOWER_SHADOW_SAMPLER) != 0);
    const vbo_free = state.v4_mode and ((state.flags & (FLAG_V4_FULLSCREEN_PASS | FLAG_V4_PULLED_TERRAIN_PASS)) != 0);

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
            var decl = trimHorizontal(decls[start..i]);
            if (std.mem.indexOfScalar(u8, decl, '=')) |eq| {
                decl = trimHorizontal(decl[0..eq]);
            }
            if (decl.len > 0) {
                if (vbo_free) {
                    try out.writeAll(type_name);
                    try out.writeByte(' ');
                    try writeRewrittenExpressions(out, decl, lower_shadow);
                    try out.writeAll(" = ");
                    try out.writeAll(type_name);
                    try out.writeAll("(0.0);\n");
                } else {
                    const loc = state.next_attr_location;
                    state.next_attr_location += locationSlotsForType(type_name);
                    try out.writeAll("layout(location = ");
                    try out.writeU32(loc);
                    try out.writeAll(") in ");
                    try out.writeAll(type_name);
                    try out.writeByte(' ');
                    try writeRewrittenExpressions(out, decl, lower_shadow);
                    try out.writeAll(";\n");
                }
            }
            start = i + 1;
        }
    }
    return true;
}

fn tryRewriteVaryingLine(trimmed: []const u8, state: *Pass2State, out: *OutWriter) PreprocessError!bool {
    if (trimmed[trimmed.len - 1] != ';') return false;
    const body = trimHorizontal(trimmed[0 .. trimmed.len - 1]);
    var quals_buf: [64]u8 = undefined;
    var quals_len: usize = 0;
    var cursor = body;

    const expected_dir = if (state.stage_kind == STAGE_VERTEX) "out" else "in";
    while (true) {
        const sp = findFirstWhitespace(cursor) orelse return false;
        const word = cursor[0..sp];
        if (std.mem.eql(u8, word, "varying") or (state.v4_mode and std.mem.eql(u8, word, expected_dir))) {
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
    const decls = trimHorizontal(cursor[sp + 1 ..]);
    const slots = locationSlotsForType(type_name);
    const dir = if (state.stage_kind == STAGE_VERTEX) "out" else "in";
    const lower_shadow = state.v4_mode and ((state.flags & FLAG_V4_LOWER_SHADOW_SAMPLER) != 0);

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
            var decl = trimHorizontal(decls[start..i]);
            if (std.mem.indexOfScalar(u8, decl, '=')) |eq| {
                decl = trimHorizontal(decl[0..eq]);
            }
            if (decl.len > 0) {
                const var_name = if (std.mem.indexOfScalar(u8, decl, '[')) |br| trimHorizontal(decl[0..br]) else decl;
                const loc = assignVaryingLocation(var_name, slots, state);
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
                try writeRewrittenExpressions(out, decl, lower_shadow);
                try out.writeAll(";\n");
            }
            start = i + 1;
        }
    }
    return true;
}

fn emitOptionalLegacyVaryings(
    out: *OutWriter,
    stage_kind: u32,
    pass1: *const Pass1State,
) PreprocessError!void {
    const dir = if (stage_kind == STAGE_VERTEX) "out" else "in";
    if (pass1.uses_gl_fog_frag_coord) {
        try out.writeAll("layout(location = 16) ");
        try out.writeAll(dir);
        try out.writeAll(" float anvil_FogFragCoord;\n#define gl_FogFragCoord anvil_FogFragCoord\n");
    }
    if (pass1.uses_gl_front_color) {
        try out.writeAll("layout(location = 17) ");
        try out.writeAll(dir);
        try out.writeAll(" vec4 anvil_FrontColor;\n#define gl_FrontColor anvil_FrontColor\n");
    }
    if (pass1.uses_gl_texcoord) {
        try out.writeAll("layout(location = 18) ");
        try out.writeAll(dir);
        try out.writeAll(" vec4 anvil_TexCoord[8];\n#define gl_TexCoord anvil_TexCoord\n");
    }
}

fn findDrawbufferLocation(directives: *const Directives, slot: u32) ?u32 {
    const cnt = @min(directives.drawbuffers_count, @as(u32, 8));
    var idx: u32 = 0;
    while (idx < cnt) : (idx += 1) {
        if (directives.render_targets[idx] == @as(u8, @intCast(slot))) {
            return idx;
        }
    }
    return null;
}

fn emitFragOutputs(
    out: *OutWriter,
    directives: *const Directives,
    frag_outputs_mask: u8,
    pulled_terrain: bool,
    force_default_zero: bool,
) PreprocessError!void {
    const eff_mask: u8 = if (force_default_zero and frag_outputs_mask == 0) 1 else frag_outputs_mask;
    if (pulled_terrain) {
        var k: u32 = 0;
        while (k < 8) : (k += 1) {
            if ((eff_mask & (@as(u8, 1) << @intCast(k))) != 0) {
                try out.writeAll("vec4 anvil_fragData");
                try out.writeU32(k);
                try out.writeAll(" = vec4(0.0);\n");
            }
        }
        return;
    }
    var seq_loc: u32 = 0;
    var k: u32 = 0;
    while (k < 8) : (k += 1) {
        if ((eff_mask & (@as(u8, 1) << @intCast(k))) != 0) {
            if (directives.drawbuffers_count > 0) {
                if (findDrawbufferLocation(directives, k)) |loc| {
                    try out.writeAll("layout(location = ");
                    try out.writeU32(loc);
                    try out.writeAll(") out vec4 anvil_fragData");
                    try out.writeU32(k);
                    try out.writeAll(";\n");
                } else {
                    try out.writeAll("vec4 anvil_fragData");
                    try out.writeU32(k);
                    try out.writeAll(" = vec4(0.0);\n");
                }
            } else {
                try out.writeAll("layout(location = ");
                try out.writeU32(seq_loc);
                try out.writeAll(") out vec4 anvil_fragData");
                try out.writeU32(k);
                try out.writeAll(";\n");
                seq_loc += 1;
            }
        }
    }
}

fn emitAdaptedHeaderV3(
    out: *OutWriter,
    target_version: u32,
    stage_kind: u32,
    pass1: *const Pass1State,
) PreprocessError!void {
    try out.writeAll("#version ");
    try out.writeU32(target_version);
    try out.writeByte('\n');
    if (pass1.ext_len > 0) {
        try out.writeAll(pass1.ext_buf[0..pass1.ext_len]);
    }
    try out.writeAll(
        "struct anvil_FogParameters {\n" ++
            "    vec4 color;\n" ++
            "    float density;\n" ++
            "    float start;\n" ++
            "    float end;\n" ++
            "    float scale;\n" ++
            "};\n" ++
            "const anvil_FogParameters anvil_Fog = anvil_FogParameters(vec4(0.7, 0.8, 1.0, 1.0), 0.0, 0.0, 128.0, 1.0 / 128.0);\n" ++
            "#define gl_Fog anvil_Fog\n" ++
            "layout(std140, binding = 0) uniform AnvilIrisBuiltins {\n" ++
            "    mat4 anvil_ModelViewMatrix;\n" ++
            "    mat4 anvil_ProjectionMatrix;\n" ++
            "    mat4 anvil_ModelViewProjectionMatrix;\n" ++
            "    mat3 anvil_NormalMatrix;\n" ++
            "    vec4 anvil_ChunkOffset;\n" ++
            "    vec3 anvil_CameraPosition;\n" ++
            "    float anvil_FrameTimeCounter;\n" ++
            "};\n" ++
            "const mat4 anvil_TextureMatrix[8] = mat4[8](mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0));\n" ++
            "#define gl_ModelViewMatrix anvil_ModelViewMatrix\n" ++
            "#define gl_ProjectionMatrix anvil_ProjectionMatrix\n" ++
            "#define gl_ModelViewProjectionMatrix anvil_ModelViewProjectionMatrix\n" ++
            "#define gl_ModelViewMatrixInverse inverse(anvil_ModelViewMatrix)\n" ++
            "#define gl_ProjectionMatrixInverse inverse(anvil_ProjectionMatrix)\n" ++
            "#define gl_ModelViewProjectionMatrixInverse inverse(anvil_ProjectionMatrix * anvil_ModelViewMatrix)\n" ++
            "#define gl_NormalMatrix anvil_NormalMatrix\n" ++
            "#define gl_TextureMatrix anvil_TextureMatrix\n" ++
            "vec4 anvil_shadow2D(sampler2DShadow s, vec3 c) { return vec4(texture(s, c)); }\n" ++
            "vec4 anvil_shadow2DLod(sampler2DShadow s, vec3 c, float l) { return vec4(textureLod(s, c, l)); }\n" ++
            "vec4 anvil_shadow2DGrad(sampler2DShadow s, vec3 c, vec2 dx, vec2 dy) { return vec4(textureGrad(s, c, dx, dy)); }\n" ++
            "vec4 anvil_shadow2DProj(sampler2DShadow s, vec4 c) { return vec4(textureProj(s, c)); }\n" ++
            "vec4 anvil_shadow2DProjLod(sampler2DShadow s, vec4 c, float l) { return vec4(textureProjLod(s, c, l)); }\n",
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
                "#define gl_MultiTexCoord2 vec4(0.0, 0.0, 0.0, 1.0)\n" ++
                "#define gl_MultiTexCoord3 vec4(0.0, 0.0, 0.0, 1.0)\n" ++
                "#define gl_SecondaryColor vec4(0.0, 0.0, 0.0, 1.0)\n" ++
                "#define gl_FogCoord 0.0\n" ++
                "#define ftransform() (anvil_ModelViewProjectionMatrix * anvil_in_Position)\n",
        );
    } else {
        try out.writeAll("#define gl_Color vec4(1.0, 1.0, 1.0, 1.0)\n");
        try emitFragOutputs(out, &pass1.directives, pass1.frag_outputs_mask, false, false);
    }

    try emitOptionalLegacyVaryings(out, stage_kind, pass1);

    const uniforms = pass1.uniforms[0..pass1.uniform_count];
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

fn emitAdaptedHeaderV4(
    out: *OutWriter,
    target_version: u32,
    stage_kind: u32,
    flags: u32,
    pass1: *const Pass1State,
) PreprocessError!void {
    try out.writeAll("#version ");
    try out.writeU32(target_version);
    try out.writeByte('\n');
    if (pass1.ext_len > 0) {
        try out.writeAll(pass1.ext_buf[0..pass1.ext_len]);
    }
    try out.writeAll(
        "struct anvil_FogParameters {\n" ++
            "    vec4 color;\n" ++
            "    float density;\n" ++
            "    float start;\n" ++
            "    float end;\n" ++
            "    float scale;\n" ++
            "};\n" ++
            "const anvil_FogParameters anvil_Fog = anvil_FogParameters(vec4(0.7, 0.8, 1.0, 1.0), 0.0, 0.0, 128.0, 1.0 / 128.0);\n" ++
            "#define gl_Fog anvil_Fog\n" ++
            "layout(std140, binding = 0) uniform AnvilIrisBuiltins {\n" ++
            "    mat4 anvil_ModelViewMatrix;\n" ++
            "    mat4 anvil_ProjectionMatrix;\n" ++
            "    mat4 anvil_ModelViewProjectionMatrix;\n" ++
            "    mat3 anvil_NormalMatrix;\n" ++
            "    vec4 anvil_ChunkOffset;\n" ++
            "    vec3 anvil_CameraPosition;\n" ++
            "    float anvil_FrameTimeCounter;\n" ++
            "    mat4 anvil_GbufferProjectionInverse;\n" ++
            "    mat4 anvil_GbufferModelViewInverse;\n" ++
            "    mat4 anvil_ShadowModelViewProjection;\n" ++
            "    vec3 anvil_SunPosition;\n" ++
            "    float anvil_ShadowBias;\n" ++
            "};\n" ++
            "const mat4 anvil_TextureMatrix[8] = mat4[8](mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0));\n" ++
            "#define gl_ModelViewMatrix anvil_ModelViewMatrix\n" ++
            "#define gl_ProjectionMatrix anvil_ProjectionMatrix\n" ++
            "#define gl_ModelViewProjectionMatrix anvil_ModelViewProjectionMatrix\n" ++
            "#define gl_ModelViewMatrixInverse anvil_GbufferModelViewInverse\n" ++
            "#define gl_ProjectionMatrixInverse anvil_GbufferProjectionInverse\n" ++
            "#define gl_ModelViewProjectionMatrixInverse inverse(anvil_ProjectionMatrix * anvil_ModelViewMatrix)\n" ++
            "#define gl_NormalMatrix anvil_NormalMatrix\n" ++
            "#define gl_TextureMatrix anvil_TextureMatrix\n",
    );

    if ((flags & FLAG_V4_LOWER_SHADOW_SAMPLER) != 0) {
        try out.writeAll(
            "vec4 anvil_shadow2D(sampler2D s, vec3 c) { return vec4(c.z >= texture(s, c.xy).r - anvil_ShadowBias ? 1.0 : 0.0); }\n" ++
                "vec4 anvil_shadow2DLod(sampler2D s, vec3 c, float l) { return vec4(c.z >= textureLod(s, c.xy, l).r - anvil_ShadowBias ? 1.0 : 0.0); }\n" ++
                "vec4 anvil_shadow2DGrad(sampler2D s, vec3 c, vec2 dx, vec2 dy) { return vec4(c.z >= textureGrad(s, c.xy, dx, dy).r - anvil_ShadowBias ? 1.0 : 0.0); }\n" ++
                "vec4 anvil_shadow2DProj(sampler2D s, vec4 c) { vec3 p = c.xyz / max(c.w, 1e-6); return anvil_shadow2D(s, p); }\n" ++
                "vec4 anvil_shadow2DProjLod(sampler2D s, vec4 c, float l) { vec3 p = c.xyz / max(c.w, 1e-6); return anvil_shadow2DLod(s, p, l); }\n",
        );
    } else {
        try out.writeAll(
            "vec4 anvil_shadow2D(sampler2DShadow s, vec3 c) { return vec4(texture(s, c)); }\n" ++
                "vec4 anvil_shadow2DLod(sampler2DShadow s, vec3 c, float l) { return vec4(textureLod(s, c, l)); }\n" ++
                "vec4 anvil_shadow2DGrad(sampler2DShadow s, vec3 c, vec2 dx, vec2 dy) { return vec4(textureGrad(s, c, dx, dy)); }\n" ++
                "vec4 anvil_shadow2DProj(sampler2DShadow s, vec4 c) { return vec4(textureProj(s, c)); }\n" ++
                "vec4 anvil_shadow2DProjLod(sampler2DShadow s, vec4 c, float l) { return vec4(textureProjLod(s, c, l)); }\n",
        );
    }

    if (stage_kind == STAGE_VERTEX) {
        if ((flags & FLAG_V4_FULLSCREEN_PASS) != 0) {
            try out.writeAll(
                "#define anvil_fullscreen_uv vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2)\n" ++
                    "#define gl_Vertex vec4(anvil_fullscreen_uv, 0.0, 1.0)\n" ++
                    "#define gl_Color vec4(1.0, 1.0, 1.0, 1.0)\n" ++
                    "#define gl_Normal vec3(0.0, 0.0, 1.0)\n" ++
                    "#define gl_MultiTexCoord0 vec4(anvil_fullscreen_uv, 0.0, 1.0)\n" ++
                    "#define gl_MultiTexCoord1 vec4(0.0, 0.0, 0.0, 1.0)\n" ++
                    "#define ftransform() (anvil_ModelViewProjectionMatrix * gl_Vertex)\n",
            );
        } else if ((flags & FLAG_V4_PULLED_TERRAIN_PASS) != 0) {
            try out.writeAll(
                "layout(std140, binding = 2) uniform ChunkSection {\n" ++
                    "    ivec3 anvil_ChunkPosition;\n" ++
                    "    float anvil_ChunkVisibility;\n" ++
                    "    ivec2 anvil_BufferStartOffsets;\n" ++
                    "};\n" ++
                    "uniform usamplerBuffer TerrainVertexBuffer;\n" ++
                    "vec4 anvil_unpackUnorm4x8(uint p) {\n" ++
                    "    return vec4(float(p & 0xFFu), float((p >> 8u) & 0xFFu), float((p >> 16u) & 0xFFu), float((p >> 24u) & 0xFFu)) / 255.0;\n" ++
                    "}\n" ++
                    "vec4 anvil_pullPosition() {\n" ++
                    "    int faceId = gl_VertexIndex >> 2;\n" ++
                    "    int cornerId = gl_VertexIndex & 3;\n" ++
                    "    int startOff = anvil_BufferStartOffsets.x + faceId * 2;\n" ++
                    "    uvec4 pd1 = texelFetch(TerrainVertexBuffer, startOff);\n" ++
                    "    uvec4 pd2 = texelFetch(TerrainVertexBuffer, startOff + 1);\n" ++
                    "    int posPacked = int(pd1.x);\n" ++
                    "    int bakedOff = anvil_BufferStartOffsets.y + int(pd2.y) * 8 + cornerId * 2;\n" ++
                    "    vec4 b1 = uintBitsToFloat(texelFetch(TerrainVertexBuffer, bakedOff));\n" ++
                    "    vec3 localPos = vec3(float((posPacked & 0xFF) - 7), float(((posPacked >> 8) & 0xFF) - 7), float(((posPacked >> 16) & 0xFF) - 7)) / 15.0 + b1.xyz;\n" ++
                    "    vec3 relPos = localPos + (vec3(anvil_ChunkPosition) - anvil_CameraPosition) + anvil_ChunkOffset.xyz;\n" ++
                    "    return vec4(relPos, 1.0);\n" ++
                    "}\n" ++
                    "vec4 anvil_pullColor() {\n" ++
                    "    int faceId = gl_VertexIndex >> 2;\n" ++
                    "    int cornerId = gl_VertexIndex & 3;\n" ++
                    "    int startOff = anvil_BufferStartOffsets.x + faceId * 2;\n" ++
                    "    uvec4 pd1 = texelFetch(TerrainVertexBuffer, startOff);\n" ++
                    "    uint br = (pd1.z >> (8u * uint(cornerId))) & 0xFFu;\n" ++
                    "    return vec4(anvil_unpackUnorm4x8(pd1.y).yzw * (float(br) / 255.0), 1.0);\n" ++
                    "}\n" ++
                    "vec4 anvil_pullTexCoord0() {\n" ++
                    "    int faceId = gl_VertexIndex >> 2;\n" ++
                    "    int cornerId = gl_VertexIndex & 3;\n" ++
                    "    int startOff = anvil_BufferStartOffsets.x + faceId * 2;\n" ++
                    "    uvec4 pd2 = texelFetch(TerrainVertexBuffer, startOff + 1);\n" ++
                    "    int bakedOff = anvil_BufferStartOffsets.y + int(pd2.y) * 8 + cornerId * 2;\n" ++
                    "    vec4 b1 = uintBitsToFloat(texelFetch(TerrainVertexBuffer, bakedOff));\n" ++
                    "    float v = uintBitsToFloat(texelFetch(TerrainVertexBuffer, bakedOff + 1).r);\n" ++
                    "    return vec4(b1.w, v, 0.0, 1.0);\n" ++
                    "}\n" ++
                    "#define gl_Vertex anvil_pullPosition()\n" ++
                    "#define gl_Color anvil_pullColor()\n" ++
                    "#define gl_Normal vec3(0.0, 1.0, 0.0)\n" ++
                    "#define gl_MultiTexCoord0 anvil_pullTexCoord0()\n" ++
                    "#define gl_MultiTexCoord1 vec4(0.0, 0.0, 0.0, 1.0)\n" ++
                    "#define ftransform() (anvil_ModelViewProjectionMatrix * anvil_pullPosition())\n",
            );
        } else {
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
        }
    } else {
        try out.writeAll("#define gl_Color vec4(1.0, 1.0, 1.0, 1.0)\n");
        try emitFragOutputs(
            out,
            &pass1.directives,
            pass1.frag_outputs_mask,
            (flags & FLAG_V4_PULLED_TERRAIN_PASS) != 0,
            true,
        );
    }

    if (stage_kind == STAGE_VERTEX) {
        try out.writeAll(
            "#define gl_MultiTexCoord2 vec4(0.0, 0.0, 0.0, 1.0)\n" ++
                "#define gl_MultiTexCoord3 vec4(0.0, 0.0, 0.0, 1.0)\n" ++
                "#define gl_SecondaryColor vec4(0.0, 0.0, 0.0, 1.0)\n" ++
                "#define gl_FogCoord 0.0\n",
        );
    }
    try emitOptionalLegacyVaryings(out, stage_kind, pass1);

    const uniforms = pass1.uniforms[0..pass1.uniform_count];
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
    var cond_stack: [MAX_COND_DEPTH]CondFrame = undefined;
    var cond_depth: usize = 0;
    const lower_shadow = state.v4_mode and ((state.flags & FLAG_V4_LOWER_SHADOW_SAMPLER) != 0);

    while (nextPhysicalLine(content, &cursor)) |raw_line| {
        const active = if (state.do_adapt) isCondActive(cond_depth, &cond_stack) else true;
        const stripped = try stripCommentsAndScanDirectives(raw_line, &in_block, &code_buf, null);
        const trimmed = trimHorizontal(stripped);

        if (trimmed.len > 0 and trimmed[0] == '#') {
            const after_hash = trimLeadingHorizontal(trimmed[1..]);
            if (state.do_adapt) {
                if (handleCondDirective(after_hash, &cond_stack, &cond_depth, &state.macros, state.target_version)) {
                    continue;
                }
                if (!active) continue;
                if (startsWithKeyword(after_hash, "define")) {
                    handleDefineDirective(after_hash[6..], &state.macros);
                    try writeRewrittenExpressions(out, trimmed, lower_shadow);
                    try out.writeByte('\n');
                    continue;
                }
                if (startsWithKeyword(after_hash, "undef")) {
                    handleUndefDirective(after_hash[5..], &state.macros);
                    try writeRewrittenExpressions(out, trimmed, lower_shadow);
                    try out.writeByte('\n');
                    continue;
                }
            }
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
            if (startsWithKeyword(after_hash, "version") or startsWithKeyword(after_hash, "extension")) {
                if (!state.do_adapt) {
                    try out.writeAll(raw_line);
                    try out.writeByte('\n');
                }
                continue;
            }
            if (state.do_adapt) {
                try writeRewrittenExpressions(out, trimmed, lower_shadow);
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

        if (!active or trimmed.len == 0) continue;

        if (try tryRewriteUniformLine(trimmed, state, out)) continue;
        if (try tryRewriteAttributeLine(trimmed, state, out)) continue;
        if (try tryRewriteVaryingLine(trimmed, state, out)) continue;

        try writeRewrittenExpressions(out, trimmed, lower_shadow);
        try out.writeByte('\n');
    }
}

fn classifyStd140Type(t: []const u8) Std140TypeInfo {
    if (std.mem.eql(u8, t, "float")) return .{ .type_id = GLSL_TYPE_FLOAT, .base_align = 4, .elem_size = 4, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "vec2")) return .{ .type_id = GLSL_TYPE_VEC2, .base_align = 8, .elem_size = 8, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "vec3")) return .{ .type_id = GLSL_TYPE_VEC3, .base_align = 16, .elem_size = 12, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "vec4")) return .{ .type_id = GLSL_TYPE_VEC4, .base_align = 16, .elem_size = 16, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "int")) return .{ .type_id = GLSL_TYPE_INT, .base_align = 4, .elem_size = 4, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "ivec2")) return .{ .type_id = GLSL_TYPE_IVEC2, .base_align = 8, .elem_size = 8, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "ivec3")) return .{ .type_id = GLSL_TYPE_IVEC3, .base_align = 16, .elem_size = 12, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "ivec4")) return .{ .type_id = GLSL_TYPE_IVEC4, .base_align = 16, .elem_size = 16, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "uint")) return .{ .type_id = GLSL_TYPE_UINT, .base_align = 4, .elem_size = 4, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "uvec2")) return .{ .type_id = GLSL_TYPE_UVEC2, .base_align = 8, .elem_size = 8, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "uvec3")) return .{ .type_id = GLSL_TYPE_UVEC3, .base_align = 16, .elem_size = 12, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "uvec4")) return .{ .type_id = GLSL_TYPE_UVEC4, .base_align = 16, .elem_size = 16, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "bool")) return .{ .type_id = GLSL_TYPE_BOOL, .base_align = 4, .elem_size = 4, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "bvec2")) return .{ .type_id = GLSL_TYPE_BVEC2, .base_align = 8, .elem_size = 8, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "bvec3")) return .{ .type_id = GLSL_TYPE_BVEC3, .base_align = 16, .elem_size = 12, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "bvec4")) return .{ .type_id = GLSL_TYPE_BVEC4, .base_align = 16, .elem_size = 16, .is_matrix = false, .matrix_cols = 0 };
    if (std.mem.eql(u8, t, "mat2") or std.mem.eql(u8, t, "mat2x2") or std.mem.eql(u8, t, "mat2x3") or std.mem.eql(u8, t, "mat2x4")) {
        return .{ .type_id = GLSL_TYPE_MAT2, .base_align = 16, .elem_size = 32, .is_matrix = true, .matrix_cols = 2 };
    }
    if (std.mem.eql(u8, t, "mat3") or std.mem.eql(u8, t, "mat3x2") or std.mem.eql(u8, t, "mat3x3") or std.mem.eql(u8, t, "mat3x4")) {
        return .{ .type_id = GLSL_TYPE_MAT3, .base_align = 16, .elem_size = 48, .is_matrix = true, .matrix_cols = 3 };
    }
    if (std.mem.eql(u8, t, "mat4") or std.mem.eql(u8, t, "mat4x2") or std.mem.eql(u8, t, "mat4x3") or std.mem.eql(u8, t, "mat4x4")) {
        return .{ .type_id = GLSL_TYPE_MAT4, .base_align = 16, .elem_size = 64, .is_matrix = true, .matrix_cols = 4 };
    }
    return .{ .type_id = GLSL_TYPE_UNKNOWN, .base_align = 16, .elem_size = 16, .is_matrix = false, .matrix_cols = 0 };
}

fn parseArraySuffixCount(arr_suffix: []const u8) struct { is_array: bool, count: u32 } {
    if (arr_suffix.len == 0) return .{ .is_array = false, .count = 1 };
    const open = std.mem.indexOfScalar(u8, arr_suffix, '[') orelse return .{ .is_array = false, .count = 1 };
    const close = std.mem.indexOfScalarPos(u8, arr_suffix, open + 1, ']') orelse return .{ .is_array = true, .count = 1 };
    const inner = trimHorizontal(arr_suffix[open + 1 .. close]);
    const parsed = std.fmt.parseUnsigned(u32, inner, 10) catch 1;
    return .{ .is_array = true, .count = if (parsed == 0) 1 else parsed };
}

fn validateInputsAndRunPass1(
    blob: []const u8,
    files: []const FileEntry,
    cfg: PreprocessConfig,
    pass1: *Pass1State,
) PreprocessError!u32 {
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

    var active_stack: [MAX_INCLUDE_STACK]u32 = undefined;
    active_stack[0] = cfg.entry_file_index;
    try walkPass1(blob, files, cfg.entry_file_index, 0, eff_max_depth, &active_stack, 1, pass1);
    return eff_max_depth;
}

pub fn preprocessGlsl(
    blob: []const u8,
    files: []const FileEntry,
    cfg: PreprocessConfig,
    out_glsl: []u8,
) PreprocessError!PreprocessResult {
    const target_ver: u32 = if (cfg.target_glsl_version == 0) 450 else cfg.target_glsl_version;
    var pass1: Pass1State = .{ .fault_mode = cfg.fault_mode, .target_version = target_ver };
    const eff_max_depth = try validateInputsAndRunPass1(blob, files, cfg, &pass1);

    const ver = pass1.directives.detected_source_version;
    const is_legacy = pass1.saw_compatibility or
        ver == 0 or ver == 110 or ver == 120 or ver == 130 or ver == 140 or ver == 150 or ver == 330;
    const do_adapt = ((cfg.flags & FLAG_ADAPT_LEGACY_GLSL) != 0) and is_legacy;
    if (do_adapt) {
        pass1.directives.directive_flags |= FLAG_LEGACY_LOWERED;
    }

    var writer: OutWriter = .{ .buf = out_glsl };
    if (do_adapt) {
        try emitAdaptedHeaderV3(
            &writer,
            target_ver,
            cfg.stage_kind,
            &pass1,
        );
    }

    var pass2: Pass2State = .{
        .stage_kind = cfg.stage_kind,
        .fault_mode = cfg.fault_mode,
        .flags = cfg.flags,
        .v4_mode = false,
        .do_adapt = do_adapt,
        .target_version = target_ver,
    };
    finalizeVaryingLocations(&pass1, &pass2);
    var active_stack: [MAX_INCLUDE_STACK]u32 = undefined;
    active_stack[0] = cfg.entry_file_index;
    try walkPass2(blob, files, cfg.entry_file_index, 0, eff_max_depth, &active_stack, 1, &pass2, &writer);

    return .{
        .out_len = @intCast(writer.pos),
        .directives = pass1.directives,
        .bytes_scanned = pass1.bytes_scanned,
        .includes_expanded = pass1.directives.includes_resolved,
    };
}

pub fn preprocessGlslV4(
    blob: []const u8,
    files: []const FileEntry,
    cfg: PreprocessConfig,
    out_glsl: []u8,
    out_uniforms: []UniformVarV4,
    out_uniform_names: []u8,
) PreprocessError!PreprocessResultV4 {
    const target_ver: u32 = if (cfg.target_glsl_version == 0) 450 else cfg.target_glsl_version;
    var pass1: Pass1State = .{ .fault_mode = cfg.fault_mode, .target_version = target_ver };
    const eff_max_depth = try validateInputsAndRunPass1(blob, files, cfg, &pass1);

    const v4_flags = cfg.flags & (FLAG_V4_FULLSCREEN_PASS | FLAG_V4_LOWER_SHADOW_SAMPLER | FLAG_V4_PULLED_TERRAIN_PASS);
    const ver = pass1.directives.detected_source_version;
    const is_legacy = pass1.saw_compatibility or
        ver == 0 or ver == 110 or ver == 120 or ver == 130 or ver == 140 or ver == 150 or ver == 330;
    const do_adapt = ((cfg.flags & FLAG_ADAPT_LEGACY_GLSL) != 0 and (is_legacy or pass1.uniform_count > 0 or v4_flags != 0)) or (v4_flags != 0);
    if (((cfg.flags & FLAG_ADAPT_LEGACY_GLSL) != 0) and is_legacy) {
        pass1.directives.directive_flags |= FLAG_LEGACY_LOWERED;
    }

    var ubo_cursor: u32 = 0;
    var names_pos: usize = 0;
    var temp_vars: [MAX_UNIFORMS]UniformVarV4 = undefined;

    for (pass1.uniforms[0..pass1.uniform_count], 0..) |uf, idx| {
        const tinfo = classifyStd140Type(uf.type_name);
        const arr_info = parseArraySuffixCount(uf.array_suffix);
        var field_offset: u32 = 0;
        var field_size: u32 = 0;
        if (arr_info.is_array) {
            const arr_align = @max(tinfo.base_align, @as(u32, 16));
            const elem_stride = alignUp(tinfo.elem_size, 16);
            field_offset = alignUp(ubo_cursor, arr_align);
            field_size = elem_stride * arr_info.count;
            ubo_cursor = alignUp(field_offset + field_size, 16);
        } else if (tinfo.is_matrix) {
            field_offset = alignUp(ubo_cursor, 16);
            field_size = tinfo.matrix_cols * 16;
            ubo_cursor = field_offset + field_size;
        } else {
            field_offset = alignUp(ubo_cursor, tinfo.base_align);
            field_size = tinfo.elem_size;
            ubo_cursor = field_offset + field_size;
        }

        temp_vars[idx] = .{
            .name_offset = @intCast(names_pos),
            .name_len = @intCast(uf.name.len),
            .glsl_type_id = tinfo.type_id,
            .std140_offset = field_offset,
            .std140_size = field_size,
            .array_count = arr_info.count,
        };
        names_pos += uf.name.len;
    }

    const pack_total_bytes: u32 = if (pass1.uniform_count == 0) 0 else alignUp(ubo_cursor, 16);
    const layout: ProgramLayoutV4 = .{
        .pack_ubo_total_bytes = pack_total_bytes,
        .uniform_var_count = @intCast(pass1.uniform_count),
        .sampled_colortex_mask = pass1.sampled_colortex_mask,
        .sampled_depthtex_mask = pass1.sampled_depthtex_mask,
        .sampled_shadowtex_mask = pass1.sampled_shadowtex_mask,
        .unsupported_feature_flags = pass1.unsupported_feature_flags,
    };

    if (pass1.uniform_count > out_uniforms.len or names_pos > out_uniform_names.len) {
        return error.BufferTooSmall;
    }

    for (pass1.uniforms[0..pass1.uniform_count], 0..) |uf, idx| {
        const uv = temp_vars[idx];
        out_uniforms[idx] = uv;
        if (uf.name.len > 0) {
            @memcpy(out_uniform_names[uv.name_offset .. uv.name_offset + uv.name_len], uf.name);
        }
    }

    var writer: OutWriter = .{ .buf = out_glsl };
    if (do_adapt) {
        try emitAdaptedHeaderV4(
            &writer,
            target_ver,
            cfg.stage_kind,
            cfg.flags,
            &pass1,
        );
    }

    var pass2: Pass2State = .{
        .stage_kind = cfg.stage_kind,
        .fault_mode = cfg.fault_mode,
        .flags = cfg.flags,
        .v4_mode = true,
        .do_adapt = do_adapt,
        .target_version = target_ver,
    };
    finalizeVaryingLocations(&pass1, &pass2);
    var active_stack: [MAX_INCLUDE_STACK]u32 = undefined;
    active_stack[0] = cfg.entry_file_index;
    try walkPass2(blob, files, cfg.entry_file_index, 0, eff_max_depth, &active_stack, 1, &pass2, &writer);

    return .{
        .out_len = @intCast(writer.pos),
        .directives = pass1.directives,
        .layout = layout,
        .bytes_scanned = pass1.bytes_scanned,
        .includes_expanded = pass1.directives.includes_resolved,
    };
}
