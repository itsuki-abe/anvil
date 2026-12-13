# Anvil architecture

Anvil replaces allocation-heavy Minecraft `26.4` Java loops with pure Zig `0.16.0` kernels over off-heap memory segments. Phase 1 defines C-ABI version `2` and activates `OFFHEAP_CORE`, `ENTITY_SPATIAL`, `WORLDGEN_IO`, `LIGHTING_REDSTONE`, `ASSET_STARTUP`, and `NETWORK_CODEC` simultaneously. Headless Fabric `26.4` and NeoForge `26.4.0.25-beta` `GameTestServer` runs verify all six modules together.

## Why Anvil crosses Java 25 FFM at slab and batch boundaries

Java-to-native acceleration in Minecraft fails when it crosses the Foreign Function and Memory boundary at the wrong granularity.

A per-box or per-token native helper copies heap objects into native memory on every inner-loop call. A crowded server tick executes more than two thousand entity broadphase queries and hundreds of `VoxelShape` sweeps. Copying individual boxes per call costs more than Vanilla Java traversal. Moving full game ticks into native code also fails because mods inject Mixins into `Entity`, `LevelChunkSection`, `StrictJsonParser`, and Netty channel handlers.

Anvil keeps Java in charge of game objects, Mixin hooks, callbacks, and protocol exceptions while batching data transfers across `MemorySegment` views:

- `ENTITY_SPATIAL` maintains a world-owned Structure-of-Arrays entity mirror per `EntitySectionStorage<Entity>` and caches immutable `VoxelShape` box slabs in `VoxelShapeBoxCache`.
- `WORLDGEN_IO` evaluates whole 3D `PerlinNoise.addToVolume` grids in pooled thread-local scratch segments from `WorldgenScratchPool`.
- `LIGHTING_REDSTONE` pins 2,048-byte `DataLayer` nibble arrays and 4,096-byte section opacity and emission tables for multi-section breadth-first batches in `AnvilBlockLightBridge`.
- `ASSET_STARTUP` streams raw UTF-8 resource bytes through `AnvilUtf8ResourceReader` into a single `anvil_asset_parse_json_utf8` call that returns a 64-bit structural tape.
- `NETWORK_CODEC` reads and writes Netty direct `ByteBuf` memory addresses through `ByteBuf.nioBuffer` and `MemorySegment.ofBuffer` without `sun.misc.Unsafe`.

## Frozen C-ABI v2 and Java 25 FFM memory ownership

`native/include/anvil.h` and `anvil_worldgen.h`, `anvil_lightredstone.h`, `anvil_asset.h`, `anvil_network.h`, and `anvil_spatial_v2.h` define C-ABI version `2`. Every struct field uses fixed-width integer or IEEE 754 types `u8`, `u32`, `i32`, `u64`, `i64`, and `f64`. Float32 amplitudes and density cells pass as raw `u32` IEEE 754 bit patterns. Avoiding C `long` prevents LP64 and LLP64 size mismatches across Linux, macOS, and Windows.

Three checks verify struct sizes, alignments, and byte offsets on every build:

1. Zig `comptime` `@sizeOf`, `@alignOf`, and `@offsetOf` assertions in `native/src/abi.zig` and each module `exports.zig` verify every `extern struct` at compile time.
2. `scripts/verify-c-abi.c` includes all five `scripts/abi_checks/verify_*.h` headers. It compiles with `zig cc` and links `libanvil` to verify ABI version `2` and live symbol calls.
3. `AnvilLayouts`, `WorldgenLayouts`, `LightRedstoneLayouts`, `AssetLayouts`, `NetworkLayouts`, and `SpatialV2Layouts` run `verifyLayouts()` before `Linker.nativeLinker().downcallHandle` binds native entrypoints.

Inside `native/src/spatial/broadphase.zig`, `Engine` tracks native allocations under an optional byte budget and holds an atomic `ref_count`. Every `AnvilWorld`, block-light BFS context, and `AnvilNetDeflater` retains a reference to `Engine` until destroyed. `Cleaner` callbacks or Netty channel teardown during JVM shutdown never free the backing allocator before child handles release their memory.

