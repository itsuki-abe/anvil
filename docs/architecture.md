# Anvil architecture

Anvil replaces allocation-heavy Minecraft `26.4` Java loops with pure Zig `0.16.0` kernels over world-owned off-heap memory slabs. Phase 0 establishes the cross-platform C-ABI, the declarative module conflict system, the per-world Foreign Function and Memory (FFM) arena lifecycle, the `@Vector(4, f64)` SIMD entity spatial broadphase, and the headless differential parity and benchmark suite across Fabric and NeoForge.

## Why a world-owned off-heap SoA bridge

Java-to-native acceleration in Minecraft fails when it picks the wrong boundary.

Per-call FFM helpers copy entity `AABB` objects from the Java heap into temporary native buffers on every `Level.getEntities` call. A server tick with 1,000 entities executes hundreds of broadphase queries, so marshaling costs more than the Vanilla `LongAVLTreeSet` and `ClassInstanceMultiMap` scan it replaces. At the opposite extreme, moving the entire entity tick into native code breaks Mixin hooks that third-party mods expect on `Entity`, `LivingEntity`, and `ServerLevel`.

Anvil owns one off-heap Structure-of-Arrays (SoA) slab per `Level` (`EntitySectionStorage<Entity>`). Java remains authoritative for `Entity` instances, predicates, and mod events. Mixins on `Entity.setBoundingBox` and `EntitySection` write entity bounds into 64-byte-aligned `Arena.ofShared()` segments and set a 1-bit dirty flag per slot. When a spatial query runs, Zig flushes only dirty slots into per-section SIMD arrays, evaluates four `f64` bounding boxes per vector lane, and writes dense slot indices back into a pre-allocated result buffer. `ClientLevel` and integrated `ServerLevel` own separate arenas and native `AnvilWorld` handles, so client render ticks and server game ticks run concurrently without locks or shared global state.

## Repository layout

Regenerate the tracked file list with `git ls-files`:

