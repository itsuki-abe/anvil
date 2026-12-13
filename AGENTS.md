# anvil

Anvil is an MIT-licensed Minecraft `26.4` optimization mod for Fabric and NeoForge. It pairs a zero-libc Zig `0.16.0` shared library named `libanvil` with a Java 25 Foreign Function and Memory bridge.

## Commands

Run every build and test command inside `nix develop`, which pins Zig `0.16.0` and OpenJDK `25`:

- `nix develop -c ./scripts/verify-all.sh` runs Zig unit tests, six-target cross-builds, `zig cc` C-ABI layout checks, JUnit 6 tests, headless Fabric and NeoForge `26.4` GameTest servers, and production JAR class checks.
- `nix develop -c bash -c 'cd native && zig build test'` runs Zig unit, boundary, ref-count, and fault-injection tests.
- `nix develop -c bash -c 'cd native && zig build cross -Doptimize=ReleaseFast'` cross-compiles all six native binaries into `native/zig-out/natives/`.
- `nix develop -c bash -c 'cd native && zig build run-bench -Doptimize=ReleaseFast'` runs the seven-pair alternating Zig SIMD and scalar benchmark.
- `nix develop -c ./gradlew :common:test` runs JUnit 6 tests for `ModuleRegistry`, `NativeLoader`, `AnvilNative`, and `AnvilWorldBridge`.
- `nix develop -c ./gradlew :fabric:runGameTest` runs `ParityOracle` and `AnvilBenchRunner` on a headless Fabric `26.4` `GameTestServer`.
- `nix develop -c ./gradlew :neoforge:runGameTestServer` runs `ParityOracle` and `AnvilBenchRunner` on a headless NeoForge `26.4` `GameTestServer`.
- `nix develop -c ./gradlew :fabric:build :neoforge:build` builds production JARs in `fabric/build/libs/` and `neoforge/build/libs/` with zero test classes.

## Invariants

- Keep `native/src/` pure Zig `0.16.0` with `link_libc = false`, zero mutable globals, zero filesystem calls, and zero `std.Io` imports in library modules.
- Use only fixed-width types `u32`, `i32`, `u64`, `i64`, and `f64` across `native/include/anvil.h`, `native/src/abi.zig`, and `AnvilLayouts.java`. Never use `c_long` or `c_ulong`. Guard every struct change with Zig `comptime` checks, `scripts/verify-c-abi.c`, and `AnvilLayouts.verifyLayouts()`.
- Allocate one `AnvilWorldBridge` and one `Arena.ofShared()` generation per `EntitySectionStorage<Entity>`. Bind the owning thread during storage construction and route non-owner-thread `getEntities` calls directly to Vanilla Java. Bind any resized `AnvilSoaView` in Zig before closing the retired `Arena`.
- Reference-count `AnvilEngine` atomically in Zig across `anvil_world_create`, `anvil_world_destroy`, and `anvil_engine_destroy`. Close `ServerLevel` bridges at the tail of `PersistentEntitySectionManager.close()`, close `ClientLevel` bridges in `Level.close()`, and register an idempotent `Cleaner` action on `AnvilWorldBridge`.
- Match Vanilla `EntitySectionStorage` behavior on every query. Preserve ascending signed `i64` `SectionPos` order, per-section insertion order, strict open AABB bounds, `NaN` zero-hit semantics, mid-callback entity mutation visibility, non-`Entity` interface `EntityTypeTest` fallback, and `ANVIL_ERR_FALLBACK_REQUIRED` outside 22-bit X or Z and 20-bit Y section bounds.
- Resolve module conflicts before Mixin injection in `AnvilMixinPlugin.shouldApplyMixin` using `-Danvil.disable=true`, `-Danvil.module.<id>=false`, and `-Danvil.forceJavaFallback=true`. Never ship `dev.itsuki.anvil.harness` or `gametest` classes inside production mod JARs.
- Reject any performance number unless every test passes with zero errors, `AnvilQueryStatsSnapshot` confirms non-zero work, seven alternating pairs run with committed JSON output in `bench/results/`, and an unreported CLI `-XX:StartFlightRecording` profile identifies the limiter.
- Keep `org.gradle.java.installations.auto-download=false` in `gradle.properties` on NixOS, and log checkpoints in gitignored `decisions.tsv`.

Read the [Anvil architecture explanation](docs/architecture.md) for the C-ABI design, `SectionPos` interval proof, benchmark limiter analysis, and Phase 1 and Phase 2 plan.