`NativeLoader` reads the embedded binary from classpath resource `natives/<targetId>/<libFileName>` and extracts it to `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>`. It writes a sibling temporary file, verifies the SHA-256 digest, and renames the file atomically so concurrent launches never truncate a mapped library. Every Linux `.so` builds with `link_libc = false` and carries zero `DT_NEEDED` entries.

## Phase 1 native subsystems

### Entity broadphase, runtime AVX2 dispatch, and VoxelShape collision

`AnvilWorldArena` allocates 64-byte-aligned `control`, `dirtyWords`, `minX`, `minY`, `minZ`, `maxX`, `maxY`, `maxZ`, and `typeMask` segments in `Arena.ofShared()` and exposes them via `AnvilSoaView`. When active entities exceed capacity, `AnvilWorldArena.ensureCapacity` binds the doubled slab through `anvil_world_bind_soa` before closing the retired `Arena`. `EntitySectionStorageMixin` binds the constructing owner thread and routes off-thread `getEntities` calls directly to Vanilla Java. `PersistentEntitySectionManagerMixin` closes server entity bridges after save completion. `LevelMixin` closes client entity bridges and `BlockLightEngine` bridges, while `AnvilWorldBridge` and `AnvilBlockLightBridge` register idempotent `Cleaner` callbacks.

Minecraft `26.4` `SectionPos.asLong` packs signed 22-bit `x` into bits `42` through `63` and signed 22-bit `z` into bits `20` through `41`. Signed 20-bit `y` occupies bits `0` through `19`. Sweeping the lower 42 bits for a fixed `x` spans `pack(x, 0, 0)` through `pack(x, -1, -1)` in ascending signed `i64` order. Adding `1` carries into bit `42` to reach `pack(x + 1, 0, 0)`. Uniting `x` from `minX` to `maxX` forms one contiguous signed `i64` interval from `pack(minX, 0, 0)` to `pack(maxX, -1, -1)`. `broadphase.zig` binary-searches active `SectionBucket` keys across that interval and flushes dirty slots with `@ctz`. It preserves `ArrayList.remove` left-shift order and re-verifies mid-callback mutations in `AnvilWorldBridge` via `mutationEpoch`.

Phase 1b adds runtime SIMD dispatch and native `VoxelShape` collision under `ENTITY_SPATIAL`:

- `native/src/spatial/cpu_features.zig` executes `CPUID` leaf `1` and leaf `7` plus `XGETBV` on `x86_64` to verify OS-enabled YMM state before reporting `ANVIL_SIMD_AVX2`. Portable `x86_64` builds compile `native/src/spatial/avx2_kernels.zig` as the sole module with `.avx` and `.avx2` enabled. Disassembly confirms `%ymm` instructions appear only inside `scanSectionBucketAvx2`, `sweepSingleRunAvx2`, and `sweepMultiSoaAvx2`.
- `VoxelShapeCacheMixin` attaches lazy `VoxelShapeCacheEntry` metadata to every `VoxelShape`. It records single-hop `move` offsets without copying box coordinates when `BlockCollisions` shifts block shapes to world coordinates.
- `SpatialV2Dispatcher` batches empty runs, single-box runs, and retained `AnvilVoxelSoaView` pointers into `AnvilShapeCmd` commands. `EntityCollisionMixin` hooks `Entity.collideWithShapes` and `ShapesCollisionMixin` hooks `Shapes.collide`.
- `native/src/spatial/voxel_collide.zig` matches Minecraft `26.4` `1.0E-7` overlap margins, `Direction.axisStepOrder` tie-breaking, signed-zero behavior, and internal multi-box seam fallback with zero-ULP IEEE 754 parity.

### Zero-ULP PerlinNoise volume batching

`PerlinNoiseMixin` intercepts `PerlinNoise.addToVolume` when `WORLDGEN_IO` is active, `this.getClass() == PerlinNoise.class`, `DEBUG_ENABLE_FARLANDS` is `false`, and the volume contains at least `64` cells. Requiring exact class equality keeps subclasses such as `SmearedPerlinNoise` on Vanilla Java.

