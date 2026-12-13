# anvil

All-in-one Minecraft `26.4` optimization mod (MIT) combining a zero-libc Zig `0.16.0` dynamic library (`libanvil`) with a Java 25 Foreign Function and Memory (FFM) bridge for Fabric and NeoForge.

## Commands

Run commands inside `nix develop` (pinned to Zig `0.16.0` and OpenJDK `25`):

- `nix develop -c ./scripts/verify-all.sh` runs the full verification suite across Zig tests, 6-target cross-builds, `zig cc` C-ABI checks, JUnit 6 FFM tests, headless Fabric and NeoForge `26.4` GameTest servers, and JAR packaging checks.
- `nix develop -c bash -c 'cd native && zig build test'` runs Zig unit, boundary, and fault-injection tests.
- `nix develop -c bash -c 'cd native && zig build cross -Doptimize=ReleaseFast'` cross-compiles all 6 target shared libraries into `native/zig-out/natives/`.
- `nix develop -c bash -c 'cd native && zig build run-bench -Doptimize=ReleaseFast'` runs the 7-pair alternating Zig SIMD and scalar spatial benchmark.
- `nix develop -c ./gradlew :common:test` runs JUnit 6 tests for `ModuleRegistry`, `NativeLoader`, `AnvilWorldBridge`, and `ParityOracle`.
- `nix develop -c ./gradlew :fabric:runGameTest` runs `ParityOracle`, fault-injection negative controls, and `AnvilBenchRunner` on a headless Fabric `26.4` `GameTestServer`.
- `nix develop -c ./gradlew :neoforge:runGameTestServer` runs `ParityOracle`, fault-injection negative controls, and `AnvilBenchRunner` on a headless NeoForge `26.4` `GameTestServer`.
- `nix develop -c ./gradlew :fabric:build :neoforge:build` packages single distributable JARs in `fabric/build/libs/` and `neoforge/build/libs/` with all 6 native binaries bundled.

## Invariants

- Keep `native/src/` pure Zig `0.16.0` with `link_libc = false`, zero mutable globals, zero OS or filesystem calls, and zero `std.Io` dependencies in library modules.
- Use only fixed-width C-ABI types (`u32`, `i32`, `u64`, `i64`, `f64`) across `native/include/anvil.h`, `native/src/abi.zig`, and `AnvilLayouts.java`. Never use `c_long` or `c_ulong`. Verify every layout change with Zig `comptime` assertions, `scripts/verify-c-abi.c`, and Java startup layout checks.
- Allocate one `AnvilWorldBridge` and `Arena.ofShared()` per Minecraft `Level` (`EntitySectionStorage<Entity>`). Keep client and integrated server worlds isolated with zero shared mutable native state. Close server bridges in `PersistentEntitySectionManager.close()` after final entity saves, close client bridges in `Level.close()`, and keep a `Cleaner` safety net.
- Preserve exact Vanilla observable behavior on every spatial query. Match `LongAVLTreeSet` signed `i64` `SectionPos` traversal order, per-section insertion order (shift-left on removal), strict open AABB overlap (`>` and `<`, returning `0` hits on `NaN`), `AbortableIterationConsumer` early abort, and `ANVIL_ERR_FALLBACK_REQUIRED` fallback when coordinates exceed signed 22-bit X or Z or 20-bit Y section bounds.
- Auto-yield conflicting domains before Mixin bytecode injection in `AnvilMixinPlugin.shouldApplyMixin`. Never apply Mixins for a module in state `YIELDED_CONFLICT` or `DISABLED_CONFIG`, and skip off-heap mirror writes when a module runs in `FALLBACK_JAVA`.
- Verify every optimization module against `ParityOracle` (`SHADOW_PARITY` and `REPLAY_PARITY` raw IEEE 754 SHA-256) plus seeded negative `AnvilFaultMode` controls and empty-work refusal on both headless Fabric and NeoForge `26.4` `GameTestServer` targets.
- Never report or accept performance numbers unless all tests pass with zero errors, `AnvilQueryStats` proves non-zero work ran, at least 7 alternating `FALLBACK_JAVA` and `ACTIVE_NATIVE` pairs beat run-to-run spread, and a Java Flight Recorder (JFR) or `perf` profile names the limiter.
- Keep `org.gradle.java.installations.auto-download=false` in `gradle.properties` so NixOS never downloads unpatched glibc JDKs.
- Record design and verification checkpoints in gitignored `decisions.tsv`.

See [docs/architecture.md](docs/architecture.md) for the memory ownership model, C-ABI layout, `SectionPos` ordering proof, vetted Phase 0 benchmarks, and the Phase 1 and Phase 2 roadmap.
