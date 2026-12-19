# anvil

Anvil is an MIT-licensed Minecraft `26.4` optimization mod for Fabric and NeoForge. It pairs a zero-libc Zig `0.16.0` shared library named `libanvil` with a Java 25 Foreign Function and Memory bridge across ten native modules. Six modules run on servers and clients, and four modules run on GPU clients.

## Commands

Run every build and test command inside `nix develop` so Zig `0.16.0`, OpenJDK `25`, `weston`, and Mesa Vulkan and OpenGL drivers stay pinned:

- `nix develop -c ./scripts/verify-all.sh` runs the full seven-gate verification suite across Lean 4, TLA+, and all ten native modules.
- `nix develop -c ./scripts/verify-formal.sh` runs all ninety-nine Lean 4 theorems and lemmas, four TLA+ concurrency specifications with five negative-control mutations, `formal/guard.sh`, and live FFM vector parity tests.
- `ANVIL_UPDATE_BASE_BENCH=1 ANVIL_UPDATE_SLICE_BENCH=1 nix develop -c ./scripts/verify-all.sh` refreshes all twenty committed benchmark reports in `bench/results/`.
- `nix develop -c ./scripts/verify-client.sh` launches headless `weston` and runs Fabric `:fabric:runClientGameTest` across Vulkan 1.4 and OpenGL 4.6 Core.
- `ANVIL_FORCE_SOFTWARE_GL=1 nix develop -c ./scripts/verify-client.sh` runs headless Wayland client verification on Mesa `llvmpipe` and `Lavapipe`.
- `nix develop -c python3 scripts/verify-mixin-targets.py --self-test` verifies all compiled Mixin targets, shadows, accessors, and injections against both Fabric `26.4` and NeoForge `26.4.0.25-beta` bytecode.
- `nix develop -c bash -c 'cd native && zig build test --summary all'` runs all eighty-two Zig unit, boundary, ref-count, SIMD parity, and fault-injection tests.
- `nix develop -c bash -c 'cd native && zig build cross -Doptimize=ReleaseFast'` cross-compiles all six native binaries into `native/zig-out/natives/`.
- `nix develop -c bash -c 'cd native && zig build run-bench -Doptimize=ReleaseFast'` runs the seven-pair alternating Zig broadphase benchmark.
- `nix develop -c ./gradlew :common:test` runs all one hundred sixteen JUnit 6 FFM and parity tests across twenty-eight test classes.
- `nix develop -c ./gradlew :fabric:runGameTest` runs `ParityOracle`, `AnvilBenchRunner`, and all five server slice suites on a headless Fabric `26.4` `GameTestServer`.
- `nix develop -c ./gradlew :neoforge:runGameTestServer` runs `ParityOracle`, `AnvilBenchRunner`, and all five server slice suites on a headless NeoForge `26.4.0.25-beta` `GameTestServer`.
- `nix develop -c ./gradlew :fabric:build :neoforge:build` builds production JARs in `fabric/build/libs/` and `neoforge/build/libs/` with zero test classes.

## Invariants

- Keep `native/src/` pure Zig `0.16.0` with `link_libc = false`, zero mutable globals, zero filesystem or network syscalls, and zero `DT_NEEDED` entries. Avoid OS `std.Io` runtime calls. Pure in-memory `std.Io.Reader.fixed` and `std.Io.Writer.fixed` slice views for `std.compress.flate` remain allowed.
- Keep zero source comments across all tracked `.zig`, `.java`, `.c`, `.h`, and `.gradle` files.
- Isolate all `1,033` `x86_64` `%ymm` instructions inside the seven `native/src/spatial/avx2_*.zig` modules and emit zero `%zmm` instructions. Gate `AVX2` dispatch on runtime `CPUID` and `XGETBV` checks in `cpu_features.zig`.
- Use only fixed-width types `u8`, `u16`, `u32`, `i32`, `u64`, `i64`, and `f64` across all fifteen `native/include/anvil*.h` headers and fifty-two C-ABI v4 exports. Mirror those exact types in Zig ABI structs and Java FFM layout classes. Pass `f32` values as `u32` IEEE 754 bit patterns.
- Never use `c_long` or `c_ulong`. Guard every C-ABI v4 struct with Zig `comptime` checks, `scripts/verify-c-abi.c`, all fourteen `scripts/abi_checks/verify_*.h` headers, and Java `verifyLayouts()` methods.
- Allocate one `AnvilWorldBridge` and one `Arena.ofShared()` generation per `EntitySectionStorage<Entity>`, capture its owning thread at construction, and route off-thread queries directly to Vanilla Java.
- Bind any resized `AnvilSoaView` in Zig before closing the retired `Arena`.
- Reference-count `Engine` atomically in Zig across `anvil_world_create`, `anvil_light_create_context`, `anvil_net_deflater_create`, and their destroy functions.
- Close `ServerLevel` entity bridges in `PersistentEntitySectionManager.close()`. Close `ClientLevel` entity bridges and both `LightLayer.BLOCK` and `LightLayer.SKY` bridges in `Level.close()`, synchronize `LightEngine` worker handoff per engine across `ThreadedLevelLightEngine` `Worker-Main-*` threads, and register idempotent `Cleaner` actions.
- Preserve ascending signed `i64` `SectionPos` order, per-section insertion order, strict open `AABB` bounds, and zero-ULP IEEE 754 noise and collision results. Match Vanilla `DataLayer` nibble states, Redstone wire network states, Gson `JsonElement` trees, Netty exception types, and `0.0000` Vanilla client framebuffer screenshot mean squared error on Vulkan and OpenGL across terrain meshing, section-graph and sprite culling, immediate batching, and shader fallback.
- Resolve module conflicts, six static Mixins, forty-three dynamic server Mixins in `META-INF/anvil-mixins/*.txt`, and seventy-five dynamic client Mixins in `META-INF/anvil-client-mixins/*.txt` before Mixin injection in `AnvilMixinPlugin`. Gate client Mixins on both `MixinEnvironment.Side.CLIENT` and `AnvilBootstrap.isClientEnvironment()` so dedicated servers never load client classes.
- Never ship `dev.itsuki.anvil.harness` or `gametest` classes inside production mod JARs.
- Require zero test errors, non-zero native work counters, `0.0000` Vanilla client screenshot mean squared error, and seven alternating pairs in `bench/results/*.json`. Capture a CLI `-XX:StartFlightRecording` profile before reporting any speedup.
- Keep `org.gradle.java.installations.auto-download=false` in `gradle.properties` on NixOS, and append checkpoints to gitignored `decisions.tsv`.

Read the [Anvil architecture explanation](docs/architecture.md) for the C-ABI v4 contract, server and client subsystem algorithms, formal verification specifications, and benchmark limiter analysis.