```text
.envrc
.github/workflows/ci.yml
.gitignore
AGENTS.md
LICENSE
README.md
build.gradle
common/build.gradle
common/src/main/java/dev/itsuki/anvil/AnvilBootstrap.java
common/src/main/java/dev/itsuki/anvil/harness/AnvilBenchRunner.java
common/src/main/java/dev/itsuki/anvil/harness/ParityOracle.java
common/src/main/java/dev/itsuki/anvil/harness/WorldTickDigest.java
common/src/main/java/dev/itsuki/anvil/mixin/AnvilMixinPlugin.java
common/src/main/java/dev/itsuki/anvil/mixin/EntityMixin.java
common/src/main/java/dev/itsuki/anvil/mixin/EntitySectionMixin.java
common/src/main/java/dev/itsuki/anvil/mixin/EntitySectionStorageMixin.java
common/src/main/java/dev/itsuki/anvil/mixin/LevelEntityGetterAdapterMixin.java
common/src/main/java/dev/itsuki/anvil/mixin/LevelMixin.java
common/src/main/java/dev/itsuki/anvil/mixin/PersistentEntitySectionManagerMixin.java
common/src/main/java/dev/itsuki/anvil/module/AnvilModuleDescriptor.java
common/src/main/java/dev/itsuki/anvil/module/AnvilModuleId.java
common/src/main/java/dev/itsuki/anvil/module/ModuleRegistry.java
common/src/main/java/dev/itsuki/anvil/module/ModuleState.java
common/src/main/java/dev/itsuki/anvil/nativebridge/AnvilLayouts.java
common/src/main/java/dev/itsuki/anvil/nativebridge/AnvilNative.java
common/src/main/java/dev/itsuki/anvil/nativebridge/AnvilQueryStatsSnapshot.java
common/src/main/java/dev/itsuki/anvil/nativebridge/AnvilWorldArena.java
common/src/main/java/dev/itsuki/anvil/nativebridge/NativeLoadResult.java
common/src/main/java/dev/itsuki/anvil/nativebridge/NativeLoader.java
common/src/main/java/dev/itsuki/anvil/platform/PlatformBridge.java
common/src/main/java/dev/itsuki/anvil/spatial/AnvilLevelAccess.java
common/src/main/java/dev/itsuki/anvil/spatial/AnvilSectionGetterAccess.java
common/src/main/java/dev/itsuki/anvil/spatial/AnvilTrackedEntity.java
common/src/main/java/dev/itsuki/anvil/spatial/AnvilTrackedSection.java
common/src/main/java/dev/itsuki/anvil/spatial/AnvilTrackedStorage.java
common/src/main/java/dev/itsuki/anvil/spatial/AnvilWorldBridge.java
common/src/main/java/dev/itsuki/anvil/spatial/EntityTypeClassifier.java
common/src/main/resources/anvil.mixins.json
common/src/test/java/dev/itsuki/anvil/BroadphaseFfmParityTest.java
common/src/test/java/dev/itsuki/anvil/ModuleRegistryTest.java
common/src/test/java/dev/itsuki/anvil/NativeLoaderTest.java
common/src/test/java/dev/itsuki/anvil/WorldBridgeAndOracleUnitTest.java
docs/architecture.md
fabric/build.gradle
fabric/src/gametest/java/dev/itsuki/anvil/fabric/gametest/AnvilFabricGameTests.java
fabric/src/gametest/resources/fabric.mod.json
fabric/src/main/java/dev/itsuki/anvil/fabric/AnvilFabricMod.java
fabric/src/main/java/dev/itsuki/anvil/fabric/FabricPlatformBridge.java
fabric/src/main/resources/META-INF/services/dev.itsuki.anvil.platform.PlatformBridge
fabric/src/main/resources/fabric.mod.json
flake.lock
flake.nix
gradle.properties
gradle/wrapper/gradle-wrapper.jar
gradle/wrapper/gradle-wrapper.properties
gradlew
gradlew.bat
native/bench/runner.zig
native/build.zig
native/build.zig.zon
native/include/anvil.h
native/src/abi.zig
native/src/c_api.zig
native/src/root.zig
native/src/spatial/broadphase.zig
neoforge/build.gradle
neoforge/src/main/java/dev/itsuki/anvil/neoforge/AnvilNeoForgeMod.java
neoforge/src/main/java/dev/itsuki/anvil/neoforge/NeoForgePlatformBridge.java
neoforge/src/main/java/dev/itsuki/anvil/neoforge/gametest/AnvilNeoForgeGameTests.java
neoforge/src/main/resources/META-INF/neoforge.mods.toml
neoforge/src/main/resources/META-INF/services/dev.itsuki.anvil.platform.PlatformBridge
scripts/verify-all.sh
scripts/verify-c-abi.c
settings.gradle
```

## Frozen C-ABI and Java 25 FFM memory layout

`native/include/anvil.h` and `native/src/abi.zig` define ABI version `1` (`ANVIL_ABI_VERSION = 1`). All fields use fixed-width integer and IEEE 754 types (`u32`, `i32`, `u64`, `i64`, `f64`). Neither C nor Zig uses `long` or `unsigned long`, eliminating LP64 versus LLP64 drift across Linux, macOS, and Windows.

Three independent checks guard struct sizes and field offsets:

1. `comptime` `@sizeOf` and `@offsetOf` assertions in `native/src/abi.zig` (`AnvilControlBlock == 64` bytes, `AnvilEntitySlabPointers == 88` bytes, `AnvilAabb == 48` bytes, `AnvilQueryStats == 48` bytes).
2. `scripts/verify-c-abi.c`, compiled via `zig cc` and linked against `libanvil`, asserting `_Static_assert` layouts and calling `anvil_abi_version()` and `anvil_world_query_aabb()`.
3. `AnvilLayouts.verifyLayouts()` in Java 25, asserting every `StructLayout` byte size and byte offset before `Linker.nativeLinker().downcallHandle` binds any symbol.

