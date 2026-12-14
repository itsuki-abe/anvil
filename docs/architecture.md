# Anvil architecture

Anvil replaces allocation-heavy Minecraft `26.4` Java loops with pure Zig `0.16.0` kernels over off-heap memory segments. C-ABI version `4` exports forty-six native entrypoints across ten modules. Forty-two Phase 0 through Phase 2 entrypoints are active, while four Phase 3 pre-fanout client entrypoints expose frozen v4 stubs. Headless Fabric `26.4` and NeoForge `26.4.0.25-beta` `GameTestServer` runs verify all six server and shared modules together. Headless Wayland `weston` `ClientGameTest` runs on Fabric via `:fabric:runClientGameTest` verify all ten modules together on Vulkan 1.4 and OpenGL 4.6 Core across Intel UHD Graphics 730 hardware and Mesa `llvmpipe` and `Lavapipe` software drivers, while NeoForge runs `:neoforge:runGameTestServer` plus NeoForge client bytecode and FFM parity verification.

## Why Anvil crosses Java 25 FFM at slab and batch boundaries

Java-to-native acceleration in Minecraft fails when it crosses the Foreign Function and Memory boundary at the wrong granularity.

A per-box, per-vertex, or per-token native helper copies heap objects into native memory on every inner-loop call. A crowded server tick executes more than two thousand entity broadphase queries and hundreds of `VoxelShape` sweeps. A client render frame packs tens of thousands of model vertices, sorts translucent chunk quads, and tests hundreds of entities against frustum planes and opaque cave geometry. Copying individual objects per call costs more than Vanilla Java traversal. Moving full game ticks or GPU state ownership into native code also fails because mods inject Mixins into `Entity`, `LevelChunkSection`, `LevelExtractor`, `BufferBuilder`, `ShaderManager`, and Netty channel handlers.

Anvil keeps Java and RenderPearl in charge of game objects, GPU resources, Mixin hooks, callbacks, and protocol exceptions while batching data transfers across `MemorySegment` slabs:

- `ENTITY_SPATIAL` maintains a world-owned Structure-of-Arrays entity mirror per `EntitySectionStorage<Entity>` and caches immutable `VoxelShape` box slabs in `VoxelShapeBoxCache`.
- `WORLDGEN_IO` evaluates whole 3D `PerlinNoise.addToVolume` grids in pooled thread-local scratch segments from `WorldgenScratchPool`.
- `LIGHTING_REDSTONE` pins 2,048-byte `DataLayer` nibble arrays and 4,096-byte section opacity and emission tables for multi-section breadth-first batches in `AnvilBlockLightBridge`.
- `ASSET_STARTUP` streams raw UTF-8 resource bytes through `AnvilUtf8ResourceReader` into a single `anvil_asset_parse_json_utf8` call that returns a 64-bit structural tape.
- `NETWORK_CODEC` reads and writes Netty direct `ByteBuf` memory addresses through `ByteBuf.nioBuffer` and `MemorySegment.ofBuffer` without `sun.misc.Unsafe`.
- `CHUNK_RENDER` resolves 4,096-bit `VisGraph` bitboards and sorts entire `MeshData` translucent quad buffers in pooled `ChunkRenderScratchPool` slabs.
- `CLIENT_CULLING` stages visible entity and block-entity `AABB` batches alongside sorted 4,096-bit section opacity bitboards for single-call frustum and voxel DDA culling.
- `BATCH_IMMEDIATE` packs whole `BakedQuad` lists directly into `BufferBuilder` native vertex memory and runs `NativeImage` RGBA span kernels in place over `stbi` pixel pointers.
- `SHADER_PIPELINE` stages an entire shaderpack source archive once off-heap and preprocesses `#include` graphs, `RENDERTARGETS` directives, and shadow cascade bounds in bulk.

## Frozen C-ABI v4 and Java 25 FFM memory ownership

Thirteen headers in `native/include/` define C-ABI version `4`. Those headers are `anvil.h`, `anvil_worldgen.h`, `anvil_lightredstone.h`, `anvil_asset.h`, `anvil_network.h`, `anvil_spatial_v2.h`, `anvil_chunkrender.h`, `anvil_culling.h`, `anvil_batch.h`, `anvil_shader.h`, `anvil_mesher_v4.h`, `anvil_occlusion_v4.h`, and `anvil_shader_v4.h`. Every ABI signature and struct field uses fixed-width integer or IEEE 754 types `u8`, `u16`, `u32`, `i32`, `u64`, `i64`, and `f64`. Float32 matrix entries, vertex positions, frustum planes, and density cells pass as raw `u32` IEEE 754 bit patterns. Avoiding C `long` prevents LP64 and LLP64 size mismatches across Linux, macOS, and Windows.

Three checks verify struct sizes, alignments, and byte offsets on every build:

