# Anvil architecture

Anvil replaces allocation-heavy Minecraft `26.4` Java loops with pure Zig `0.16.0` kernels over off-heap memory segments. C-ABI version `4` exports forty-nine active native entrypoints across ten modules. Headless Fabric `26.4` and NeoForge `26.4.0.25-beta` `GameTestServer` runs verify all six server and shared modules together. Headless Wayland `weston` `ClientGameTest` runs on Fabric via `:fabric:runClientGameTest` verify all ten modules together on Vulkan 1.4 and OpenGL 4.6 Core across Intel UHD Graphics 730 hardware and Mesa `llvmpipe` and `Lavapipe` software drivers, while NeoForge runs `:neoforge:runGameTestServer` plus dual-loader bytecode and FFM parity verification.

## Why Anvil crosses Java 25 FFM at slab and batch boundaries

Java-to-native acceleration in Minecraft fails when it crosses the Foreign Function and Memory boundary at the wrong granularity.

A per-box, per-vertex, or per-token native helper copies heap objects into native memory on every inner-loop call. A crowded server tick executes more than two thousand entity broadphase queries and hundreds of `VoxelShape` sweeps. A client render frame compiles multi-layer chunk terrain sections, walks multi-chunk occlusion graphs, ticks animated block-atlas sprites, packs tens of thousands of model vertices, sorts translucent chunk quads, and executes multi-pass shadow and post-composite shader pipelines. Copying individual objects per call costs more than Vanilla Java traversal. Moving full game ticks or GPU state ownership into native code also fails because mods inject Mixins into `Entity`, `LevelChunkSection`, `SectionCompiler`, `SectionOcclusionGraph`, `LevelRenderer`, `LevelExtractor`, `BufferBuilder`, `ShaderManager`, and Netty channel handlers.

Anvil keeps Java and RenderPearl in charge of game objects, GPU resources, Mixin hooks, callbacks, and protocol exceptions while batching data transfers across `MemorySegment` slabs:

- `ENTITY_SPATIAL` maintains a world-owned Structure-of-Arrays entity mirror per `EntitySectionStorage<Entity>` and caches immutable `VoxelShape` box slabs in `VoxelShapeBoxCache`.
- `WORLDGEN_IO` evaluates whole 3D `PerlinNoise.addToVolume` grids in pooled thread-local scratch segments from `WorldgenScratchPool`.
- `LIGHTING_REDSTONE` pins 2,048-byte `DataLayer` nibble arrays and 4,096-byte section opacity and emission tables for multi-section breadth-first batches in `AnvilBlockLightBridge`.
- `ASSET_STARTUP` streams raw UTF-8 resource bytes through `AnvilUtf8ResourceReader` into a single `anvil_asset_parse_json_utf8` call that returns a 64-bit structural tape.
- `NETWORK_CODEC` reads and writes Netty direct `ByteBuf` memory addresses through `ByteBuf.nioBuffer` and `MemorySegment.ofBuffer` without `sun.misc.Unsafe`.
- `CHUNK_RENDER` compiles entire `16 x 16 x 16` terrain sections over `20 x 20 x 20` neighborhood voxel slabs via `anvil_mesh_compile_section_quads`, resolves 4,096-bit `VisGraph` bitboards, and sorts `MeshData` translucent quad buffers in `ChunkRenderScratchPool`.
- `CLIENT_CULLING` traverses full `ViewArea` `SectionOcclusionGraph` grids and eight-child Octree frustum branches in `anvil_traverse_section_graph`, culls off-screen `LOCATION_BLOCKS` animated sprite uploads in `AnvilAnimatedSpriteTracker`, and batches entity and block-entity `AABB` frustum and voxel DDA culling.
- `BATCH_IMMEDIATE` packs whole `BakedQuad` lists directly into `BufferBuilder` native vertex memory and runs `NativeImage` RGBA span kernels in place over `stbi` pixel pointers.
- `SHADER_PIPELINE` stages an entire shaderpack source archive once off-heap, reflects `std140` uniform layouts and RenderPearl v4 GLSL lowerings in `anvil_shader_preprocess_glsl_v4`, culls shadow cascades, and drives live multi-pass RenderPearl shadow, G-buffer, composite, and final rendering.

## Frozen C-ABI v4 and Java 25 FFM memory ownership