`AnvilWorldArena` allocates every SoA column (`min_x`, `min_y`, `min_z`, `max_x`, `max_y`, `max_z`, `section_key`, `type_mask`, `dirty_bits`) with 64-byte cache-line alignment inside a dedicated `Arena.ofShared()`. When active slot count outgrows slab capacity, `AnvilWorldBridge` allocates a doubled `AnvilWorldArena`, copies live slot ranges, calls `anvil_world_rebind_slab`, and closes the retired arena.

`NativeLoader` extracts the platform library from `/natives/<os>-<arch>/` inside the mod JAR into `<cache>/anvil/natives/<sha256>/<filename>`. It writes to a sibling temporary file in the target directory, verifies the written SHA-256 digest, and renames it into place with `StandardCopyOption.ATOMIC_MOVE`. Writing a fresh inode and renaming atomically prevents two concurrent game launches from truncating an already memory-mapped `.so` or `.dylib`, which would otherwise raise `SIGBUS` inside `dlopen`.

## SectionPos ordering proof and SIMD broadphase

Vanilla `EntitySectionStorage.forEachAccessibleNonEmptySection` iterates a `LongAVLTreeSet` of packed `SectionPos` keys in ascending signed `long` (`i64`) order. Minecraft `26.4` `SectionPos.asLong(x, y, z)` packs three two's-complement coordinates into 64 bits:

- `x` occupies bits `[42..63]` (signed 22-bit integer, arithmetic shift peak determining overall sign).
- `z` occupies bits `[20..41]` (signed 22-bit integer).
- `y` occupies bits `[0..19]` (signed 20-bit integer).

For a fixed `x`, varying `z` and `y` across all 42 lower bits spans `[pack(x, 0, 0) .. pack(x, -1, -1)]` in unsigned lower-bit order, because two's-complement `0` is `0x000000` and `-1` is `0x3FFFFF` (22 bits) or `0xFFFFF` (20 bits). Incrementing `x` by `1` adds `1 << 42`, which immediately follows `pack(x, -1, -1)`. Therefore, the union of `[pack(x, 0, 0) .. pack(x, -1, -1)]` over `x in [minX .. maxX]` forms one contiguous signed `i64` interval `[pack(minX, 0, 0) .. pack(maxX, -1, -1)]`.

`native/src/spatial/broadphase.zig` maintains a sorted slice of non-empty `ActiveSection` buckets keyed by signed `i64` `section_key`, paired with an open-addressed hash table mapping `section_key` to bucket index for `O(1)` dirty-slot routing. During `anvil_world_query_aabb`:

1. **Coordinate validation.** `NaN` on any query bound returns `ANVIL_OK` with `0` hits immediately, matching IEEE 754 `false` comparisons in `AABB.intersects`. Coordinates outside `[-16 * 2^21, 16 * (2^21 - 1)]` on X or Z or `[-16 * 2^19, 16 * (2^19 - 1)]` on Y (such as `±Infinity` or `±1e20`) return `ANVIL_ERR_FALLBACK_REQUIRED` so Java delegates edge queries without overflowing bit-packed `SectionPos` fields.
2. **Lazy dirty-bitset flush.** `flushDirty` scans `dirty_bits` (`u64` words) with `@ctz`, clearing only dirty words and updating only moved entities. Cross-section moves remove the slot from its prior section by shifting trailing slots left by one index. That shift-left matches `ClassInstanceMultiMap.remove` (`ArrayList.remove(Object)`), preserving exact per-section insertion order.
3. **Contiguous section walk and 4-wide `f64` SIMD filter.** Binary search locates the first active section `>= pack(minX, 0, 0)` and scans up to `pack(maxX, -1, -1)`, checking unpacked `z in [minZ .. maxZ]` and `y in [minY .. maxY]`. Inside each qualifying section, `@Vector(4, f64)` loads four contiguous entity bounds and evaluates strict open intersection:
	```text
	(min_x < q.max_x) & (max_x > q.min_x) &
	(min_y < q.max_y) & (max_y > q.min_y) &
	(min_z < q.max_z) & (max_z > q.min_z)
	```
	When `required_type_mask != 0`, a `@Vector(4, u32)` bitmask test filters coarse entity categories (`LIVING`, `ITEM`, `PROJECTILE`, `VEHICLE`, `MONSTER`, `PLAYER`, `OTHER`) before writing hit slot IDs in lane order `0..3`. Remaining `1..3` entities in a section run through the identical scalar predicate (unless `ANVIL_FAULT_SKIP_SCALAR_TAIL` is active in negative fault tests).