1. Zig `comptime` `@sizeOf`, `@alignOf`, and `@offsetOf` assertions in `native/src/abi.zig` and each module `exports.zig` verify every `extern struct` at compile time.
2. `scripts/verify-c-abi.c` includes all twelve `scripts/abi_checks/verify_*.h` headers. It compiles with `zig cc` and links `libanvil` to verify ABI version `4` and all forty-six exported symbols.
3. Ten Java layout classes from `AnvilLayouts` through `ShaderLayouts` run `verifyLayouts()` before `Linker.nativeLinker().downcallHandle` binds native entrypoints.

Inside `native/src/spatial/broadphase.zig`, `Engine` tracks native allocations under an optional byte budget and holds an atomic `ref_count`. Every `AnvilWorld`, block-light BFS context, and `AnvilNetDeflater` retains a reference to `Engine` until destroyed. Phase 2 client kernels execute statelessly over caller-owned `MemorySegment` slabs so GPU resource teardown never races with native allocators.

`NativeLoader` reads the embedded binary from classpath resource `natives/<targetId>/<libFileName>` and extracts it to `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>`. It writes a sibling temporary file, verifies the SHA-256 digest, and renames the file atomically so concurrent launches never truncate a mapped library. Every Linux `.so` builds with `link_libc = false` and carries zero `DT_NEEDED` entries.

Portable `x86_64` builds compile baseline code at `SSE2` and isolate all `694` `ReleaseFast` `%ymm` instructions inside seven dedicated `AVX2` modules gated by `cpu_features.zig` `CPUID` and `XGETBV` checks:

- `native/src/spatial/avx2_kernels.zig` holds `124` `%ymm` instructions across `scanSectionBucketAvx2`, `sweepSingleRunAvx2`, and `sweepMultiSoaAvx2`.
- `native/src/spatial/avx2_chunkrender.zig` holds `73` `%ymm` instructions in `computeQuadSortKeysAvx2`.
- `native/src/spatial/avx2_culling.zig` holds `220` `%ymm` instructions across `evaluateFrustum8Avx2` and `evaluateRayPlaneSlab8Avx2`.
- `native/src/spatial/avx2_batch.zig` holds `179` `%ymm` instructions across `packQuadPairsAvx2`, `scanTransparencySpanAvx2`, `abgrToArgbCopyAvx2`, and `fillRgbaSpanAvx2`.
- `native/src/spatial/avx2_shader.zig` holds `98` `%ymm` instructions in `cullShadowCascadeAvx2`.
- `native/src/spatial/avx2_mesher_v4.zig` and `native/src/spatial/avx2_occlusion_v4.zig` hold `0` `%ymm` instructions as Phase 3 pre-fanout leaf stubs.

## Phase 1 server and shared subsystems

### Entity broadphase, runtime AVX2 dispatch, and VoxelShape collision

`AnvilWorldArena` allocates 64-byte-aligned `control`, `dirtyWords`, `minX`, `minY`, `minZ`, `maxX`, `maxY`, `maxZ`, and `typeMask` segments in `Arena.ofShared()` and exposes them via `AnvilSoaView`. When active entities exceed capacity, `AnvilWorldArena.ensureCapacity` binds the doubled slab through `anvil_world_bind_soa` before closing the retired `Arena`. `EntitySectionStorageMixin` binds the constructing owner thread and routes off-thread `getEntities` calls directly to Vanilla Java. `PersistentEntitySectionManagerMixin` closes server entity bridges after save completion. `LevelMixin` closes client entity bridges and `BlockLightEngine` bridges, while `AnvilWorldBridge` and `AnvilBlockLightBridge` register idempotent `Cleaner` callbacks.

Minecraft `26.4` `SectionPos.asLong` packs signed 22-bit `x` into bits `42` through `63` and signed 22-bit `z` into bits `20` through `41`. Signed 20-bit `y` occupies bits `0` through `19`. Sweeping the lower 42 bits for a fixed `x` spans `pack(x, 0, 0)` through `pack(x, -1, -1)` in ascending signed `i64` order. Adding `1` carries into bit `42` to reach `pack(x + 1, 0, 0)`. Uniting `x` from `minX` to `maxX` forms one contiguous signed `i64` interval from `pack(minX, 0, 0)` to `pack(maxX, -1, -1)`. `broadphase.zig` binary-searches active `SectionBucket` keys across that interval and flushes dirty slots with `@ctz`. It preserves `ArrayList.remove` left-shift order and re-verifies mid-callback mutations in `AnvilWorldBridge` via `mutationEpoch`.