Thirteen headers in `native/include/` define C-ABI version `4`. Those headers are `anvil.h`, `anvil_worldgen.h`, `anvil_lightredstone.h`, `anvil_asset.h`, `anvil_network.h`, `anvil_spatial_v2.h`, `anvil_chunkrender.h`, `anvil_culling.h`, `anvil_batch.h`, `anvil_shader.h`, `anvil_mesher_v4.h`, `anvil_occlusion_v4.h`, and `anvil_shader_v4.h`. Every ABI signature and struct field uses fixed-width integer or IEEE 754 types `u8`, `u16`, `u32`, `i32`, `u64`, `i64`, and `f64`. Float32 matrix entries, vertex positions, frustum planes, and density cells pass as raw `u32` IEEE 754 bit patterns. Avoiding C `long` prevents LP64 and LLP64 size mismatches across Linux, macOS, and Windows.

Four checks verify struct sizes, alignments, byte offsets, and Mixin bytecode bindings on every build:

1. Zig `comptime` `@sizeOf`, `@alignOf`, and `@offsetOf` assertions in `native/src/abi.zig` and each module `exports.zig` verify every `extern struct` at compile time.
2. `scripts/verify-c-abi.c` includes all twelve `scripts/abi_checks/verify_*.h` headers. It compiles with `zig cc` and links `libanvil` to verify ABI version `4` and all forty-nine exported symbols.
3. Ten Java layout classes from `AnvilLayouts` through `ShaderLayouts` run `verifyLayouts()` before `Linker.nativeLinker().downcallHandle` binds native entrypoints.
4. `scripts/verify-mixin-targets.py` validates every compiled `@Mixin` target class, `@Shadow` member, `@Accessor`, `@Invoker`, and `@Inject` or `@At` method descriptor against both Fabric `26.4` and NeoForge `26.4.0.25-beta` bytecode after passing five self-test controls.

Inside `native/src/spatial/broadphase.zig`, `Engine` tracks native allocations under an optional byte budget and holds an atomic `ref_count`. Every `AnvilWorld`, block-light BFS context, and `AnvilNetDeflater` retains a reference to `Engine` until destroyed. Client kernels in Phase 2 and Phase 3 execute statelessly over caller-owned `MemorySegment` slabs so GPU resource teardown never races with native allocators.

`NativeLoader` reads the embedded binary from classpath resource `natives/<targetId>/<libFileName>` and extracts it to `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>`. It writes a sibling temporary file, verifies the SHA-256 digest, and renames the file atomically so concurrent launches never truncate a mapped library. Every Linux `.so` builds with `link_libc = false` and carries zero `DT_NEEDED` entries.

Portable `x86_64` builds compile baseline code at `SSE2` and isolate all `1,033` `ReleaseFast` `%ymm` instructions inside seven dedicated `AVX2` modules gated by `cpu_features.zig` `CPUID` and `XGETBV` checks:

- `native/src/spatial/avx2_kernels.zig` holds `142` `%ymm` instructions across `scanSectionBucketAvx2`, `sweepSingleRunAvx2`, `sweepMultiSoaAvx2`, and `avx2_adler32`.
- `native/src/spatial/avx2_chunkrender.zig` holds `73` `%ymm` instructions in `computeQuadSortKeysAvx2`.
- `native/src/spatial/avx2_culling.zig` holds `220` `%ymm` instructions across `evaluateFrustum8Avx2` and `evaluateRayPlaneSlab8Avx2`.
- `native/src/spatial/avx2_batch.zig` holds `179` `%ymm` instructions across `packQuadPairsAvx2`, `scanTransparencySpanAvx2`, `abgrToArgbCopyAvx2`, and `fillRgbaSpanAvx2`.
- `native/src/spatial/avx2_shader.zig` holds `98` `%ymm` instructions in `cullShadowCascadeAvx2`.
- `native/src/spatial/avx2_mesher_v4.zig` holds `59` `%ymm` instructions in `evaluateHiddenFaceCull64Avx2`.
- `native/src/spatial/avx2_occlusion_v4.zig` holds `262` `%ymm` instructions in `evaluateOctreeChildren8Avx2`.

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

## Phase 2 and Phase 3 client rendering, culling, batching, and shader subsystems

### SIMD SectionCompiler terrain mesher, bitboard VisGraph, and AVX2 quad sorting

`SectionCompilerMixin`, `RenderSectionRegionAccessor`, `SectionCopyAccessor`, `SingleVariantAccessor`, and `SectionBufferBuilderAccessor` intercept both the four-argument Vanilla and Fabric `SectionCompiler.compile` entrypoint and the five-argument NeoForge `SectionCompiler.compile` overload under `CHUNK_RENDER`. `AnvilTerrainMesher` populates an 8,000-voxel `20 x 20 x 20` neighborhood slab of packed opacity flags, shade scalars, and packed sky and block light words in `ChunkRenderScratchPool`, interns distinct `BakedQuad` geometry into 128-byte `PulledFormats.MODEL_QUAD` trailer slots, and stages `AnvilMeshQuadInput` records into `anvil_mesh_compile_section_quads`.