On the Java side, `AnvilWorldBridge` maintains an owner-thread `QueryFrame[]` stack for zero-allocation re-entrancy when a caller's `Predicate<Entity>` triggers nested `Level.getEntities` queries, falling back to freshly allocated `Arena.ofConfined()` scratch frames on non-owner threads. If a dense query exceeds the frame's current `u32` slot buffer (`ANVIL_ERR_BUFFER_TOO_SMALL`), the frame doubles capacity and retries cleanly.

Bytecode inspection of Minecraft `26.4` `ServerLevel.close()` revealed that `ServerLevel` invokes `super.close()` (`Level.close()`) before `this.entityManager.close()` flushes pending entity saves. Closing the FFM bridge inside `Level.close()` on a `ServerLevel` would tear down the mirror before `PersistentEntitySectionManager` finishes saving. Anvil therefore closes `ServerLevel` bridges at the tail of `PersistentEntitySectionManager.close()`, closes client world bridges at the tail of `Level.close()`, and registers an idempotent `AtomicBoolean`-guarded `Cleaner` action on `AnvilWorldArena`.

## Module state machine and conflict auto-yield

`ModuleRegistry` resolves every `AnvilModuleId` once during `AnvilMixinPlugin.onLoad`:

1. Global `-Danvil.disable=true` or per-module `-Danvil.module.<id>=false` transitions the module to `DISABLED_CONFIG`.
2. If any conflicting mod ID declared on `AnvilModuleDescriptor` (`lithium`, `c2me`, `ferritecore`, `krypton`, `sodium`, `entityculling`) is present in `FabricLoader.getInstance().isModLoaded` or NeoForge `LoadingModList.get().getModFileById`, the module transitions to `YIELDED_CONFLICT`.
3. `AnvilMixinPlugin.shouldApplyMixin` returns `false` for both `DISABLED_CONFIG` and `YIELDED_CONFLICT`, leaving target Vanilla classes untouched at the bytecode level.
4. For remaining active modules, `NativeLoader` attempts extraction and FFM symbol binding (`-Danvil.forceJavaFallback=true` skips native binding). Success transitions the module to `ACTIVE_NATIVE`. Failure logs one structured reason and transitions to `FALLBACK_JAVA`, where Mixin hooks return early with zero off-heap writes.

## Differential parity verification and fault controls

`ParityOracle` enforces zero behavioral drift between `FALLBACK_JAVA` and `ACTIVE_NATIVE`:

- **`SHADOW_PARITY`.** On live spatial queries, `ParityOracle.assertShadowQueryParity` executes both the native Zig SIMD query and a Vanilla Java `EntitySectionStorage` reference scan, asserting identical ordered lists of `Entity.getId()` values.
- **`REPLAY_PARITY`.** `WorldTickDigest.sha256(ServerLevel)` sorts live entities by deterministic ID and hashes raw IEEE 754 `Double.doubleToRawLongBits` values for `(x, y, z)`, `(deltaMovement.x, y, z)`, and `(bb.minX .. bb.maxZ)` alongside `onGround` and `isRemoved`. Identical seeded multi-tick scenarios run under `FALLBACK_JAVA` and `ACTIVE_NATIVE` and must produce identical 256-bit SHA-256 digests.
- **Empty-work refusal.** `ParityOracle.verifyScenario` throws `IllegalStateException` if `queriesExecuted == 0`, preventing silent no-op green tests.
- **Three seeded negative fault controls.** `ParityOracle.verifyFaultDetection` injects each `AnvilFaultMode` into `AnvilControlBlock.fault_mode`, asserts that `ParityOracle` catches the exact divergence, and restores `ANVIL_FAULT_NONE` in a `finally` block:
	1. `ANVIL_FAULT_INCLUSIVE_MAX_X` (`<=` instead of `<` on `min_x < query.max_x`), caught by boundary-touching AABBs.
	2. `ANVIL_FAULT_REVERSE_SECTION_ORDER` (descending instead of ascending signed `i64` section traversal), caught by multi-section ordered ID comparison.
	3. `ANVIL_FAULT_SKIP_SCALAR_TAIL` (dropping `count % 4` tail entities in a section), caught by non-multiple-of-4 section populations.