Under `ENTITY_SPATIAL`, `VoxelShapeCacheMixin` attaches lazy `VoxelShapeCacheEntry` metadata to every `VoxelShape` and records single-hop `move` offsets without copying box coordinates. `SpatialV2Dispatcher` batches empty runs, single-box runs, and retained `AnvilVoxelSoaView` pointers into `AnvilShapeCmd` commands for `EntityCollisionMixin` and `ShapesCollisionMixin`. `native/src/spatial/voxel_collide.zig` matches Minecraft `26.4` `1.0E-7` overlap margins, `Direction.axisStepOrder` tie-breaking, signed-zero behavior, and internal multi-box seam fallback with zero-ULP IEEE 754 parity.

### Zero-ULP PerlinNoise volume batching

`PerlinNoiseMixin` intercepts `PerlinNoise.addToVolume` when `WORLDGEN_IO` is active, `this.getClass() == PerlinNoise.class`, `DEBUG_ENABLE_FARLANDS` is `false`, and the volume contains at least `64` cells. Requiring exact class equality keeps subclasses such as `SmearedPerlinNoise` on Vanilla Java.

`AnvilPerlinVolumeBridge` reads the 256-byte permutation table through `GradientNoiseAccessor`, stages `AnvilPerlinVolumeParams` and raw `f32` bit buffers in `WorldgenScratchPool`, and invokes `anvil_worldgen_perlin_add_to_volume`. Inside `native/src/worldgen/perlin_volume.zig`, Zig hoists column-invariant `f64` X and Z wrap, floor, and smoothstep steps outside the Y loop. It then vectorizes `Mth.lerp3` across four-lane and eight-lane SIMD vectors while preserving the exact Java `f32` rounding tree for zero-ULP bit identity.

### Off-heap BlockLightEngine propagation

`LightEngineMixin`, `LayerLightSectionStorageMixin`, `DataLayerMixin`, and `LevelChunkSectionMixin` connect `BlockLightEngine.runLightUpdates` to `AnvilBlockLightBridge`. Tracked chunk sections maintain a 4,096-byte packed attenuation and emission cache updated on block state transitions. Sections with shape-dependent occlusion fall back cleanly to Vanilla `BlockLightEngine`.

During a light update batch, `AnvilBlockLightBridge` stages active `AnvilLightSectionView` descriptors and queued seed positions into `anvil_light_propagate_block_batch`. `native/src/lightredstone/block_light_bfs.zig` links each section to its six cardinal neighbors once per batch. It then drains flat `u64` ring buffers for `checkNode`, `propagateDecreases`, and `propagateIncreases` without `LongOpenHashSet` or `LongArrayFIFOQueue` resizing.

### Direct UTF-8 SIMD JSON tape parsing

Minecraft `26.4` `Resource.openAsReader` wraps pack streams in `InputStreamReader` and `BufferedReader` and converts UTF-8 bytes into UTF-16 characters before Gson scans them. `ResourceMixin` returns `AnvilUtf8ResourceReader`, a lazy `BufferedReader` subclass that exposes unread UTF-8 `InputStream` bytes directly to `StrictJsonParserMixin`.

`AnvilAssetParser` copies UTF-8 input into a thread-local `Arena` buffer and calls `anvil_asset_parse_json_utf8`. `native/src/asset/json_tape.zig` scans 16 bytes at a time with `@Vector(16, u8)` masks and validates strict RFC 8259 UTF-8 and number grammar. Number tokens longer than `63` bytes delegate to `StrictJsonParser` for exact exception parity. `AnvilJsonTapeMaterializer` builds Gson `JsonElement` trees with Latin-1 ASCII strings, cached small `JsonPrimitive` values, and a 128-slot `ThreadLocal` key cache.

### Zero-Unsafe Varint21 framing and RFC 1950 zlib codec

`Varint21FrameDecoderMixin`, `Varint21LengthFieldPrependerMixin`, `CompressionEncoderMixin`, and `CompressionDecoderMixin` accelerate Minecraft `26.4` Netty packet pipelines under `NETWORK_CODEC`. `NettySegmentBridge` resolves direct `ByteBuf` memory slices via `ByteBuf.nioBuffer` and `MemorySegment.ofBuffer` without `sun.misc.Unsafe` and falls back to Vanilla codecs on composite frames.

`native/src/network/varint21.zig` decodes and encodes `Varint21` headers up to three bytes and preserves Netty `CorruptedFrameException` types. `AnvilChannelCompressor` binds one engine-allocated `AnvilNetDeflater` per Netty handler and releases it in `handlerRemoved` with a `Cleaner` safety net. `native/src/network/zlib_codec.zig` pairs a single-pass RFC 1950 LZ77 encoder with `std.compress.flate.Decompress` and verifies CMF, FLG, FDICT, and Adler-32 checksums.

## Phase 2 client rendering, culling, batching, and shader subsystems

### Bitboard VisGraph flood-fill and AVX2 translucent quad sorting