Inside `native/src/chunkrender/terrain_mesher.zig` and `avx2_mesher_v4.zig`, `evaluateHiddenFaceCull64Avx2` evaluates hidden-face masks across sixty-four candidate quads per batch. Surviving solid, cutout, and translucent faces run bit-exact smooth ambient occlusion and flat lighting across `ANVIL_MESH_LIGHTER_VANILLA` for Vanilla `BlockModelLighter`, `ANVIL_MESH_LIGHTER_NEOFORGE_ENHANCED` for NeoForge `EnhancedBlockModelLighter`, and `ANVIL_MESH_LIGHTER_FABRIC_INDIGO` for Fabric Indigo `AoCalculator`. Those lighting passes also handle `FluidRenderer` pre-lit fluid quads and `SkyLightSectionStorage` null-`DataLayer` column projection. The kernel deduplicates `BakedQuad` trailer indices in `O(1)` scratch tables and writes 32-byte `PulledFormats.TERRAIN_FACE` records directly into `SectionBufferBuilder` native memory while delegating block-entity collection and NeoForge `AddSectionGeometryEvent` renderers.

`VisGraphMixin` and `VisibilitySetAccessor` route `VisGraph.resolve` through `AnvilChunkRenderBridge` and `native/src/chunkrender/visgraph.zig` over a 4,096-bit occupancy bitboard and unboxed `u16` stack flood-fill. For translucent water and stained glass geometry, `MeshDataMixin`, `MeshDataSortStateMixin`, `VertexSortingMixin`, and `CompactVectorArrayAccessor` connect `MeshData.sortQuads` to `anvil_decode_pulled_quad_centroids` and `anvil_sort_translucent_quads`, computing eight IEEE 754 distance-squared or orthographic Z sort keys per cycle in `avx2_chunkrender.zig` with radix index emission.

### Multi-chunk SectionOcclusionGraph Octree, AOVT sprite culling, and nine-ray voxel DDA

`SectionOcclusionGraphMixin`, `CameraFrustumCaptureMixin`, and `VisibilitySetDataAccessor` route `SectionOcclusionGraph` updates and camera visibility traversal to `AnvilSectionGraphBridge`, `AnvilSectionGraphBuffer`, and `anvil_traverse_section_graph` under `CLIENT_CULLING`. `native/src/culling/section_graph.zig` encodes each `ViewArea` section as a 64-bit state word combining its 36-bit `VisibilitySet` face-pair connectivity mask with loaded, empty, uncompiled, and valid status bits. The traversal performs division-free `RotatingSectionStorage` coordinate indexing, skips redundant distant ray steps with `NODE_POPPED_BIT`, and walks a flat scratch Octree where `avx2_occlusion_v4.zig` tests eight child octants simultaneously against six frustum planes in `evaluateOctreeChildren8Avx2` with exact Vanilla Octree child ordering. When a detached or out-of-range camera requires Vanilla traversal, `AnvilSectionGraphBridge` rebuilds Vanilla graph state once. Subsequent fallback frames let Vanilla `SectionOcclusionGraph.update` drain queued chunk propagations. Debug `getNode` and `getOctree` reads rebuild Vanilla graph state at most once per camera block, `smartCull`, chunk, or propagation change. Those debug syncs preserve `needsFrustumUpdate` so stationary frames do not repeat frustum traversal. When `Camera.captureFrustum` activates frustum capture, `CameraFrustumCaptureMixin` materializes and freezes Vanilla graph state at the pre-capture observer and `ViewArea`. While frustum capture stays active, `AnvilSectionGraphBridge` defers invalidation and propagation flags. When `Camera.killFrustum` clears frustum capture, `CameraFrustumCaptureMixin` flushes deferred flags, sets `needsFrustumUpdate`, and restores native traversal before `LevelExtractor.extract` runs.