`AnvilPerlinVolumeBridge` reads the 256-byte permutation table through `GradientNoiseAccessor`, stages `AnvilPerlinVolumeParams` and raw `f32` bit buffers in `WorldgenScratchPool`, and invokes `anvil_worldgen_perlin_add_to_volume`. Inside `native/src/worldgen/perlin_volume.zig`, Zig hoists column-invariant `f64` X and Z wrap, floor, and smoothstep steps outside the Y loop. It then vectorizes `Mth.lerp3` across four-lane and eight-lane SIMD vectors while preserving the exact Java `f32` rounding tree for zero-ULP bit identity.

### Off-heap BlockLightEngine propagation

`LightEngineMixin`, `LayerLightSectionStorageMixin`, `DataLayerMixin`, and `LevelChunkSectionMixin` connect `BlockLightEngine.runLightUpdates` to `AnvilBlockLightBridge`. Tracked chunk sections maintain a 4,096-byte packed attenuation and emission cache updated on block state transitions. Sections with shape-dependent occlusion fall back cleanly to Vanilla `BlockLightEngine`.

During a light update batch, `AnvilBlockLightBridge` stages active `AnvilLightSectionView` descriptors and queued seed positions into `anvil_light_propagate_block_batch`. `native/src/lightredstone/block_light_bfs.zig` links each section to its six cardinal neighbors once per batch. It then drains flat `u64` ring buffers for `checkNode`, `propagateDecreases`, and `propagateIncreases`. Dirty section masks return to Java without `LongOpenHashSet` or `LongArrayFIFOQueue` resizing and per-node method dispatch.

### Direct UTF-8 SIMD JSON tape parsing

Minecraft `26.4` `Resource.openAsReader` wraps pack streams in `InputStreamReader` and `BufferedReader` and converts UTF-8 bytes into UTF-16 characters before Gson scans them. `ResourceMixin` returns `AnvilUtf8ResourceReader`, a lazy `BufferedReader` subclass that preserves the `Reader` contract. Unread instances expose the raw UTF-8 `InputStream` directly to `StrictJsonParserMixin`.

`AnvilAssetParser` copies UTF-8 input into a thread-local `Arena` buffer and calls `anvil_asset_parse_json_utf8`. `native/src/asset/json_tape.zig` scans 16 bytes at a time with `@Vector(16, u8)` masks and validates strict RFC 8259 UTF-8 and number grammar. Number tokens longer than `63` bytes delegate to `StrictJsonParser` for exact exception parity. The scanner unescapes `\uXXXX` surrogate pairs into a byte arena and emits 64-bit tape words. `AnvilJsonTapeMaterializer` builds Gson `JsonElement` trees with Latin-1 ASCII strings, cached small `JsonPrimitive` values, and a 128-slot `ThreadLocal` key cache.

### Zero-Unsafe Varint21 framing and RFC 1950 zlib codec

`Varint21FrameDecoderMixin`, `Varint21LengthFieldPrependerMixin`, `CompressionEncoderMixin`, and `CompressionDecoderMixin` accelerate Minecraft `26.4` Netty packet pipelines under `NETWORK_CODEC`. `NettySegmentBridge` resolves direct `ByteBuf` memory slices via `ByteBuf.nioBuffer` and `MemorySegment.ofBuffer`, which avoids `sun.misc.Unsafe` and falls back to Vanilla codecs on composite frames.

`native/src/network/varint21.zig` decodes and encodes `Varint21` headers up to three bytes. It returns `ANVIL_NET_FRAME_INCOMPLETE`, `ANVIL_NET_ERR_VARINT_TOO_WIDE`, or `ANVIL_NET_ERR_ZERO_FRAME` so Java throws exact Netty `CorruptedFrameException` types. `AnvilChannelCompressor` binds one engine-allocated `AnvilNetDeflater` per Netty handler and releases it in `handlerRemoved` with a `Cleaner` safety net. `native/src/network/zlib_codec.zig` pairs a single-pass RFC 1950 LZ77 encoder with `std.compress.flate.Decompress` and verifies CMF, FLG, FDICT, and Adler-32 checksums.