`VisGraphMixin` and `VisibilitySetAccessor` route `VisGraph.resolve` through `AnvilChunkRenderBridge` under `CHUNK_RENDER`. `native/src/chunkrender/visgraph.zig` replaces boxed queue allocations with a 4,096-bit `64 x u64` occupancy bitboard and an unboxed `u16` stack flood-fill across `16 x 16 x 16` section voxels. Components touching fewer than two boundary faces skip pairwise face matrix updates, matching Vanilla `VisGraph` face connectivity bit for bit.

For translucent water and stained glass geometry, `MeshDataMixin`, `MeshDataSortStateMixin`, `VertexSortingMixin`, and `CompactVectorArrayAccessor` connect `MeshData.sortQuads` to `anvil_decode_pulled_quad_centroids` and `anvil_sort_translucent_quads`. `native/src/chunkrender/quad_sort.zig` decodes `PulledFormats` quad centroids directly from native `ByteBufferBuilder` memory. `avx2_chunkrender.zig` computes eight IEEE 754 distance-squared or orthographic Z keys per cycle with exact JOML float association. It maps floats to order-preserving `u32` keys matching `Floats.compare` across `-0.0f` and `NaN`, then emits `u16` or `u32` indices via radix sort.

### Eight-wide AVX2 frustum test and nine-ray voxel DDA occlusion culler

`LevelExtractorMixin`, `FrustumAccessor`, and `EntityRendererAccessor` batch client entity and block-entity visibility extraction under `CLIENT_CULLING`. Entities whose `EntityRenderer` overrides `shouldRender` with custom beacon, leash, structure, or off-axis rules bypass native culling and stay on Vanilla checks. `ClientPlatformHooks` resolves `BlockEntityRenderer.getRenderBoundingBox`, global block-entity frustum extraction, and detached-camera `LocalPlayer` visibility on NeoForge while providing multi-block Vanilla render bounds on Fabric. `AnvilClientOcclusionCache` maintains off-heap 4,096-bit full-cube opaque section bitboards keyed by sorted `SectionPos` longs and maps loaded air sections to shared zero words while keeping unloaded chunks conservative.

`AnvilBatchCullBuffer` stages candidate `AABB` arrays into `anvil_cull_aabbs_frustum_occlusion`. Stage 1 in `avx2_culling.zig` tests eight `AABB` candidates at once against six frustum planes with exact `f64`-to-`f32` rounding parity against JOML `FrustumIntersection.testAab` while passing infinite bounds unconditionally at cardinal camera angles. Finite candidates that survive the frustum beyond `min_occlusion_dist_sq` enter Stage 2 in `native/src/culling/frustum_dda.zig`. Stage 2 casts nine conservative 3D Amanatides-Woo voxel DDA rays from the camera to the eight `AABB` corners and center and jumps across empty 16-cube sections in one step. An object is culled only when all nine rays hit opaque full-cube blocks before reaching the target `AABB`. `FramerateLimitTrackerMixin`, `MinecraftFastQuitMixin`, `LevelStorageSourceMixin`, and `DirectoryLockMixin` add unfocused window FPS throttling and Fabric background integrated-server save flushing without `OverlappingFileLockException` while keeping NeoForge disconnects synchronous before `RegistryManager.revertToFrozen`.

### AVX2 immediate BakedQuad packing and NativeImage RGBA kernels

`BufferBuilderMixin`, `PoseAccessor`, `ItemFeatureRendererMixin`, and `BlockModelFeatureRendererMixin` accelerate immediate-mode model quad submission under `BATCH_IMMEDIATE`. Instead of invoking eight per-vertex `VertexConsumer` methods across four vertices per quad, `AnvilBatchPacker` stages `AnvilBatchPoseHeader` and `AnvilBakedQuadInput` records into `anvil_batch_pack_baked_quads` and writes directly into `BufferBuilder` off-heap vertex memory. On NeoForge, `ClientPlatformHooks.isStandardVanillaQuad` delegates `BakedQuad` entries with custom per-vertex `BakedColors` or `BakedNormals` directly to `VertexConsumer.putBakedQuad` for byte-identical output.

Inside `native/src/spatial/avx2_batch.zig` and `native/src/batch/quad_packer.zig`, `packQuadPairsAvx2` transforms two four-vertex quads simultaneously across eight `f32` lanes. It matches JOML identity, pure translation, FMA, and right-associated non-FMA matrix paths at zero ULP. Color scaling uses magic-multiply `div255` arithmetic with zero `idiv` instructions while applying light emission floors. The packer preserves byte `+35` padding in 36-byte `ENTITY` vertices alongside 28-byte `BLOCK` vertices. `NativeImageMixin` routes `NativeImage.computeTransparency`, `getPixels`, and `fillRect` to `image_ops.zig` and `avx2_batch.zig` eight-pixel SIMD span kernels.