To eliminate GPU uploads for off-screen animated block textures, `TextureAtlasMixin`, `SpriteContentsAnimationStateMixin`, `CompiledSectionMeshMixin`, `LevelRendererSpriteFlushMixin`, `TextureAtlasSpriteUvTouchMixin`, `SubmitNodeCollectionMixin`, and `MovingBlockFeatureRendererMixin` connect `AnvilAnimatedSpriteTracker` to `LOCATION_BLOCKS`. When a `CompiledSectionMesh` uploads its 128-byte `BakedQuad` trailers, `AnvilAnimatedSpriteTracker` maps packed UV midpoints through a `64 x 64` atlas lookup grid into a per-section animated sprite bitset. During `TextureAtlas.cycleAnimationFrames`, only sprites present in visible sections or touched on the render thread within the last two ticks upload to GPU memory, while `flushNewlyVisibleBlockSprites` flushes newly revealed sections before world draw calls so first-frame water, lava, portal, and fire pixels remain bit-identical.

For entities and block entities, `LevelExtractorMixin`, `FrustumAccessor`, `EntityRendererAccessor`, `ClientPlatformHooks`, `AnvilClientOcclusionCache`, and `AnvilBatchCullBuffer` batch candidate `AABB` arrays into `anvil_cull_aabbs_frustum_occlusion`. `avx2_culling.zig` tests eight `AABB` candidates at once against six frustum planes while passing infinite bounds at cardinal camera angles, and `native/src/culling/frustum_dda.zig` casts nine 3D Amanatides-Woo voxel DDA rays with empty-section jumps. `FramerateLimitTrackerMixin`, `MinecraftFastQuitMixin`, `LevelStorageSourceMixin`, and `DirectoryLockMixin` provide unfocused FPS throttling and safe Fabric background save flushing, and yield automatically when `dynamic_fps` or `fastquit` is loaded.

### AVX2 immediate BakedQuad packing and NativeImage RGBA kernels

`BufferBuilderMixin`, `PoseAccessor`, `ItemFeatureRendererMixin`, and `BlockModelFeatureRendererMixin` accelerate immediate-mode model quad submission under `BATCH_IMMEDIATE`. Instead of invoking eight per-vertex `VertexConsumer` methods across four vertices per quad, `AnvilBatchPacker` stages `AnvilBatchPoseHeader` and `AnvilBakedQuadInput` records into `anvil_batch_pack_baked_quads` and writes directly into `BufferBuilder` off-heap vertex memory. On NeoForge, `ClientPlatformHooks.isStandardVanillaQuad` delegates `BakedQuad` entries with custom per-vertex `BakedColors` or `BakedNormals` directly to `VertexConsumer.putBakedQuad` for byte-identical output.

Inside `native/src/spatial/avx2_batch.zig` and `native/src/batch/quad_packer.zig`, `packQuadPairsAvx2` transforms two four-vertex quads simultaneously across eight `f32` lanes. It matches JOML identity, pure translation, FMA, and right-associated non-FMA matrix paths at zero ULP. Color scaling uses magic-multiply `div255` arithmetic with zero `idiv` instructions while applying light emission floors. The packer preserves byte `+35` padding in 36-byte `ENTITY` vertices alongside 28-byte `BLOCK` vertices. `NativeImageMixin` routes `NativeImage.computeTransparency`, `getPixels`, and `fillRect` to `image_ops.zig` and `avx2_batch.zig` eight-pixel SIMD span kernels.

### GLSL v4 reflection preprocessor, shadow cascade culler, and RenderPearl multi-pass shader engine

`ShaderManagerMixin`, `GlslCompilerMixin`, and `LevelRendererShaderMixin` connect `SHADER_PIPELINE` to `AnvilShaderpackLoader`, `AnvilShaderPipelineController`, and `AnvilShaderPipelineRenderer`. `AnvilShaderpackSource` loads zip or directory shaderpacks into a single contiguous UTF-8 blob staged once off-heap. `native/src/shader/properties_parser.zig` parses `shaders.properties` spans in `anvil_shader_parse_properties`, while `native/src/shader/glsl_preprocessor.zig` and `shader_v4_exports.zig` implement both `anvil_shader_preprocess_glsl` and `anvil_shader_preprocess_glsl_v4`.

In `anvil_shader_preprocess_glsl_v4`, a two-pass Zig analyzer resolves `#include` graphs, parses `RENDERTARGETS`, `DRAWBUFFERS`, and shadow `const` directives, flags unsupported geometry, tessellation, or compute stages in `AnvilShaderProgramLayoutV4.unsupported_feature_flags`, reflects active loose uniform declarations into `std140` byte offsets inside `AnvilShaderUniformVar` after the 480-byte Iris builtins UBO block, and lowers fullscreen passes, Reverse-Z `shadow2D` sampling, and VBO-free pulled-terrain shadow vertex stages into `#version 450 core` GLSL compiled to SPIR-V `0x07230203` via LWJGL `shaderc`.