## Vetted Phase 0 benchmarks and limiter analysis

All benchmarks ran on `agent-server` (`12th Gen Intel Core i5-12400`, 12 logical CPUs, NixOS 26.05, OpenJDK `25.0.5.1+2`, Zig `0.16.0` `-Doptimize=ReleaseFast`). Because background CI workloads share the host, every benchmark interleaved alternating `A/B` pairs (`FALLBACK_JAVA` then `ACTIVE_NATIVE` on odd pairs, reversed on even pairs) after 12 warmup pairs (13,000+ queries per mode so HotSpot C2 compiles both paths before timing begins). Every run recorded `error_count = 0` and exact order-sensitive checksum equality (`checksum_matched = true`).

### Standalone Zig kernel (`zig build run-bench -Doptimize=ReleaseFast`)

The standalone benchmark tests `1,024` entities across chunk sections with `1,024` AABB queries per pass over 3 warmup pairs and 7 measured alternating pairs.

- **Flat Zig scalar loop.** Median pass time is `1.051 ms` (range `1.042 ms` to `1.096 ms`).
- **Zig `@Vector(4, f64)` SoA section broadphase.** Median pass time is `0.806 ms` (range `0.779 ms` to `0.814 ms`, a **`1.30x` speedup** over the flat Zig scalar loop).
- **Work counters per pass.** Each pass records `queries=1024`, `sections=3435`, `simd_vecs=53977`, `entities_tested=221104`, and `hits=22240`.
- **Syscall audit (`strace -c`).** The process makes `126` startup and exit syscalls (`0.000176 s`) and `0` syscalls during timed passes.

### Headless Minecraft `26.4` `GameTestServer` (`AnvilBenchRunner`)

The server benchmark spawns `1,024` live Minecraft entities (`ArmorStand`, `Zombie`, `Villager`, `ItemEntity`, `Minecart`, `Arrow`) distributed across a `5 x 5` chunk grid spanning negative and positive `SectionPos` coordinates, `64` bounding-box updates (`dirty_slots_flushed = 64`) and runs `1,024` `Level.getEntities` queries per pass over 12 warmup pairs and 7 measured alternating pairs. It also times an end-to-end `LivingEntity` neighbor push-collision pass (`1,024` `EntityTypeTest` and `EntitySelector.pushableBy` queries).

| Metric | Fabric `26.4` `GameTestServer` | NeoForge `26.4.0.25-beta` `GameTestServer` |
| --- | --- | --- |
| `FALLBACK_JAVA` median (`[min, max]`) | `2.922 ms` (`[2.877, 2.934 ms]`) | `2.937 ms` (`[2.906, 3.000 ms]`) |
| `ACTIVE_NATIVE` median (`[min, max]`) | `1.379 ms` (`[1.358, 1.459 ms]`) | `1.360 ms` (`[1.347, 1.430 ms]`) |
| Query pass speedup | **`2.118x`** | **`2.159x`** |
| End-to-end push pass (`FALLBACK_JAVA` to `ACTIVE_NATIVE`) | `1.007 ms` to `0.427 ms` (**`57.6%` saved**, `2.36x`) | `0.980 ms` to `0.407 ms` (**`58.5%` saved**, `2.41x`) |
| `queries_executed` / `dirty_slots_flushed` | `1024` / `64` | `1024` / `64` |
| `sections_visited` / `simd_vectors_evaluated` | `9499` / `40941` | `9701` / `39524` |
| `entities_tested` / `intersections_emitted` | `176526` / `16150` | `170258` / `16150` |
| `error_count` / `checksum_matched` | `0` / `true` | `0` / `true` |

