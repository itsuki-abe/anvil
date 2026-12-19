# Anvil

Anvil is an optimization mod for Minecraft `26.4` on Fabric and NeoForge. It runs ten subsystems in a zero-libc Zig `0.16.0` shared library connected through the Java 25 Foreign Function and Memory API, backed by a machine-checked Lean 4.19.0 and TLA+ v1.7.4 formal verification suite. Six server and shared modules accelerate `StateHolder` neighbor tables, entity broadphase queries, chunk-cached `BlockCollisions` and `VoxelShape` collisions, `PerlinNoise` and `SmearedPerlinNoise` (`BlendedNoise`) 3D volumes, `BlockLightEngine` and `SkyLightEngine` propagation, single-pass Redstone wire networks, JSON data-pack parsing, and dynamic-Huffman `zlib` plus zero-copy `AES/CFB8` packet codecs. Four client modules accelerate SIMD terrain section meshing with 7+1 directional face bucketing and Multi-Draw Indirect caching, chunk `VisGraph` flood-fill, translucent quad sorting, async `SectionOcclusionGraph` Octree traversal, animated sprite upload culling, frustum and voxel DDA occlusion culling, immediate vertex packing, `NativeImage` spans, and multi-pass RenderPearl shaderpack execution.

## Build and verify

Enter the pinned Nix shell and run all seven verification gates with one command:

```bash
nix develop -c ./scripts/verify-all.sh
```

To run only the Lean 4, TLA+, `formal/guard.sh`, and live FFM differential parity gate:

```bash
nix develop -c ./scripts/verify-formal.sh
```

To refresh all twenty committed seven-pair alternating benchmark reports in `bench/results/`, set both update variables:

```bash
ANVIL_UPDATE_BASE_BENCH=1 ANVIL_UPDATE_SLICE_BENCH=1 nix develop -c ./scripts/verify-all.sh
```

To run the headless Wayland client GameTests on Mesa `llvmpipe` and `Lavapipe` software drivers, force software rendering:

```bash
ANVIL_FORCE_SOFTWARE_GL=1 nix develop -c ./scripts/verify-client.sh
```

To package only the distributable mod JARs, run Gradle inside `nix develop`:

```bash
nix develop -c ./gradlew :fabric:build :neoforge:build
```

The build writes two production JARs that bundle all six native targets and exclude test classes:

- `fabric/build/libs/anvil-fabric-26.4-0.1.0.jar` is `1,932,420` bytes and targets Fabric Loader `0.20.1` or newer with Fabric API `0.169.3+26.4`.
- `neoforge/build/libs/anvil-neoforge-26.4-0.1.0.jar` is `1,928,070` bytes and targets NeoForge `26.4.0.25-beta` or newer.

## Supported platforms

Each mod JAR embeds six release binaries under `natives/<os>-<arch>/`:

- `natives/linux-x86_64/libanvil.so` at `352,648` bytes
- `natives/linux-aarch64/libanvil.so` at `275,336` bytes
- `natives/windows-x86_64/anvil.dll` at `415,744` bytes
- `natives/windows-aarch64/anvil.dll` at `266,752` bytes
- `natives/macos-x86_64/libanvil.dylib` at `344,735` bytes
- `natives/macos-aarch64/libanvil.dylib` at `300,400` bytes

At startup, `NativeLoader` hashes the embedded binary with SHA-256 and extracts it into `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>` with an atomic rename. It then resolves all fifty-two C-ABI v4 symbols through `SymbolLookup.libraryLookup`. On `x86_64` hosts with `AVX2` enabled in `CPUID` and `XGETBV`, `libanvil` dispatches 256-bit kernels containing `1,033` `%ymm` instructions isolated inside seven `avx2_*.zig` modules. Older `x86_64` hosts stay on baseline `SSE2` instructions. On unsupported operating systems, Anvil moves modules to `FALLBACK_JAVA` and runs Vanilla Java code.

## Configure modules and conflict yield

`AnvilMixinPlugin` checks environment side, loaded mod IDs, and JVM properties before Mixin injection. Dedicated servers load only the six static Mixins and forty-three dynamic server Mixins while keeping all seventy-five dynamic client Mixins unloaded. When another installed mod owns a domain, Anvil sets that module to `YIELDED_CONFLICT` and skips its Mixins. When `CHUNK_RENDER` yields to `sodium` or `embeddium`, `AnvilAnimatedSpriteTracker` and `AnvilShaderPipelineController` also yield their hooks while `CompiledSectionMeshMixin` synthesizes Vanilla layer slice metadata if `CLIENT_CULLING` remains active. When `dynamic_fps` or `fastquit` is loaded, `AnvilDynamicFpsController` or `AnvilFastQuitManager` yields its hooks.