When an active shaderpack is configured and uses supported stages, `LevelRendererShaderMixin` invokes `AnvilShaderPipelineController.executeFrameIfActive` at the tail of `LevelRenderer.render` before `GameRenderer` clears `mainRenderTarget` depth. `AnvilShaderPipelineRenderer` culls visible terrain shadow casters through `AnvilShadowCullBridge` and `anvil_cull_shadow_cascade` in `avx2_shader.zig`. It renders the directional `shadow` depth pass over pulled chunk section buffers and binds `fallbackBlackView` on `shadowtex` uniform slots while `shadowDepthView` is attached. It then copies Vanilla color and depth into ping-pong `colortex` and `depthtex` targets, runs `composite` passes with reflected `std140` uniform blocks, and composites `final` onto `mainRenderTarget` across Vulkan 1.4 and OpenGL 4.6 Core. Unsupported packs or conflicting shader mods fall back cleanly to Vanilla rendering with zero overhead when inactive.

## Module conflict resolution and dynamic Mixin discovery

`ModuleRegistry` evaluates all ten `AnvilModuleId` entries and eighty Mixin entries during `AnvilMixinPlugin.onLoad`:

1. `-Danvil.disable=true` or `-Danvil.module.<id>=false` sets the module state to `DISABLED_CONFIG`.
2. Dedicated servers leave all four `clientOnly` modules in `FALLBACK_JAVA` and check both `MixinEnvironment.Side.CLIENT` and `AnvilBootstrap.isClientEnvironment()` so zero `net.minecraft.client.*` Mixins load on servers.
3. Installed mods listed in `AnvilModuleId.conflictingModIds()` set the owning module state to `YIELDED_CONFLICT`. Server modules yield to `ferritecore`, `lithium`, `c2me`, and `krypton`. Client modules yield `CHUNK_RENDER` to `sodium` and `embeddium`, `CLIENT_CULLING` to `entityculling` and `moreculling`, `BATCH_IMMEDIATE` to `immediatelyfast`, and `SHADER_PIPELINE` to `iris`, `oculus`, and `optifine`. When `CHUNK_RENDER` yields to `sodium` or `embeddium`, `AnvilAnimatedSpriteTracker` and `AnvilShaderPipelineController` also yield because Sodium replaces Vanilla section meshes and terrain buffers.
4. `ModuleRegistry.discoverDynamicMixins` combines the six static Mixins in `anvil.mixins.json` with twenty-six dynamic server Mixins from `META-INF/anvil-mixins/*.txt` and, on GPU clients, forty-eight dynamic client Mixins from `META-INF/anvil-client-mixins/*.txt`.
5. `AnvilBootstrap.initializeRuntime` loads `libanvil`, verifies C-ABI v4, creates the shared `AnvilEngine`, and activates six native modules on servers or all ten native modules on GPU clients.

## Differential parity verification and negative fault controls

Test suites live in `:common` `src/harness/java` and loader `gametest` source sets so production JARs ship zero test classes. Headless `GameTestServer` runs execute thirteen server fault-injection negative controls across six suites. Headless Wayland client runs execute fourteen client negative controls per graphics backend across `AnvilClientHarnessRunner` and four `ClientSliceSuite` classes:

- `ParityOracle` and `WorldTickDigest` verify live `ServerLevel.tick` shadow queries, deterministic entity SHA-256 replay digests, `ANVIL_FAULT_INCLUSIVE_MAX_X`, `ANVIL_FAULT_REVERSE_SECTION_ORDER`, and `ANVIL_FAULT_SKIP_SCALAR_TAIL`.
- `SpatialV2HarnessSuite` verifies `SSE2` and `AVX2` broadphase agreement, `3,513` direct zero-ULP multi-shape sweeps, `672` live entity obstacle-course steps, `ANVIL_SPATIAL_V2_FAULT_IGNORE_EPSILON`, and `ANVIL_SPATIAL_V2_FAULT_SWAP_XZ_ORDER`.
- `WorldgenHarnessSuite` verifies `19,367` single-thread and `29,400` concurrent `PerlinNoise.addToVolume` cells at zero ULP plus `ANVIL_WORLDGEN_FAULT_SKIP_SMOOTHSTEP` and `ANVIL_WORLDGEN_FAULT_DROP_Y_TAIL`.
- `LightRedstoneHarnessSuite` verifies `7,077,888` `DataLayer` nibbles across `1,728` sections with zero differences, four shape-occlusion fallback boundaries, `ANVIL_LIGHT_FAULT_WRONG_ATTENUATION`, and `ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE`.
- `AssetHarnessSuite` checks structural AST parity across `8,144` real `26.4` JSON files on Fabric and `8,161` on NeoForge plus `ANVIL_ASSET_FAULT_DROP_LAST_OBJECT_FIELD` and `ANVIL_ASSET_FAULT_SKIP_STRING_UNESCAPE`.
- `NetworkHarnessSuite` verifies `89` cross-pipeline Netty framing, compression, fragmentation, threshold, and exception parity checks plus `ANVIL_NET_FAULT_CORRUPT_ADLER32` and `ANVIL_NET_FAULT_TRUNCATE_VARINT`.
- `AnvilClientHarnessRunner` rebuilds all chunk sections via `LevelExtractor.allChanged()` across `FALLBACK_JAVA` and `ACTIVE_NATIVE` with all ten modules active. It verifies `0.0000` screenshot mean squared error across `409,920` pixels at `854 x 480` and checks single-pixel MSB mutation at `0.0300` mean squared error.
- `ChunkRenderClientHarnessSuite` verifies `0.0000` live screenshot mean squared error across `16` live compiled sections covering `19,734` input quads, `14,231` culled faces, and `5,451` AO-lit faces. It also checks `ANVIL_MESH_FAULT_FLAT_FULLBRIGHT_AO` at `385.2644` Vulkan and `385.2643` OpenGL mean squared error, `ANVIL_CHUNK_FAULT_INVERT_SORT_ORDER` at `10.0047` mean squared error, and `ANVIL_CHUNK_FAULT_CLEAR_VISGRAPH` at `70.1343` mean squared error.
- `CullingClientHarnessSuite` verifies `0.0000` live screenshot mean squared error across `SectionOcclusionGraph` Octree traversal, AOVT animated water sprite upload culling, `8` foreground armor stands, and `8` foreground chests while culling `80` occluded objects. It also checks `ANVIL_OCCLUSION_FAULT_CULL_ALL_SECTIONS` at `7,918.4575` mean squared error, `ANVIL_CULL_FAULT_FORCE_OCCLUDED` at `357.5435` mean squared error, and `ANVIL_CULL_FAULT_INVERT_FRUSTUM`.
- `BatchClientHarnessSuite` verifies bit-exact vertex buffers and `0.0000` live screenshot mean squared error plus `ANVIL_BATCH_FAULT_FLIP_Y_AND_SWAP_RB` at `380.3612` mean squared error and `ANVIL_BATCH_FAULT_INVERT_TRANSPARENCY`.
- `ShaderClientHarnessSuite` verifies `0.0000` Vanilla and restored post-deactivation mean squared error, live multi-pass RenderPearl shaded world rendering of `anvil-test-pack.zip` at `910.3913` Vulkan and `910.3912` OpenGL mean squared error with `0.0000` frame-to-frame determinism, `ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS` live shadow removal at `934.9889` Vulkan and `934.9884` OpenGL mean squared error, upright 2D spatial edge-gradient orientation, unsupported geometry pack fallback at `0.0000` mean squared error, single-pixel mutation detection at `0.0300` mean squared error, `ANVIL_SHADER_FAULT_SKIP_INCLUDES`, and `ANVIL_SHADER_FAULT_DROP_RENDERTARGETS`.

## Benchmark results and limiter analysis

