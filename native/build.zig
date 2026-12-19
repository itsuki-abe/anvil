const std = @import("std");

const TargetSpec = struct {
    dir: []const u8,
    query: std.Target.Query,
};

const cross_targets = [_]TargetSpec{
    .{ .dir = "natives/linux-x86_64", .query = .{ .cpu_arch = .x86_64, .os_tag = .linux, .abi = .gnu } },
    .{ .dir = "natives/linux-aarch64", .query = .{ .cpu_arch = .aarch64, .os_tag = .linux, .abi = .gnu } },
    .{ .dir = "natives/windows-x86_64", .query = .{ .cpu_arch = .x86_64, .os_tag = .windows, .abi = .gnu } },
    .{ .dir = "natives/windows-aarch64", .query = .{ .cpu_arch = .aarch64, .os_tag = .windows, .abi = .gnu } },
    .{ .dir = "natives/macos-x86_64", .query = .{ .cpu_arch = .x86_64, .os_tag = .macos } },
    .{ .dir = "natives/macos-aarch64", .query = .{ .cpu_arch = .aarch64, .os_tag = .macos } },
};

const public_headers = [_][]const u8{
    "anvil.h",
    "anvil_worldgen.h",
    "anvil_lightredstone.h",
    "anvil_asset.h",
    "anvil_network.h",
    "anvil_spatial_v2.h",
    "anvil_chunkrender.h",
    "anvil_culling.h",
    "anvil_batch.h",
    "anvil_shader.h",
    "anvil_mesher_v4.h",
    "anvil_occlusion_v4.h",
    "anvil_shader_v4.h",
    "anvil_explosion_v4.h",
    "anvil_aquifer_v4.h",
};

fn resolveAvx2Target(b: *std.Build, base: std.Build.ResolvedTarget) std.Build.ResolvedTarget {
    if (base.result.cpu.arch != .x86_64) return base;
    var q = base.query;
    q.cpu_features_add.addFeature(@intFromEnum(std.Target.x86.Feature.avx));
    q.cpu_features_add.addFeature(@intFromEnum(std.Target.x86.Feature.avx2));
    return b.resolveTargetQuery(q);
}

pub fn build(b: *std.Build) void {
    const target = b.standardTargetOptions(.{});
    const optimize = b.standardOptimizeOption(.{});
    const strip_symbols = b.option(bool, "strip", "Strip symbol tables from shared libraries") orelse (optimize != .Debug);

    const abi_mod = b.createModule(.{
        .root_source_file = b.path("src/abi.zig"),
        .target = target,
        .optimize = optimize,
    });

    const avx2_mod = b.createModule(.{
        .root_source_file = b.path("src/spatial/avx2_kernels.zig"),
        .target = resolveAvx2Target(b, target),
        .optimize = optimize,
        .imports = &.{
            .{ .name = "abi", .module = abi_mod },
        },
    });

    const core_mod = b.addModule("anvil", .{
        .root_source_file = b.path("src/root.zig"),
        .target = target,
        .optimize = optimize,
        .imports = &.{
            .{ .name = "abi", .module = abi_mod },
            .{ .name = "avx2_kernels", .module = avx2_mod },
        },
    });
    core_mod.addImport("anvil", core_mod);

    const c_api_mod = b.createModule(.{
        .root_source_file = b.path("src/c_api.zig"),
        .target = target,
        .optimize = optimize,
        .pic = true,
        .link_libc = false,
        .strip = strip_symbols,
        .imports = &.{
            .{ .name = "anvil", .module = core_mod },
            .{ .name = "abi", .module = abi_mod },
            .{ .name = "avx2_kernels", .module = avx2_mod },
        },
    });

    const host_lib = b.addLibrary(.{
        .linkage = .dynamic,
        .name = "anvil",
        .root_module = c_api_mod,
    });
    b.installArtifact(host_lib);
    for (public_headers) |hdr| {
        const install_hdr = b.addInstallFile(
            b.path(b.fmt("include/{s}", .{hdr})),
            b.fmt("include/{s}", .{hdr}),
        );
        b.getInstallStep().dependOn(&install_hdr.step);
    }

    const bench_mod = b.createModule(.{
        .root_source_file = b.path("bench/runner.zig"),
        .target = target,
        .optimize = optimize,
        .imports = &.{
            .{ .name = "anvil", .module = core_mod },
            .{ .name = "abi", .module = abi_mod },
            .{ .name = "c_api", .module = c_api_mod },
        },
    });
    const bench_exe = b.addExecutable(.{
        .name = "anvil-bench",
        .root_module = bench_mod,
    });
    const install_bench = b.addInstallArtifact(bench_exe, .{});
    const bench_step = b.step("bench", "Build standalone Zig broadphase benchmark");
    bench_step.dependOn(&install_bench.step);

    const run_bench = b.addRunArtifact(bench_exe);
    if (b.args) |args| {
        run_bench.addArgs(args);
    }
    const run_bench_step = b.step("run-bench", "Run standalone Zig broadphase benchmark");
    run_bench_step.dependOn(&run_bench.step);

    const cross_step = b.step("cross", "Cross-compile all 6 shared library targets");
    for (cross_targets) |spec| {
        const resolved = b.resolveTargetQuery(spec.query);
        const cross_abi = b.createModule(.{
            .root_source_file = b.path("src/abi.zig"),
            .target = resolved,
            .optimize = optimize,
        });
        const cross_avx2 = b.createModule(.{
            .root_source_file = b.path("src/spatial/avx2_kernels.zig"),
            .target = resolveAvx2Target(b, resolved),
            .optimize = optimize,
            .imports = &.{
                .{ .name = "abi", .module = cross_abi },
            },
        });
        const cross_core = b.createModule(.{
            .root_source_file = b.path("src/root.zig"),
            .target = resolved,
            .optimize = optimize,
            .imports = &.{
                .{ .name = "abi", .module = cross_abi },
                .{ .name = "avx2_kernels", .module = cross_avx2 },
            },
        });
        cross_core.addImport("anvil", cross_core);
        const cross_c_api = b.createModule(.{
            .root_source_file = b.path("src/c_api.zig"),
            .target = resolved,
            .optimize = optimize,
            .pic = true,
            .link_libc = false,
            .strip = strip_symbols,
            .imports = &.{
                .{ .name = "anvil", .module = cross_core },
                .{ .name = "abi", .module = cross_abi },
                .{ .name = "avx2_kernels", .module = cross_avx2 },
            },
        });
        const cross_lib = b.addLibrary(.{
            .linkage = .dynamic,
            .name = "anvil",
            .root_module = cross_c_api,
        });
        const install_cross = b.addInstallArtifact(cross_lib, .{
            .dest_dir = .{ .override = .{ .custom = spec.dir } },
            .implib_dir = .disabled,
            .pdb_dir = .disabled,
        });
        cross_step.dependOn(&install_cross.step);
    }

    const abi_tests = b.addTest(.{ .root_module = abi_mod });
    const avx2_tests = b.addTest(.{ .root_module = avx2_mod });
    const core_tests = b.addTest(.{ .root_module = core_mod });
    const c_api_tests = b.addTest(.{ .root_module = c_api_mod });

    const test_step = b.step("test", "Run all Zig unit and boundary tests");
    test_step.dependOn(&b.addRunArtifact(abi_tests).step);
    test_step.dependOn(&b.addRunArtifact(avx2_tests).step);
    test_step.dependOn(&b.addRunArtifact(core_tests).step);
    test_step.dependOn(&b.addRunArtifact(c_api_tests).step);
}
