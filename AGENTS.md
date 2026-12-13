# anvil

Anvil is an MIT-licensed Minecraft `26.4` optimization mod for Fabric and NeoForge. It pairs a zero-libc Zig `0.16.0` shared library named `libanvil` with a Java 25 Foreign Function and Memory bridge across six active native modules.

## Commands

Run every build and test command inside `nix develop` so Zig `0.16.0` and OpenJDK `25` stay pinned:

- `nix develop -c ./scripts/verify-all.sh` runs the full five-gate verification suite across all six native modules.
- `ANVIL_UPDATE_BASE_BENCH=1 ANVIL_UPDATE_SLICE_BENCH=1 nix develop -c ./scripts/verify-all.sh` refreshes all twelve committed benchmark reports in `bench/results/`.
- `nix develop -c bash -c 'cd native && zig build test'` runs Zig unit, boundary, ref-count, SIMD parity, and fault-injection tests.
- `nix develop -c bash -c 'cd native && zig build cross -Doptimize=ReleaseFast'` cross-compiles all six native binaries into `native/zig-out/natives/`.
- `nix develop -c bash -c 'cd native && zig build run-bench -Doptimize=ReleaseFast'` runs the seven-pair alternating Zig broadphase benchmark.
- `nix develop -c ./gradlew :common:test` runs all twenty-four JUnit 6 FFM tests across `ModuleRegistry`, `NativeLoader`, `AnvilWorldBridge`, and every Phase 1 native binding.
- `nix develop -c ./gradlew :fabric:runGameTest` runs `ParityOracle`, `AnvilBenchRunner`, and all five Phase 1 module suites on a headless Fabric `26.4` `GameTestServer`.
- `nix develop -c ./gradlew :neoforge:runGameTestServer` runs `ParityOracle`, `AnvilBenchRunner`, and all five Phase 1 module suites on a headless NeoForge `26.4.0.25-beta` `GameTestServer`.
- `nix develop -c ./gradlew :fabric:build :neoforge:build` builds production JARs in `fabric/build/libs/` and `neoforge/build/libs/` with zero test classes.

## Invariants

- Keep `native/src/` pure Zig `0.16.0` with `link_libc = false`, zero mutable globals, zero filesystem or network syscalls, and zero `DT_NEEDED` entries. Avoid OS `std.Io` runtime calls; pure in-memory `std.Io.Reader.fixed` and `std.Io.Writer.fixed` slice views for `std.compress.flate` remain allowed.
- Keep zero source comments across all tracked `.zig`, `.java`, `.c`, `.h`, and `.gradle` files.
- Isolate `x86_64` `AVX` and `AVX2` `%ymm` instructions inside `native/src/spatial/avx2_kernels.zig` and gate dispatch on runtime `CPUID` and `XGETBV` checks in `cpu_features.zig`.
- Use only fixed-width types `u8`, `u32`, `i32`, `u64`, `i64`, and `f64` across `native/include/anvil*.h`, Zig ABI structs, and Java FFM layout classes.
- Never use `c_long` or `c_ulong`. Guard every C-ABI v2 struct with Zig `comptime` checks, `scripts/verify-c-abi.c` plus `scripts/abi_checks/verify_*.h`, and `verifyLayouts()` in `AnvilLayouts`, `WorldgenLayouts`, `LightRedstoneLayouts`, `AssetLayouts`, `NetworkLayouts`, and `SpatialV2Layouts`.
- Allocate one `AnvilWorldBridge` and one `Arena.ofShared()` generation per `EntitySectionStorage<Entity>`, capture its owning thread at construction, and route off-thread queries directly to Vanilla Java.
- Bind any resized `AnvilSoaView` in Zig before closing the retired `Arena`.
- Reference-count `Engine` atomically in Zig across `anvil_world_create`, `anvil_light_create_context`, `anvil_net_deflater_create`, and their destroy functions.
- Close `ServerLevel` bridges at the end of `PersistentEntitySectionManager.close()`, close `ClientLevel` bridges in `Level.close()`, and register idempotent `Cleaner` actions on long-lived native handles.
- Preserve ascending signed `i64` `SectionPos` order, per-section insertion order, strict open `AABB` bounds, and zero-ULP IEEE 754 noise and collision results. Match Vanilla `DataLayer` nibble states, Gson `JsonElement` trees, and Netty exception types.
- Resolve module conflicts and dynamic Mixin manifests in `META-INF/anvil-mixins/*.txt` before Mixin injection in `AnvilMixinPlugin` using `-Danvil.disable=true`, `-Danvil.module.<id>=false`, and `-Danvil.forceJavaFallback=true`.
- Never ship `dev.itsuki.anvil.harness` or `gametest` classes inside production mod JARs.
- Require zero test errors, non-zero native work counters, seven alternating pairs in `bench/results/*.json`, and a CLI `-XX:StartFlightRecording` profile before reporting any speedup.
- Keep `org.gradle.java.installations.auto-download=false` in `gradle.properties` on NixOS, and append checkpoints to gitignored `decisions.tsv`.

Read the [Anvil architecture explanation](docs/architecture.md) for the C-ABI v2 contract, subsystem algorithms, benchmark limiter analysis, and Phase 2 plan.