### Native shaderpack preprocessor, shaderc validation, and shadow cascade culler

`ShaderManagerMixin` and `GlslCompilerMixin` connect `SHADER_PIPELINE` to `AnvilShaderpackLoader` for zip and directory shaderpack discovery, `#include` and directive preprocessing, and `#version 450` SPIR-V compilation via `GlslCompiler.compileToSpv` without replacing Vanilla deferred G-buffer rendering. `AnvilShaderpackSource` loads shaderpacks into a contiguous UTF-8 blob staged once in `AnvilShaderpackLoader` scratch memory while keeping `shaders.properties` scratch independent.

`native/src/shader/properties_parser.zig` normalizes line continuations and key-value spans in `anvil_shader_parse_properties`. `native/src/shader/glsl_preprocessor.zig` resolves relative and rooted `#include` trees with cycle and depth guards and injects `#line` directives. In `anvil_shader_preprocess_glsl`, it parses `RENDERTARGETS`, `DRAWBUFFERS`, and `const` shadow directives and lowers legacy `#version 120` through `150 compatibility` syntax to `#version 450 core`. `AnvilShaderpackLoader` compiles the preprocessed vertex and fragment GLSL stages through `GlslCompiler.compileToSpv` and LWJGL `shaderc` into Vulkan 1.1 SPIR-V modules verified by magic word `0x07230203`. Separately, `AnvilShadowCullBridge` and `avx2_shader.zig` provide the Zig `AVX2` twelve-plane shadow-cascade and silhouette-extrusion culler via `anvil_cull_shadow_cascade`.

## Module conflict resolution and dynamic Mixin discovery

`ModuleRegistry` evaluates all ten `AnvilModuleId` entries and forty-one Mixin classes during `AnvilMixinPlugin.onLoad`:

1. `-Danvil.disable=true` or `-Danvil.module.<id>=false` sets the module state to `DISABLED_CONFIG`.
2. Dedicated servers leave all four `clientOnly` modules in `FALLBACK_JAVA` and check both `MixinEnvironment.Side.CLIENT` and `AnvilBootstrap.isClientEnvironment()` so zero `net.minecraft.client.*` Mixins load on servers.
3. Installed mods listed in `AnvilModuleId.conflictingModIds()` set the owning module state to `YIELDED_CONFLICT`. Server modules yield to `ferritecore`, `lithium`, `c2me`, and `krypton`. Client modules yield `CHUNK_RENDER` to `sodium` and `embeddium`, `CLIENT_CULLING` to `entityculling` and `moreculling`, `BATCH_IMMEDIATE` to `immediatelyfast`, and `SHADER_PIPELINE` to `iris`, `oculus`, and `optifine`.
4. `ModuleRegistry.discoverDynamicMixins` combines the six static Mixins in `anvil.mixins.json` with fifteen dynamic server Mixins from `META-INF/anvil-mixins/*.txt` and, on GPU clients, twenty dynamic client Mixins from `META-INF/anvil-client-mixins/*.txt`.
5. `AnvilBootstrap.initializeRuntime` loads `libanvil`, verifies C-ABI v4, creates the shared `AnvilEngine`, and activates six native modules on servers or all ten native modules on GPU clients.

## Differential parity verification and negative fault controls

Test suites live in `:common` `src/harness/java` and loader `gametest` source sets so production JARs ship zero test classes. Headless `GameTestServer` runs execute thirteen server fault-injection negative controls across six suites. Headless Wayland client runs execute ten client negative controls per graphics backend across `AnvilClientHarnessRunner` and four `ClientSliceSuite` classes:

- `ParityOracle` and `WorldTickDigest` verify live `ServerLevel.tick` shadow queries, deterministic entity SHA-256 replay digests, `ANVIL_FAULT_INCLUSIVE_MAX_X`, `ANVIL_FAULT_REVERSE_SECTION_ORDER`, and `ANVIL_FAULT_SKIP_SCALAR_TAIL`.
- `SpatialV2HarnessSuite` verifies `SSE2` and `AVX2` broadphase agreement, `3,513` direct zero-ULP multi-shape sweeps, `672` live entity obstacle-course steps, `ANVIL_SPATIAL_V2_FAULT_IGNORE_EPSILON`, and `ANVIL_SPATIAL_V2_FAULT_SWAP_XZ_ORDER`.
- `WorldgenHarnessSuite` verifies `19,367` single-thread and `29,400` concurrent `PerlinNoise.addToVolume` cells at zero ULP plus `ANVIL_WORLDGEN_FAULT_SKIP_SMOOTHSTEP` and `ANVIL_WORLDGEN_FAULT_DROP_Y_TAIL`.
- `LightRedstoneHarnessSuite` verifies `7,077,888` `DataLayer` nibbles across `1,728` sections with zero differences, four shape-occlusion fallback boundaries, `ANVIL_LIGHT_FAULT_WRONG_ATTENUATION`, and `ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE`.
- `AssetHarnessSuite` checks structural AST parity across `8,144` real `26.4` JSON files on Fabric and `8,161` on NeoForge plus `ANVIL_ASSET_FAULT_DROP_LAST_OBJECT_FIELD` and `ANVIL_ASSET_FAULT_SKIP_STRING_UNESCAPE`.
- `NetworkHarnessSuite` verifies `89` cross-pipeline Netty framing, compression, fragmentation, threshold, and exception parity checks plus `ANVIL_NET_FAULT_CORRUPT_ADLER32` and `ANVIL_NET_FAULT_TRUNCATE_VARINT`.
- `AnvilClientHarnessRunner` rebuilds all chunk sections via `LevelExtractor.allChanged()` across `FALLBACK_JAVA` and `ACTIVE_NATIVE` with all ten modules active. It verifies `0.0000` screenshot mean squared error across `409,920` pixels at `854 x 480` and checks single-pixel MSB mutation at `0.0300` mean squared error.
- `ChunkRenderClientHarnessSuite` verifies `0.0000` live screenshot mean squared error, `ANVIL_CHUNK_FAULT_INVERT_SORT_ORDER` at `10.0047` mean squared error on stained glass, and `ANVIL_CHUNK_FAULT_CLEAR_VISGRAPH` at `70.1343` mean squared error.
- `CullingClientHarnessSuite` verifies `8` foreground armor stands and `8` foreground chests render at `0.0000` mean squared error while `80` occluded objects cull cleanly. It also checks `ANVIL_CULL_FAULT_FORCE_OCCLUDED` at `357.5435` mean squared error and `ANVIL_CULL_FAULT_INVERT_FRUSTUM`.
- `BatchClientHarnessSuite` verifies bit-exact vertex buffers and `0.0000` live screenshot mean squared error plus `ANVIL_BATCH_FAULT_FLIP_Y_AND_SWAP_RB` at `380.3612` mean squared error and `ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY`.
- `ShaderClientHarnessSuite` verifies `0.0000` screenshot mean squared error, live `shaderc` SPIR-V compilation of `anvil-test-pack.zip`, single-pixel mutation detection, `ANVIL_SHADER_FAULT_SKIP_INCLUDES`, `ANVIL_SHADER_FAULT_DROP_RENDERTARGETS`, and `ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS`.

## Benchmark results and limiter analysis

Benchmarks ran on an uncontended `agent-server` host with an Intel Core i5-12400 CPU, 12 logical cores, and Intel UHD Graphics 730 on Mesa `26.3.2`. The software stack used NixOS, OpenJDK `25.0.5.1+2`, and Zig `0.16.0` `-Doptimize=ReleaseFast`. Host 1-minute load average started below `1.00` before `verify-all.sh` and finished at `2.28`. Every suite interleaved `7` measured alternating pairs of `FALLBACK_JAVA` and `ACTIVE_NATIVE`, reversed order on odd pairs, and recorded `error_count = 0` and `checksum_matched = true`.

### Standalone Zig broadphase benchmark

`zig build run-bench -Doptimize=ReleaseFast` tests `1,024` entities and `1,024` AABB queries per pass across `3` warmup pairs and `7` measured alternating pairs:

- **Flat Zig scalar scan.** Median pass latency is `1.113 ms`, with a range from `1.097 ms` to `1.192 ms`.
- **Zig SIMD section broadphase.** Median pass latency is `0.867 ms`, with a range from `0.850 ms` to `0.907 ms`, for a `1.28x` speedup over the flat Zig scalar scan.
- **Work counters and syscalls.** Each pass visits `3,435` sections, evaluates `53,977` SIMD vectors across `221,104` entities, and emits `22,240` hits with `0` timed syscalls.

### Unified ServerLevel tick and Phase 1 server slice benchmarks

`AnvilBenchRunner` spawns `1,024` entities across `ArmorStand`, `ItemEntity`, `Cow`, `Pig`, `Villager`, and `Minecart` in a `5 x 5` chunk arena. It measures `7` alternating `40`-tick `ServerLevel.tick` pairs with all six server modules active.