| Module | Server state | GPU client state | Yield mod IDs | Accelerated subsystem |
| --- | --- | --- | --- | --- |
| `OFFHEAP_CORE` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `ferritecore`, `modernfix` | Shared `StateHolder` mixed-radix neighbor tables, native loader, reference-counted engine allocator, and C-ABI v4 checks |
| `ENTITY_SPATIAL` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `lithium` | Off-heap entity `AABB` broadphase with runtime `AVX2` dispatch, chunk-cached `BlockCollisions`, and `VoxelShape` sweeps |
| `WORLDGEN_IO` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `c2me` | Zero-ULP SIMD `PerlinNoise.addToVolume` and 40-octave `BlendedNoise` (`SmearedPerlinNoise`) 3D density accumulation |
| `LIGHTING_REDSTONE` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `scalablelux`, `starlight`, `alternate-current`, `alternate_current` | Off-heap `BlockLightEngine` and `SkyLightEngine` BFS queues plus single-pass 16-bucket Redstone wire network solver |
| `ASSET_STARTUP` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | None | Direct UTF-8 SIMD `StrictJsonParser` tape scanner and `JsonElement` materializer |
| `NETWORK_CODEC` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `krypton` | Zero-`Unsafe` Netty `Varint21` framing, RFC 1951 dynamic-Huffman zlib with `AVX2` `Adler-32`, and zero-copy `AES/CFB8` packet cipher |
| `CHUNK_RENDER` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `sodium`, `embeddium` | SIMD `SectionCompiler` terrain mesher with 7+1 face bucketing, MDI draw caching, `VisGraph` BFS, and `AVX2` quad sort |
| `CLIENT_CULLING` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `entityculling`, `moreculling` | Async `SectionOcclusionGraph` BFS and `AVX2` Octree frustum walk, AOVT block sprite upload culler, nine-ray voxel DDA culler, Dynamic FPS, and FastQuit |
| `BATCH_IMMEDIATE` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `immediatelyfast` | `AVX2` `BakedQuad` pose transform and vertex packer plus `NativeImage` RGBA SIMD kernels |
| `SHADER_PIPELINE` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `iris`, `oculus`, `optifine` | GLSL v4 `std140` reflection preprocessor, `shaderc` SPIR-V compiler, `AVX2` shadow cascade culler, and multi-pass RenderPearl shaderpack renderer |

Phase 6 adds persistent JSON configuration at `config/anvil.json`, the tabbed `AnvilVideoSettingsScreen` (wired to ModMenu on Fabric and the NeoForge config screen factory), `AnvilShaderPacksScreen` and `AnvilShaderPackSettingsScreen` linked from `AnvilGuiBridge`, Enhanced Block Entities (`AnvilEbeController` and `AnvilEbeBakedMeshEmitter` stitched to `AtlasIds.BLOCKS`), particle DDA culling, MoreCulling, lightmap caching, FerriteCore/ModernFix-style model deduplication pools and post-bake trimming, Lithium-style server tick optimizations (Clumps, activation range, `LevelChunkTicksMixin`, `PoiManagerMixin`, Hopper empty cache) plus native `ServerExplosion` raycasting (`anvil_explosion_raycast_batch_v4`), and worldgen direct palette writes, native aquifer kernels (`anvil_aquifer_find_nearest3_v4`, `anvil_aquifer_compute_batch_v4`), and region deflate.

Set JVM system properties at launch to override module selection:

- `-Danvil.disable=true` disables every Anvil module and skips every Mixin.
- `-Danvil.module.chunk_render=false` disables one module by lowercase key.
- `-Danvil.forceJavaFallback=true` keeps Mixins loaded for differential tests while routing execution to `FALLBACK_JAVA`.
- `-Danvil.shaderpack=<path>` activates a zip or directory shaderpack in `AnvilShaderPipelineController` at client startup.

## Run parity tests, formal proofs, and benchmarks

Run the formal verification gate and headless server and Wayland GPU client GameTest suites inside `nix develop`:

```bash
nix develop -c ./scripts/verify-formal.sh
nix develop -c ./gradlew :fabric:runGameTest
nix develop -c ./gradlew :neoforge:runGameTestServer
nix develop -c ./scripts/verify-client.sh
```

`scripts/verify-formal.sh` verifies ninety-nine Lean 4.19.0 theorems and lemmas (`0` `sorry`, `0` `axiom`), exhaustively checks `160,604` distinct reachable states across four TLA+ v1.7.4 concurrency specifications plus five negative-control mutations, runs `formal/guard.sh` self-tests, and executes `FormalSpecsParityTest` against live Java and Zig FFM entrypoints. Server runs on Fabric and NeoForge activate six modules simultaneously and verify fifteen fault-injection negative controls. Headless Wayland Vulkan 1.4 and OpenGL 4.6 `ClientGameTest` runs on Fabric via `:fabric:runClientGameTest` activate all ten modules simultaneously, while NeoForge runs `:neoforge:runGameTestServer` plus dual-loader Mixin bytecode and FFM parity verification. Each Fabric GPU backend verifies `854 x 480` Vanilla screenshots at `0.0000` mean squared error on Intel UHD Graphics 730 and software `llvmpipe`, live multi-pass RenderPearl shaded world rendering at `910.3913` Vulkan and `910.3912` OpenGL mean squared error with `0.0000` frame-to-frame determinism, and fourteen negative controls.