Benchmarks ran on `agent-server` with an Intel Core i5-12400 CPU, 12 logical cores, and Intel UHD Graphics 730 on Mesa `26.3.2`. The software stack used NixOS, OpenJDK `25.0.5.1+2`, and Zig `0.16.0` `-Doptimize=ReleaseFast`. Every suite interleaved `7` measured alternating pairs of `FALLBACK_JAVA` and `ACTIVE_NATIVE`, reversed order on odd pairs so host load saw symmetric pairing across both sides, and recorded `error_count = 0` and `checksum_matched = true`.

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
| `spatialv2-fabric-26.4.json` | Fabric `26.4` | `8.861 ms`, `7.323` to `10.630 ms` | `5.005 ms`, `4.364` to `5.996 ms` | `1.771x` over `2048` sweeps, `1.110x` e2e `collideBoundingBox` |
| `spatialv2-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `6.655 ms`, `6.141` to `7.849 ms` | `2.171 ms`, `1.601` to `2.533 ms` | `3.065x` over `2048` sweeps, `1.216x` e2e `collideBoundingBox` |
| `worldgen-fabric-26.4.json` | Fabric `26.4` | `40.928 ms`, `38.297` to `43.909 ms` | `13.898 ms`, `13.455` to `16.778 ms` | `2.945x` over `1344` volumes and `16515072` cells |
| `worldgen-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `38.104 ms`, `38.029` to `38.534 ms` | `13.432 ms`, `13.337` to `13.567 ms` | `2.837x` over `1344` volumes and `16515072` cells |
| `lightredstone-fabric-26.4.json` | Fabric `26.4` | `6.719 ms`, `6.011` to `10.359 ms` | `2.484 ms`, `2.058` to `3.227 ms` | `2.705x` over `6` batches and `55043` nibbles written |
| `lightredstone-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `5.564 ms`, `5.477` to `5.622 ms` | `1.991 ms`, `1.956` to `2.381 ms` | `2.794x` over `6` batches and `55043` nibbles written |
| `asset-fabric-26.4.json` | Fabric `26.4` | `17.102 ms`, `14.611` to `20.051 ms` | `7.066 ms`, `6.816` to `10.489 ms` | `2.420x` over `22400` docs and `15711528` bytes |
| `asset-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `15.072 ms`, `13.870` to `20.511 ms` | `7.039 ms`, `6.549` to `10.937 ms` | `2.141x` over `22400` docs and `14823844` bytes |
| `network-fabric-26.4.json` | Fabric `26.4` | `25.164 ms`, `24.212` to `30.011 ms` | `10.132 ms`, `9.899` to `11.552 ms` | `2.484x` over `256` frames and `2648754` processed bytes |
| `network-neoforge-26.4.json` | NeoForge `26.4.0.25-beta` | `24.382 ms`, `23.870` to `25.748 ms` | `9.843 ms`, `9.552` to `10.568 ms` | `2.477x` over `256` frames and `2648754` processed bytes |

### Phase 2 and Phase 3 headless Wayland client slice benchmarks

Each client benchmark runs inside a live Fabric `26.4` client under headless `weston` on Intel UHD Graphics 730 with all ten modules active. It writes its seven-pair report to `bench/results/client-<slice>-fabric-<backend>-26.4.json`.

| Report file in `bench/results/` | Backend | `FALLBACK_JAVA` median and range | `ACTIVE_NATIVE` median and range | Speedup and verified work counters |
| --- | --- | --- | --- | --- |
| `client-chunkrender-fabric-vulkan-26.4.json` | Vulkan `1.4.363` | `37.1689 ms`, `24.8539` to `54.0675 ms` | `15.9985 ms`, `11.9094` to `18.7812 ms` | `2.3233x`, `560` sections meshed, `407568` culled, `159320` AO lit, `0.0` MSE |
| `client-chunkrender-fabric-opengl-26.4.json` | OpenGL `4.6 Core` | `32.0197 ms`, `30.7782` to `32.9582 ms` | `14.6628 ms`, `13.6403` to `15.1099 ms` | `2.1837x`, `560` sections meshed, `407568` culled, `159320` AO lit, `0.0` MSE |
| `client-culling-fabric-vulkan-26.4.json` | Vulkan `1.4.363` | `41.5772 ms`, `40.0254` to `48.9861 ms` | `19.9679 ms`, `19.1392` to `20.8470 ms` | `2.0822x`, `448` graph walks, `35840` occluded, `18382` sprites culled, `0.0` MSE |
| `client-culling-fabric-opengl-26.4.json` | OpenGL `4.6 Core` | `33.7659 ms`, `32.9073` to `38.4099 ms` | `20.4368 ms`, `19.5286` to `21.2921 ms` | `1.6522x`, `448` graph walks, `35840` occluded, `18381` sprites culled, `0.0` MSE |
| `client-batch-fabric-vulkan-26.4.json` | Vulkan `1.4.363` | `2.0181 ms`, `1.1788` to `2.1089 ms` | `0.9029 ms`, `0.5602` to `0.9273 ms` | `2.2351x`, `89600` quads, `358400` vertices, `6459292` pixels, `0.0` MSE |
| `client-batch-fabric-opengl-26.4.json` | OpenGL `4.6 Core` | `2.1036 ms`, `1.1929` to `2.2130 ms` | `0.8834 ms`, `0.4989` to `0.9540 ms` | `2.3811x`, `89600` quads, `358400` vertices, `6459292` pixels, `0.0` MSE |
| `client-shader-fabric-vulkan-26.4.json` | Vulkan `1.4.363` | `12.9018 ms`, `11.8598` to `15.4597 ms` | `4.1135 ms`, `3.6510` to `5.1563 ms` | `3.1364x`, `896` shaders, `917504` shadow boxes, `910.3913` shaded MSE, `0.0` MSE |
| `client-shader-fabric-opengl-26.4.json` | OpenGL `4.6 Core` | `12.7722 ms`, `9.6774` to `14.4503 ms` | `5.4348 ms`, `4.6946` to `6.8676 ms` | `2.3501x`, `896` shaders, `917504` shadow boxes, `910.3912` shaded MSE, `0.0` MSE |