## Module conflict resolution and dynamic Mixin discovery

`ModuleRegistry` evaluates all seven `AnvilModuleId` entries during `AnvilMixinPlugin.onLoad`:

1. `-Danvil.disable=true` or `-Danvil.module.<id>=false` sets the module state to `DISABLED_CONFIG`.
2. Installed mods listed in `AnvilModuleId.conflictingModIds()` set the module state to `YIELDED_CONFLICT`. `OFFHEAP_CORE` yields to `ferritecore`, while `ENTITY_SPATIAL` and `LIGHTING_REDSTONE` yield to `lithium`. `WORLDGEN_IO` yields to `c2me`, `CLIENT_CULLING` yields to `sodium` and `entityculling`, and `NETWORK_CODEC` yields to `krypton`.
3. `ModuleRegistry.discoverDynamicMixins` reads per-slice manifests from `META-INF/anvil-mixins/worldgen.txt`, `lightredstone.txt`, `asset.txt`, `network.txt`, and `spatialv2.txt`. It filters every Mixin through `shouldApplyMixin` so Vanilla bytecode stays untouched for disabled or yielded modules.
4. `AnvilBootstrap.initializeRuntime` loads `libanvil`, creates the shared `AnvilEngine`, and transitions all six implemented modules to `ACTIVE_NATIVE` while keeping `CLIENT_CULLING` in `FALLBACK_JAVA` on headless servers.

## Differential parity verification and negative fault controls

Test suites live in `:common` `src/harness/java` and loader `gametest` source sets so production JARs ship zero test classes. Every headless `GameTestServer` run executes thirteen fault-injection negative controls across six suites. Each control confirms that its fault trips a parity failure before normal operation resumes:

- `ParityOracle` and `WorldTickDigest` verify live `ServerLevel.tick` shadow queries, deterministic entity SHA-256 replay digests, and `ANVIL_FAULT_INCLUSIVE_MAX_X`, `ANVIL_FAULT_REVERSE_SECTION_ORDER`, and `ANVIL_FAULT_SKIP_SCALAR_TAIL`.
- `SpatialV2HarnessSuite` verifies `SSE2` and `AVX2` broadphase agreement, `3,513` direct zero-ULP multi-shape sweeps, `672` live entity obstacle-course steps, `ANVIL_SPATIAL_V2_FAULT_IGNORE_EPSILON`, and `ANVIL_SPATIAL_V2_FAULT_SWAP_XZ_ORDER`.
- `WorldgenHarnessSuite` verifies `19,367` single-thread and `29,400` concurrent `PerlinNoise.addToVolume` cells at zero ULP plus `ANVIL_WORLDGEN_FAULT_SKIP_SMOOTHSTEP` and `ANVIL_WORLDGEN_FAULT_DROP_Y_TAIL`.
- `LightRedstoneHarnessSuite` verifies `7,077,888` `DataLayer` nibbles across `1,728` sections with zero differences, four shape-occlusion fallback boundaries, `ANVIL_LIGHT_FAULT_WRONG_ATTENUATION`, and `ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE`.
- `AssetHarnessSuite` checks structural AST parity across `8,144` real `26.4` JSON files on Fabric and `8,161` on NeoForge. It also verifies live startup parsing of `9,289` to `9,319` documents plus `ANVIL_ASSET_FAULT_DROP_LAST_OBJECT_FIELD` and `ANVIL_ASSET_FAULT_SKIP_STRING_UNESCAPE`.
- `NetworkHarnessSuite` verifies `89` cross-pipeline Netty framing, compression, fragmentation, threshold, and exception parity checks plus `ANVIL_NET_FAULT_CORRUPT_ADLER32` and `ANVIL_NET_FAULT_TRUNCATE_VARINT`.

## Phase 1 benchmark results and limiter analysis

Benchmarks ran on `agent-server` with a 12th Gen Intel Core i5-12400 CPU, 12 logical cores, NixOS, OpenJDK `25.0.5.1+2`, and Zig `0.16.0` `-Doptimize=ReleaseFast`. Host 1-minute load average stood at `5.23` after build completion. Every suite interleaved `7` measured alternating pairs of `FALLBACK_JAVA` and `ACTIVE_NATIVE`, reversed order on odd pairs, and recorded `error_count = 0` and `checksum_matched = true`.