| Workload across `7` alternating pairs | Runtime | `FALLBACK_JAVA` median | `ACTIVE_NATIVE` median | Speedup or reduction |
| --- | --- | --- | --- | --- |
| `ServerLevel.tick` with `1,024` entities | Fabric `26.4` server | `13.966 ms` | `9.907 ms` | `29.1%` tick time saved |
| `ServerLevel.tick` with `1,024` entities | NeoForge `26.4.0.25-beta` server | `14.466 ms` | `9.924 ms` | `31.4%` tick time saved |
| `ENTITY_SPATIAL` `1,024` broadphase queries | Fabric `26.4` server | `4.346 ms` | `2.573 ms` | `1.689x` |
| `ENTITY_SPATIAL` `1,024` broadphase queries | NeoForge `26.4.0.25-beta` server | `4.365 ms` | `2.813 ms` | `1.552x` |
| `ENTITY_SPATIAL` `2,048` `Entity.collideWithShapes` sweeps | Fabric `26.4` server | `12.348 ms` | `5.906 ms` | `2.091x` |
| `ENTITY_SPATIAL` `2,048` `Entity.collideWithShapes` sweeps | NeoForge `26.4.0.25-beta` server | `6.257 ms` | `2.067 ms` | `3.028x` |
| `ENTITY_SPATIAL` `512` `Entity.collideBoundingBox` sweeps | Fabric `26.4` server | `6.937 ms` | `4.197 ms` | `1.653x` |
| `ENTITY_SPATIAL` `512` `Entity.collideBoundingBox` sweeps | NeoForge `26.4.0.25-beta` server | `5.438 ms` | `4.237 ms` | `1.284x` |
| `WORLDGEN_IO` `32` chunk volumes across `6` octaves | Fabric `26.4` server | `41.578 ms` | `14.016 ms` | `2.967x` |
| `WORLDGEN_IO` `32` chunk volumes across `6` octaves | NeoForge `26.4.0.25-beta` server | `40.507 ms` | `13.725 ms` | `2.951x` |
| `LIGHTING_REDSTONE` `6` block-light BFS waves | Fabric `26.4` server | `5.405 ms` | `2.029 ms` | `2.664x` |
| `LIGHTING_REDSTONE` `6` block-light BFS waves | NeoForge `26.4.0.25-beta` server | `5.492 ms` | `2.095 ms` | `2.621x` |
| `ASSET_STARTUP` `3,200` data-pack JSON documents | Fabric `26.4` server | `13.983 ms` | `6.661 ms` | `2.099x` |
| `ASSET_STARTUP` `3,200` data-pack JSON documents | NeoForge `26.4.0.25-beta` server | `13.811 ms` | `6.728 ms` | `2.053x` |
| `NETWORK_CODEC` `256` packets and `1,071,168` payload bytes | Fabric `26.4` server | `23.750 ms` | `11.057 ms` | `2.148x` |
| `NETWORK_CODEC` `256` packets and `1,071,168` payload bytes | NeoForge `26.4.0.25-beta` server | `23.943 ms` | `10.966 ms` | `2.183x` |
| `CHUNK_RENDER` SIMD terrain section mesher, `VisGraph`, and quad sort | Fabric `26.4` Vulkan 1.4 | `32.5026 ms` | `14.0970 ms` | `2.3056x` |
| `CHUNK_RENDER` SIMD terrain section mesher, `VisGraph`, and quad sort | Fabric `26.4` OpenGL 4.6 | `32.0177 ms` | `9.7722 ms` | `3.2764x` |
| `CLIENT_CULLING` section-graph Octree, AOVT sprite cull, and entity DDA | Fabric `26.4` Vulkan 1.4 | `46.6587 ms` | `18.3861 ms` | `2.5377x` |
| `CLIENT_CULLING` section-graph Octree, AOVT sprite cull, and entity DDA | Fabric `26.4` OpenGL 4.6 | `34.2532 ms` | `17.4393 ms` | `1.9641x` |
| `BATCH_IMMEDIATE` `BakedQuad` vertex packing and `NativeImage` RGBA batch | Fabric `26.4` Vulkan 1.4 | `1.1386 ms` | `0.5519 ms` | `2.0631x` |
| `BATCH_IMMEDIATE` `BakedQuad` vertex packing and `NativeImage` RGBA batch | Fabric `26.4` OpenGL 4.6 | `1.1555 ms` | `0.5477 ms` | `2.1099x` |
| `SHADER_PIPELINE` GLSL v4 reflection and `2,048`-box shadow cascade cull | Fabric `26.4` Vulkan 1.4 | `8.0184 ms` | `3.8281 ms` | `2.0946x` |
| `SHADER_PIPELINE` GLSL v4 reflection and `2,048`-box shadow cascade cull | Fabric `26.4` OpenGL 4.6 | `8.0512 ms` | `3.6212 ms` | `2.2234x` |

Read the [Anvil architecture explanation](docs/architecture.md) and [formal verification guide](formal/README.md) for C-ABI v4 struct rules, memory ownership, server and client kernel algorithms, Lean 4 and TLA+ invariants, run ranges, and Java Flight Recorder limiter data.