### Profiled limiters

Unreported Java 25 Flight Recorder runs launched from the CLI with `-XX:StartFlightRecording=settings=profile` identified the remaining bottleneck in each active module:

1. **Entity broadphase and `ServerLevel.tick`.** Runtime `AVX2` dispatch lowers native broadphase scan time inside `libanvil`. Remaining tick samples land in `Entity[]` slot materialization, `EntityTypeTest` callbacks, `BlockCollisions` palette lookups, and `Villager` `Brain` sensors.
2. **`VoxelShape` collision.** `SpatialV2Dispatcher.stageList` accounts for `55.6%` of `collideWithShapes` samples while `SpatialV2Native.collideMovementRaw` accounts for `42.8%`. In end-to-end `Entity.collideBoundingBox`, Vanilla `BlockCollisions.computeNext` chunk palette iteration dominates outside the native sweep.
3. **Worldgen Perlin volumes.** `WorldgenNative.perlinAddToVolumeRaw` reduces octave accumulation samples by `3.7x`. `MemorySegment.copy` of the `float[]` density grid across the FFM boundary dominates the remaining Java cost.
4. **Block light BFS.** Native ring buffers remove `LongOpenHashSet` and `LongArrayFIFOQueue` resizing and per-node method dispatch. `DataLayer` byte-array snapshotting and `LevelChunkSection` palette inspection dominate the remaining time.
5. **Asset JSON parsing.** Native SIMD tape scanning takes a minority of total parse time. Gson `JsonObject` `LinkedTreeMap` insertion inside `AnvilJsonTapeMaterializer` bounds end-to-end AST construction.
6. **Network packet codec.** Native `AnvilNetDeflater` and `flate.Decompress` eliminate `12.48 MB` of Vanilla `CompressionEncoder` `byte[]` churn during the benchmark. Netty `ByteBuf` allocation and `nioBuffer` descriptor creation dominate the remaining Java boundary cost.
7. **SIMD terrain section meshing, `VisGraph`, and quad sorting.** Native `AVX2` 64-quad hidden-face culling, smooth ambient occlusion, `O(1)` slot deduplication, and direct 32-byte `PulledFormats` face emission remove Java `AoCalculator` and `BlockModelLighter` inner loops. Remaining JFR samples land in `SectionCopy.getBlockState` palette reads, `Long2IntOpenHashMap.get` light-section lookups, and `AnvilTerrainMesher.populateNeighborhoodStatesAndFlags`, bounding the combined pass to `2.32x` on Vulkan and `2.18x` on OpenGL.
8. **Section-graph Octree traversal, AOVT sprite culling, and entity DDA culling.** Skipping off-screen block-atlas sprite uploads, flat scratch Octree `AVX2` frustum checks, and bulk nine-ray voxel DDA culling cut combined pass latency to `2.08x` on Vulkan and `1.65x` on OpenGL. Remaining JFR samples land in `anvil_traverse_section_graph` FFM downcalls across `2,904` `ViewArea` sections, `RenderSection.getSectionMesh` list assembly, and render-thread foreground `Entity` and `BlockEntity` state extraction. In isolated `cull_graph_only_ms` sub-timings across `64` forced `2,904`-section rebuilds without atlas or submission work, FFM marshaling measures `17.5395 ms` against `15.9924 ms` in Java on OpenGL.
9. **Immediate vertex batching and `NativeImage` operations.** Constant-folded critical FFM `MethodHandle` bindings, magic-multiply `div255` color scaling, and heap-slice `NativeImage` kernels eliminate `LambdaForm` dispatch and `idiv` stalls. Java `BakedQuad` field extraction before `anvil_batch_pack_baked_quads` bounds the combined pass to `2.24x` on Vulkan and `2.38x` on OpenGL.
10. **GLSL v4 reflection, shadow cascade culling, and RenderPearl multi-pass rendering.** Single-copy archive blob staging, two-pass Zig `std140` uniform reflection, and `AVX2` twelve-plane shadow cascade culling cut preprocessing and shadow-cull latency by `3.14x` on Vulkan and `2.35x` on OpenGL. Remaining CPU samples land in Java `String` and `AnvilShaderProgramLayoutV4Snapshot` materialization, while live multi-pass `shadow`, `gbuffers`, `composite`, and `final` execution is GPU fill-rate bound on Intel UHD Graphics 730.
