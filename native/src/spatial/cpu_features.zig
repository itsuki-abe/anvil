const std = @import("std");
const builtin = @import("builtin");

pub const SimdLevel = enum(u32) {
    scalar_or_sse2 = 0,
    avx2 = 1,
    neon = 2,
};

pub const SimdOverride = enum(u32) {
    auto = 0,
    force_baseline = 1,
    force_avx2 = 2,

    pub fn fromRaw(raw: u32) ?SimdOverride {
        return switch (raw) {
            0 => .auto,
            1 => .force_baseline,
            2 => .force_avx2,
            else => null,
        };
    }
};

const STATE_UNINITIALIZED: u32 = 0;

var dispatch_state: std.atomic.Value(u32) = std.atomic.Value(u32).init(STATE_UNINITIALIZED);

const CpuidRegs = struct {
    eax: u32,
    ebx: u32,
    ecx: u32,
    edx: u32,
};

fn x86Cpuid(leaf: u32, subleaf: u32) CpuidRegs {
    var eax: u32 = undefined;
    var ebx: u32 = undefined;
    var ecx: u32 = undefined;
    var edx: u32 = undefined;
    asm volatile ("cpuid"
        : [eax] "={eax}" (eax),
          [ebx] "={ebx}" (ebx),
          [ecx] "={ecx}" (ecx),
          [edx] "={edx}" (edx),
        : [in_eax] "{eax}" (leaf),
          [in_ecx] "{ecx}" (subleaf),
    );
    return .{ .eax = eax, .ebx = ebx, .ecx = ecx, .edx = edx };
}

fn x86Xgetbv0() u64 {
    var eax: u32 = undefined;
    var edx: u32 = undefined;
    asm volatile ("xgetbv"
        : [eax] "={eax}" (eax),
          [edx] "={edx}" (edx),
        : [in_ecx] "{ecx}" (@as(u32, 0)),
    );
    return (@as(u64, edx) << 32) | @as(u64, eax);
}

pub fn evaluateX86SimdFromRegs(max_leaf: u32, leaf1_ecx: u32, xcr0: u64, leaf7_ebx: u32) SimdLevel {
    if (max_leaf < 7) return .scalar_or_sse2;
    const osxsave_bit: u32 = 1 << 27;
    const avx_bit: u32 = 1 << 28;
    const required_ecx = osxsave_bit | avx_bit;
    if ((leaf1_ecx & required_ecx) != required_ecx) return .scalar_or_sse2;
    if ((xcr0 & 0x6) != 0x6) return .scalar_or_sse2;
    const avx2_bit: u32 = 1 << 5;
    if ((leaf7_ebx & avx2_bit) == 0) return .scalar_or_sse2;
    return .avx2;
}

pub fn detectHardwareSimdLevel() SimdLevel {
    return switch (builtin.cpu.arch) {
        .x86_64 => blk: {
            const leaf0 = x86Cpuid(0, 0);
            if (leaf0.eax < 7) break :blk .scalar_or_sse2;
            const leaf1 = x86Cpuid(1, 0);
            const osxsave_bit: u32 = 1 << 27;
            const avx_bit: u32 = 1 << 28;
            if ((leaf1.ecx & (osxsave_bit | avx_bit)) != (osxsave_bit | avx_bit)) {
                break :blk .scalar_or_sse2;
            }
            const xcr0 = x86Xgetbv0();
            const leaf7 = x86Cpuid(7, 0);
            break :blk evaluateX86SimdFromRegs(leaf0.eax, leaf1.ecx, xcr0, leaf7.ebx);
        },
        .aarch64 => .neon,
        else => .scalar_or_sse2,
    };
}

fn encodeState(active: SimdLevel, hw: SimdLevel, mode: SimdOverride) u32 {
    return @as(u32, 1) |
        (@as(u32, @intFromEnum(active)) << 1) |
        (@as(u32, @intFromEnum(hw)) << 4) |
        (@as(u32, @intFromEnum(mode)) << 8);
}

fn ensureInitialized() u32 {
    const cur = dispatch_state.load(.acquire);
    if (cur != STATE_UNINITIALIZED) return cur;
    const hw = detectHardwareSimdLevel();
    const init_val = encodeState(hw, hw, .auto);
    if (dispatch_state.cmpxchgStrong(STATE_UNINITIALIZED, init_val, .acq_rel, .acquire)) |existing| {
        return existing;
    }
    return init_val;
}

pub fn hardwareSimdLevel() SimdLevel {
    const s = ensureInitialized();
    return @enumFromInt((s >> 4) & 0x7);
}

pub fn activeSimdLevel() SimdLevel {
    const s = ensureInitialized();
    return @enumFromInt((s >> 1) & 0x7);
}

pub fn setSimdOverride(raw_mode: u32) bool {
    const mode = SimdOverride.fromRaw(raw_mode) orelse return false;
    const hw = hardwareSimdLevel();
    const next_active: SimdLevel = switch (mode) {
        .auto => hw,
        .force_baseline => .scalar_or_sse2,
        .force_avx2 => blk: {
            if (builtin.cpu.arch != .x86_64 or hw != .avx2) return false;
            break :blk .avx2;
        },
    };
    dispatch_state.store(encodeState(next_active, hw, mode), .release);
    return true;
}

test "x86 cpuid and xgetbv register gate truth table" {
    const osxsave: u32 = 1 << 27;
    const avx: u32 = 1 << 28;
    const avx2: u32 = 1 << 5;

    try std.testing.expectEqual(SimdLevel.avx2, evaluateX86SimdFromRegs(7, osxsave | avx, 0x7, avx2));
    try std.testing.expectEqual(SimdLevel.scalar_or_sse2, evaluateX86SimdFromRegs(6, osxsave | avx, 0x7, avx2));
    try std.testing.expectEqual(SimdLevel.scalar_or_sse2, evaluateX86SimdFromRegs(7, avx, 0x7, avx2));
    try std.testing.expectEqual(SimdLevel.scalar_or_sse2, evaluateX86SimdFromRegs(7, osxsave, 0x7, avx2));
    try std.testing.expectEqual(SimdLevel.scalar_or_sse2, evaluateX86SimdFromRegs(7, osxsave | avx, 0x2, avx2));
    try std.testing.expectEqual(SimdLevel.scalar_or_sse2, evaluateX86SimdFromRegs(7, osxsave | avx, 0x4, avx2));
    try std.testing.expectEqual(SimdLevel.scalar_or_sse2, evaluateX86SimdFromRegs(7, osxsave | avx, 0x7, 0));
}

test "runtime hardware detection and override switching roundtrip" {
    defer _ = setSimdOverride(@intFromEnum(SimdOverride.auto));

    const hw = hardwareSimdLevel();
    try std.testing.expectEqual(hw, activeSimdLevel());
    try std.testing.expect(!setSimdOverride(99));

    try std.testing.expect(setSimdOverride(@intFromEnum(SimdOverride.force_baseline)));
    try std.testing.expectEqual(SimdLevel.scalar_or_sse2, activeSimdLevel());

    if (builtin.cpu.arch == .x86_64 and hw == .avx2) {
        try std.testing.expect(setSimdOverride(@intFromEnum(SimdOverride.force_avx2)));
        try std.testing.expectEqual(SimdLevel.avx2, activeSimdLevel());
    } else {
        try std.testing.expect(!setSimdOverride(@intFromEnum(SimdOverride.force_avx2)));
    }

    try std.testing.expect(setSimdOverride(@intFromEnum(SimdOverride.auto)));
    try std.testing.expectEqual(hw, activeSimdLevel());
}