### Profiled limiter

An isolated 400-iteration Java 25 Flight Recorder profile (`-XX:StartFlightRecording=settings=profile`) on `ACTIVE_NATIVE` splits the `1.36 ms` to `1.38 ms` pass into two physical ceilings:

1. **Native SIMD memory scan (`~0.80 ms`, `58%` of pass time).** `AnvilNative.queryAabbRaw` (`libanvil.so`) tests `~175,000` entity AABBs across `~9,600` sections (`~4.5 ns` per tested entity). Because the portable `x86_64` binary targets baseline x86-64 SSE2 (`128-bit` `xmm` registers), each `@Vector(4, f64)` comparison lowers to two paired `cmppd` operations over six `f64` columns (`48` bytes per entity). Runtime AVX2 (`256-bit` `ymm`) dispatch in Phase 1 halves vector instruction count on modern x86-64 CPUs.
2. **Java post-broadphase object materialization (`~0.57 ms`, `42%` of pass time).** Reading `16,150` matched `u32` slot indices from `MemorySegment` (`VarHandleSegmentAsInts`), looking up `Entity[]` references, evaluating `EntityTypeTest.tryCast` and caller `Predicate.test`, and growing the Vanilla `ArrayList<Entity>` return container (`Arrays.copyOf` inside `ArrayList.grow` topped `jdk.ObjectAllocationSample`). Callers that consume hits via `AbortableIterationConsumer` without allocating a fresh `ArrayList` per query avoid the `ArrayList.grow` share automatically.

## Phase 1 and Phase 2 roadmap

Every subsequent module plugs into `ModuleRegistry`, `AnvilMixinPlugin`, `AnvilWorldArena`, and `ParityOracle` using the same acceptance gates established in Phase 0.

### Phase 1 server tick, memory deduplication, and packet codecs

- **`ENTITY_SPATIAL` Phase 1b (CPU dispatch and voxel collision).** Add runtime `cpuid` and `hwcap` function-pointer dispatch inside `libanvil` (`AVX2` on `x86_64`, `NEON` on `aarch64`) and extend `AnvilWorldArena` with cached bit-packed chunk `VoxelShape` palettes so `Entity.collideBoundingBox` sweeps entity movement vectors against nearby blocks in Zig.
- **`ASSET_STARTUP` (`ferritecore` auto-yield domain).** Move canonicalized `BlockState` property neighbor tables and deduplicated baked model quad data into read-only `OFFHEAP_CORE` slabs shared across integrated worlds, verified by startup heap-retained-bytes measurement and `BlockState` transition parity tests.
- **`LIGHTING_REDSTONE` (`lithium` auto-yield domain).** Replace boxed `LongFIFOQueue` sky and block light propagation queues and recursive wire power updates with flat Zig ring buffers and deterministic update schedules, gated by `WorldTickDigest` chunk light-nibble and block-state SHA-256 parity.
- **`NETWORK_CODEC` (`krypton` auto-yield domain).** Implement pure Zig (`link_libc = false`) VarInt framing and chunk packet deflate and zlib compression operating directly on Netty direct `ByteBuf` memory addresses via Java 25 `MemorySegment.ofAddress`, verified by round-trip framing fuzz tests and packet throughput benchmarks.

### Phase 2 parallel chunk pipeline and headless client culling

- **`WORLDGEN_IO` (`c2me` auto-yield domain).** Offload batch `DensityFunction` Perlin, Simplex, and BlendedNoise grid evaluation plus region chunk decompression into worker-owned Zig arenas with zero shared state across worker threads, gated by chunk-section palette SHA-256 parity on fixed world seeds.
- **`CLIENT_CULLING` (`sodium` and `entityculling` auto-yield domain).** Evaluate frustum planes and a software hierarchical depth and voxel occlusion buffer over the existing `ENTITY_SPATIAL` SoA slab before entity render submission. Verify visibility bitsets headlessly on `agent-server` against synthetic camera frustum and raycast reference scenes before optional GPU test passes.