### Standalone Zig broadphase benchmark

`zig build run-bench -Doptimize=ReleaseFast` tests `1,024` entities and `1,024` AABB queries per pass across `3` warmup pairs and `7` measured alternating pairs:

- **Flat Zig scalar scan.** Median pass latency is `1.081 ms`, with a range from `1.033 ms` to `1.188 ms`.
- **Zig SIMD section broadphase.** Median pass latency is `0.914 ms`, with a range from `0.838 ms` to `0.928 ms`. That represents a `1.18x` speedup over the flat Zig scalar scan.
- **Work counters and syscalls.** Each pass visits `3,435` sections, evaluates `53,977` SIMD vectors across `221,104` entities, and emits `22,240` hits. `strace -c` records `0` timed syscalls.

### Unified ServerLevel tick and broadphase benchmarks

`AnvilBenchRunner` spawns `1,024` entities across `ArmorStand`, `ItemEntity`, `Cow`, `Pig`, `Villager`, and `Minecart` in a `5 x 5` chunk arena with fragmented slot IDs. It measures `7` alternating `40`-tick `ServerLevel.tick` pairs with all six native modules active simultaneously.

| Metric | Fabric `26.4` | NeoForge `26.4.0.25-beta` |
| --- | --- | --- |
| Committed report path | `bench/results/fabric-26.4.json` | `bench/results/neoforge-26.4.json` |
| `FALLBACK_JAVA` query median | `4.197 ms` | `3.660 ms` |
| `FALLBACK_JAVA` query min to max | `4.011 ms` to `4.853 ms` | `3.640 ms` to `3.731 ms` |
| `ACTIVE_NATIVE` query median | `2.625 ms` | `2.175 ms` |
| `ACTIVE_NATIVE` query min to max | `2.531 ms` to `4.700 ms` | `2.110 ms` to `2.240 ms` |
| Isolated query speedup | `1.599x` | `1.683x` |
| `FALLBACK_JAVA` `ServerLevel.tick` median | `12.799 ms` | `13.881 ms` |
| `FALLBACK_JAVA` `ServerLevel.tick` min to max | `12.606 ms` to `14.767 ms` | `13.140 ms` to `15.776 ms` |
| `ACTIVE_NATIVE` `ServerLevel.tick` median | `9.718 ms` | `10.041 ms` |
| `ACTIVE_NATIVE` `ServerLevel.tick` min to max | `9.132 ms` to `12.043 ms` | `9.789 ms` to `11.804 ms` |
| `ServerLevel.tick` median time saved | `24.1%` across `2069` queries | `27.7%` across `2065` queries |
| `simd_vectors_evaluated` | `85700` | `85854` |
| `entities_tested` | `349750` | `350652` |
| `intersections_emitted` | `48592` | `48592` |

### Phase 1 module slice benchmarks

Each Phase 1 slice benchmark writes its seven-pair report to `bench/results/<slice>-<loader>-26.4.json`.