| Report file in `bench/results/` | Loader | `FALLBACK_JAVA` median and range | `ACTIVE_NATIVE` median and range | Speedup and verified work counters |
| --- | --- | --- | --- | --- |
| `fabric-26.4.json` tick | Fabric `26.4` | `14.729 ms`, `13.560` to `17.064 ms` | `10.052 ms`, `9.794` to `12.932 ms` | `31.8%` tick time saved across `2058` queries per tick |
| `neoforge-26.4.json` tick | NeoForge `26.4.0.25-beta` | `14.418 ms`, `14.241` to `15.896 ms` | `10.301 ms`, `9.959` to `12.922 ms` | `28.6%` tick time saved across `2072` queries per tick |
| `fabric-26.4.json` query | Fabric `26.4` | `4.308 ms`, `4.227` to `4.438 ms` | `2.544 ms`, `2.466` to `2.596 ms` | `1.694x` across `89548` SIMD vectors and `48606` hits |
| `neoforge-26.4.json` query | NeoForge `26.4.0.25-beta` | `3.880 ms`, `3.748` to `4.021 ms` | `2.146 ms`, `2.065` to `2.274 ms` | `1.808x` across `85141` SIMD vectors and `48582` hits |
| `spatialv2-fabric-26.4.json` | Fabric `26.4` | `6.585 ms`, `6.361` to `7.199 ms` | `2.398 ms`, `1.679` to `2.812 ms` | `2.746x` over `2048` sweeps, `1.209x` e2e `collideBoundingBox` |
| `spatialv2-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `6.681 ms`, `6.447` to `7.667 ms` | `2.089 ms`, `1.785` to `6.015 ms` | `3.199x` over `2048` sweeps, `1.195x` e2e `collideBoundingBox` |
| `worldgen-fabric-26.4.json` | Fabric `26.4` | `37.329 ms`, `35.312` to `38.358 ms` | `13.031 ms`, `12.906` to `13.728 ms` | `2.865x` over `1344` volumes and `16515072` cells |
| `worldgen-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `37.566 ms`, `37.132` to `38.001 ms` | `13.382 ms`, `12.970` to `13.407 ms` | `2.807x` over `1344` volumes and `16515072` cells |
| `lightredstone-fabric-26.4.json` | Fabric `26.4` | `5.601 ms`, `5.435` to `5.736 ms` | `2.068 ms`, `1.998` to `2.654 ms` | `2.708x` over `6` batches and `55043` nibbles written |
| `lightredstone-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `5.550 ms`, `5.492` to `5.673 ms` | `2.014 ms`, `1.945` to `2.342 ms` | `2.757x` over `6` batches and `55043` nibbles written |
| `asset-fabric-26.4.json` | Fabric `26.4` | `16.285 ms`, `13.573` to `18.179 ms` | `6.900 ms`, `6.364` to `10.900 ms` | `2.360x` over `22400` docs and `15711528` bytes |
| `asset-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `15.934 ms`, `13.558` to `39.574 ms` | `7.709 ms`, `6.596` to `9.957 ms` | `2.067x` over `22400` docs and `14823844` bytes |
| `network-fabric-26.4.json` | Fabric `26.4` | `24.476 ms`, `23.872` to `25.542 ms` | `9.778 ms`, `9.486` to `10.237 ms` | `2.503x` over `256` frames and `2648754` processed bytes |
| `network-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `23.562 ms`, `22.968` to `24.106 ms` | `9.202 ms`, `9.160` to `9.869 ms` | `2.561x` over `256` frames and `2648754` processed bytes |

### Phase 2 headless Wayland client slice benchmarks

Each Phase 2 client benchmark runs inside a live Fabric `26.4` client under headless `weston` on Intel UHD Graphics 730 with all ten modules active. It writes its seven-pair report to `bench/results/client-<slice>-fabric-<backend>-26.4.json`.

| Report file in `bench/results/` | Backend | `FALLBACK_JAVA` median and range | `ACTIVE_NATIVE` median and range | Speedup and verified work counters |
| --- | --- | --- | --- | --- |
| `client-chunkrender-fabric-vulkan-26.4.json` | Vulkan `1.4.363` | `25.8724 ms`, `24.8856` to `27.0320 ms` | `11.1708 ms`, `10.5806` to `11.9179 ms` | `2.3161x`, `3584` `VisGraph` solves, `530432` quads sorted, `0.0` MSE |
| `client-chunkrender-fabric-opengl-26.4.json` | OpenGL `4.6 Core` | `27.8309 ms`, `26.2309` to `28.1835 ms` | `11.4677 ms`, `11.0974` to `11.9859 ms` | `2.4269x`, `3584` `VisGraph` solves, `530432` quads sorted, `0.0` MSE |
| `client-culling-fabric-vulkan-26.4.json` | Vulkan `1.4.363` | `25.8385 ms`, `24.8209` to `29.5894 ms` | `8.1877 ms`, `7.8507` to `8.7257 ms` | `3.1558x`, `112000` occluded of `134400`, `1027600` DDA rays, `0.0` MSE |
| `client-culling-fabric-opengl-26.4.json` | OpenGL `4.6 Core` | `13.6988 ms`, `13.4911` to `14.9554 ms` | `7.2751 ms`, `7.1026` to `7.8721 ms` | `1.8830x`, `112000` occluded of `134400`, `1027600` DDA rays, `0.0` MSE |
| `client-batch-fabric-vulkan-26.4.json` | Vulkan `1.4.363` | `1.0838 ms`, `1.0609` to `1.2845 ms` | `0.5406 ms`, `0.4883` to `0.5565 ms` | `2.0048x`, `89600` quads, `358400` vertices, `6459292` pixels, `0.0` MSE |
| `client-batch-fabric-opengl-26.4.json` | OpenGL `4.6 Core` | `1.0857 ms`, `1.0745` to `1.0942 ms` | `0.4717 ms`, `0.4627` to `0.5092 ms` | `2.3017x`, `89600` quads, `358400` vertices, `6459292` pixels, `0.0` MSE |
| `client-shader-fabric-vulkan-26.4.json` | Vulkan `1.4.363` | `10.3702 ms`, `6.4592` to `11.8659 ms` | `2.6381 ms`, `2.2928` to `3.1451 ms` | `3.9309x`, `896` shaders, `1344` includes, `917504` shadow boxes, `0.0` MSE |
| `client-shader-fabric-opengl-26.4.json` | OpenGL `4.6 Core` | `6.7325 ms`, `6.3936` to `13.4007 ms` | `2.7556 ms`, `2.2994` to `4.5681 ms` | `2.4432x`, `896` shaders, `1344` includes, `917504` shadow boxes, `0.0` MSE |

### Profiled limiters

Unreported Java 25 Flight Recorder runs launched from the CLI with `-XX:StartFlightRecording=settings=profile` identified the remaining bottleneck in each active module:

1. **Entity broadphase and `ServerLevel.tick`.** Runtime `AVX2` dispatch lowers native broadphase scan time inside `libanvil`. Remaining tick samples land in `Entity[]` slot materialization, `EntityTypeTest` callbacks, `BlockCollisions` palette lookups, and `Villager` `Brain` sensors.
2. **`VoxelShape` collision.** `SpatialV2Dispatcher.stageList` accounts for `55.6%` of `collideWithShapes` samples while `SpatialV2Native.collideMovementRaw` accounts for `42.8%`. In end-to-end `Entity.collideBoundingBox`, Vanilla `BlockCollisions.computeNext` chunk palette iteration dominates outside the native sweep.
3. **Worldgen Perlin volumes.** `WorldgenNative.perlinAddToVolumeRaw` reduces octave accumulation samples by `3.7x`. `MemorySegment.copy` of the `float[]` density grid across the FFM boundary dominates the remaining Java cost.
4. **Block light BFS.** Native ring buffers remove `LongOpenHashSet` and `LongArrayFIFOQueue` resizing and per-node method dispatch. `DataLayer` byte-array snapshotting and `LevelChunkSection` palette inspection dominate the remaining time.
5. **Asset JSON parsing.** Native SIMD tape scanning takes a minority of total parse time. Gson `JsonObject` `LinkedTreeMap` insertion inside `AnvilJsonTapeMaterializer` bounds end-to-end AST construction.
6. **Network packet codec.** Native `AnvilNetDeflater` and `flate.Decompress` eliminate `12.48 MB` of Vanilla `CompressionEncoder` `byte[]` churn during the benchmark. Netty `ByteBuf` allocation and `nioBuffer` descriptor creation dominate the remaining Java boundary cost.
7. **Chunk visibility and quad sorting.** Isolated native `VisGraph` flood-fill runs `2.82x` faster and centroid decode plus `AVX2` quad sort runs `3.10x` faster than Vanilla Java. Shared Java `VisGraph.setOpaque` setup and result checksum verification bound the combined pass to `2.32x` on Vulkan and `2.43x` on OpenGL.
8. **Client frustum and DDA occlusion culling.** Bulk FFM staging, empty-section DDA jumps, and skipping `80` occluded submissions cut pass latency by `3.16x` on Vulkan and `1.88x` on OpenGL. Remaining samples land in single-thread `EntityRenderer.extractRenderState` and model submission for the `16` unoccluded foreground objects.
9. **Immediate vertex batching and `NativeImage` operations.** Constant-folded critical FFM `MethodHandle` bindings, magic-multiply `div255` color scaling, and heap-slice `NativeImage` kernels eliminate `LambdaForm` dispatch and `idiv` stalls. Java `BakedQuad` field extraction before `anvil_batch_pack_baked_quads` bounds the combined pass to `2.00x` on Vulkan and `2.30x` on OpenGL.
10. **Shaderpack preprocessing and shadow cascade culling.** Single-copy archive blob staging in `AnvilShaderpackLoader` removes `15` of `16` per-stage UTF-8 copies across multi-stage packs. Java `String` and `Map` materialization of parsed `shaders.properties` and preprocessed GLSL output bounds the combined pass to `3.93x` on Vulkan and `2.44x` on OpenGL.