| Module slice and report file | Loader | `FALLBACK_JAVA` median and range | `ACTIVE_NATIVE` median and range | Speedup and verified work counters |
| --- | --- | --- | --- | --- |
| `spatialv2-fabric-26.4.json` | Fabric `26.4` | `8.109 ms`, `6.576` to `9.422 ms` | `2.575 ms`, `1.897` to `3.505 ms` | `3.150x` over `2048` sweeps, `160497` boxes, `1.196x` e2e `collideBoundingBox` |
| `spatialv2-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `6.266 ms`, `6.090` to `6.420 ms` | `1.697 ms`, `1.502` to `2.150 ms` | `3.692x` over `2048` sweeps, `160497` boxes, `1.204x` e2e `collideBoundingBox` |
| `worldgen-fabric-26.4.json` | Fabric `26.4` | `37.458 ms`, `36.259` to `38.299 ms` | `12.806 ms`, `12.751` to `13.505 ms` | `2.925x` over `1344` volumes, `16515072` cells |
| `worldgen-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `36.411 ms`, `35.534` to `37.381 ms` | `12.859 ms`, `12.764` to `13.463 ms` | `2.832x` over `1344` volumes, `16515072` cells |
| `lightredstone-fabric-26.4.json` | Fabric `26.4` | `5.332 ms`, `5.221` to `5.560 ms` | `2.021 ms`, `1.875` to `2.255 ms` | `2.638x` over `6` batches, `55043` nibbles written |
| `lightredstone-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `5.582 ms`, `5.404` to `5.728 ms` | `2.088 ms`, `1.944` to `2.443 ms` | `2.674x` over `6` batches, `55043` nibbles written |
| `asset-fabric-26.4.json` | Fabric `26.4` | `16.727 ms`, `15.068` to `19.095 ms` | `7.389 ms`, `6.918` to `7.630 ms` | `2.264x` over `22400` docs, `15711528` bytes, `1041432` tokens |
| `asset-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `15.879 ms`, `13.896` to `38.574 ms` | `6.859 ms`, `6.412` to `9.329 ms` | `2.315x` over `22400` docs, `14823844` bytes, `999698` tokens |
| `network-fabric-26.4.json` | Fabric `26.4` | `27.372 ms`, `24.158` to `30.042 ms` | `11.754 ms`, `9.556` to `12.787 ms` | `2.329x` over `256` frames, `2648754` processed bytes |
| `network-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `24.266 ms`, `23.756` to `24.509 ms` | `9.747 ms`, `9.651` to `10.048 ms` | `2.489x` over `256` frames, `2648754` processed bytes |

### Profiled limiters

Unreported Java 25 Flight Recorder runs launched from the CLI with `-XX:StartFlightRecording=settings=profile` identified the remaining bottleneck in each active module:

1. **Entity broadphase and `ServerLevel.tick`.** Runtime `AVX2` dispatch lowers native broadphase scan time inside `libanvil`. Remaining tick samples land in `Entity[]` slot materialization, `EntityTypeTest` callbacks, `BlockCollisions` palette lookups, and `Villager` `Brain` sensors.
2. **`VoxelShape` collision.** `SpatialV2Dispatcher.stageList` accounts for `55.6%` of `collideWithShapes` samples while `SpatialV2Native.collideMovementRaw` accounts for `42.8%`. In end-to-end `Entity.collideBoundingBox`, Vanilla `BlockCollisions.computeNext` chunk palette iteration dominates outside the native sweep.
3. **Worldgen Perlin volumes.** `WorldgenNative.perlinAddToVolumeRaw` reduces octave accumulation samples by `3.7x`. `MemorySegment.copy` of the `float[]` density grid across the FFM boundary dominates the remaining Java cost.
4. **Block light BFS.** Native ring buffers remove `LongOpenHashSet` and `LongArrayFIFOQueue` resizing and per-node method dispatch. `DataLayer` byte-array snapshotting and `LevelChunkSection` palette inspection dominate the remaining time.
5. **Asset JSON parsing.** Native SIMD tape scanning takes a minority of total parse time. Gson `JsonObject` `LinkedTreeMap` insertion inside `AnvilJsonTapeMaterializer` bounds end-to-end AST construction.
6. **Network packet codec.** Native `AnvilNetDeflater` and `flate.Decompress` eliminate `12.48 MB` of Vanilla `CompressionEncoder` `byte[]` churn during the benchmark. Netty `ByteBuf` allocation and `nioBuffer` descriptor creation dominate the remaining Java boundary cost.

## Phase 2 roadmap

Future work extends the C-ABI v2 architecture to client rendering and broader server graphs:

- **`CLIENT_CULLING`.** Evaluate frustum planes and software occlusion over the `ENTITY_SPATIAL` slab before GPU entity render submission.
- **`WORLDGEN_IO` graph lowering.** Fuse multi-node `DensityFunction` bytecode trees and parallel chunk NBT codecs on top of the SIMD Perlin kernel.
- **`LIGHTING_REDSTONE` wire scheduling.** Add deterministic off-heap redstone wire update scheduling alongside `AnvilBlockLightBridge`.
