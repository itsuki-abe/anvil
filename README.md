# Anvil

Anvil is an optimization mod for Minecraft `26.4` on Fabric and NeoForge. It runs ten subsystems in a zero-libc Zig `0.16.0` shared library connected through the Java 25 Foreign Function and Memory API. Six server and shared modules accelerate `StateHolder` neighbor tables, entity broadphase queries, chunk-cached `BlockCollisions` and `VoxelShape` collisions, `PerlinNoise` and `SmearedPerlinNoise` (`BlendedNoise`) 3D volumes, `BlockLightEngine` and `SkyLightEngine` propagation, single-pass Redstone wire networks, JSON data-pack parsing, and dynamic-Huffman `zlib` plus zero-copy `AES/CFB8` packet codecs. Four client modules accelerate SIMD terrain section meshing, chunk `VisGraph` flood-fill, translucent quad sorting, `SectionOcclusionGraph` Octree traversal, animated sprite upload culling, frustum and voxel DDA occlusion culling, immediate vertex packing, `NativeImage` spans, and multi-pass RenderPearl shaderpack execution.

## Build and verify

Enter the pinned Nix shell and run all seven verification gates with one command:

```bash
nix develop -c ./scripts/verify-all.sh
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

- `fabric/build/libs/anvil-fabric-26.4-0.1.0.jar` is `1,677,621` bytes and targets Fabric Loader `0.20.1` or newer with Fabric API `0.169.3+26.4`.
- `neoforge/build/libs/anvil-neoforge-26.4-0.1.0.jar` is `1,675,387` bytes and targets NeoForge `26.4.0.25-beta` or newer.

## Supported platforms

Each mod JAR embeds six release binaries under `natives/<os>-<arch>/`:

- `natives/linux-x86_64/libanvil.so` at `355,464` bytes
- `natives/linux-aarch64/libanvil.so` at `272,648` bytes
- `natives/windows-x86_64/anvil.dll` at `419,840` bytes
- `natives/windows-aarch64/anvil.dll` at `264,192` bytes
- `natives/macos-x86_64/libanvil.dylib` at `348,573` bytes
- `natives/macos-aarch64/libanvil.dylib` at `300,160` bytes

At startup, `NativeLoader` hashes the embedded binary with SHA-256 and extracts it into `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>` with an atomic rename. It then resolves all forty-nine C-ABI v4 symbols through `SymbolLookup.libraryLookup`. On `x86_64` hosts with `AVX2` enabled in `CPUID` and `XGETBV`, `libanvil` dispatches 256-bit kernels containing `1,033` `%ymm` instructions isolated inside seven `avx2_*.zig` modules. Older `x86_64` hosts stay on baseline `SSE2` instructions. On unsupported operating systems, Anvil moves modules to `FALLBACK_JAVA` and runs Vanilla Java code.

## Configure modules and conflict yield

`AnvilMixinPlugin` checks environment side, loaded mod IDs, and JVM properties before Mixin injection. Dedicated servers load only the six static Mixins and twenty-six dynamic server Mixins while keeping all forty-eight dynamic client Mixins unloaded. When another installed mod owns a domain, Anvil sets that module to `YIELDED_CONFLICT` and skips its Mixins. When `CHUNK_RENDER` yields to `sodium` or `embeddium`, `AnvilAnimatedSpriteTracker` and `AnvilShaderPipelineController` also yield their hooks. When `dynamic_fps` or `fastquit` is loaded, `AnvilDynamicFpsController` or `AnvilFastQuitManager` yields its hooks.

| Module | Server state | GPU client state | Yield mod IDs | Accelerated subsystem |
| --- | --- | --- | --- | --- |
| `OFFHEAP_CORE` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `ferritecore`, `modernfix` | Shared `StateHolder` mixed-radix neighbor tables, native loader, reference-counted engine allocator, and C-ABI v4 checks |
| `ENTITY_SPATIAL` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `lithium` | Off-heap entity `AABB` broadphase with runtime `AVX2` dispatch, chunk-cached `BlockCollisions`, and `VoxelShape` sweeps |
| `WORLDGEN_IO` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `c2me` | Zero-ULP SIMD `PerlinNoise.addToVolume` and 40-octave `BlendedNoise` (`SmearedPerlinNoise`) 3D density accumulation |
| `LIGHTING_REDSTONE` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `scalablelux`, `starlight`, `alternate-current` | Off-heap `BlockLightEngine` and `SkyLightEngine` BFS queues plus single-pass 16-bucket Redstone wire network solver |
| `ASSET_STARTUP` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | None | Direct UTF-8 SIMD `StrictJsonParser` tape scanner and `JsonElement` materializer |
| `NETWORK_CODEC` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `krypton` | Zero-`Unsafe` Netty `Varint21` framing, RFC 1951 dynamic-Huffman zlib with `AVX2` `Adler-32`, and zero-copy `AES/CFB8` packet cipher |
| `CHUNK_RENDER` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `sodium`, `embeddium` | SIMD `SectionCompiler` terrain mesher with Vanilla, Indigo, and NeoForge AO, 4,096-bit `VisGraph` BFS, and `AVX2` quad sort |
| `CLIENT_CULLING` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `entityculling`, `moreculling` | Native `SectionOcclusionGraph` BFS and `AVX2` Octree frustum walk, AOVT block sprite upload culler, nine-ray voxel DDA culler, Dynamic FPS, and FastQuit |
| `BATCH_IMMEDIATE` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `immediatelyfast` | `AVX2` `BakedQuad` pose transform and vertex packer plus `NativeImage` RGBA SIMD kernels |
| `SHADER_PIPELINE` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `iris`, `oculus`, `optifine` | GLSL v4 `std140` reflection preprocessor, `shaderc` SPIR-V compiler, `AVX2` shadow cascade culler, and multi-pass RenderPearl shaderpack renderer |

Set JVM system properties at launch to override module selection:

- `-Danvil.disable=true` disables every Anvil module and skips every Mixin.
- `-Danvil.module.chunk_render=false` disables one module by lowercase key.
- `-Danvil.forceJavaFallback=true` keeps Mixins loaded for differential tests while routing execution to `FALLBACK_JAVA`.
- `-Danvil.shaderpack=<path>` activates a zip or directory shaderpack in `AnvilShaderPipelineController` at client startup.

## Run parity tests and benchmarks

Run the headless server and Wayland GPU client GameTest suites inside `nix develop`:

```bash
nix develop -c ./gradlew :fabric:runGameTest
nix develop -c ./gradlew :neoforge:runGameTestServer
nix develop -c ./scripts/verify-client.sh
```

Server runs on Fabric and NeoForge activate six modules simultaneously and verify thirteen fault-injection negative controls. Headless Wayland Vulkan 1.4 and OpenGL 4.6 `ClientGameTest` runs on Fabric via `:fabric:runClientGameTest` activate all ten modules simultaneously, while NeoForge runs `:neoforge:runGameTestServer` plus dual-loader Mixin bytecode and FFM parity verification. Each Fabric GPU backend verifies `854 x 480` Vanilla screenshots at `0.0000` mean squared error on Intel UHD Graphics 730 and software `llvmpipe`, live multi-pass RenderPearl shaded world rendering at `910.3913` Vulkan and `910.3912` OpenGL mean squared error with `0.0000` frame-to-frame determinism, and fourteen negative controls.

| Workload across `7` alternating pairs | Runtime | `FALLBACK_JAVA` median | `ACTIVE_NATIVE` median | Speedup or reduction |
| --- | --- | --- | --- | --- |
| `ServerLevel.tick` with `1,024` entities | Fabric `26.4` server | `14.729 ms` | `10.052 ms` | `31.8%` tick time saved |
| `ServerLevel.tick` with `1,024` entities | NeoForge `26.4.0.25-beta` server | `14.418 ms` | `10.301 ms` | `28.6%` tick time saved |
| `ENTITY_SPATIAL` `1,024` broadphase queries | Fabric `26.4` server | `4.308 ms` | `2.544 ms` | `1.694x` |
| `ENTITY_SPATIAL` `1,024` broadphase queries | NeoForge `26.4.0.25-beta` server | `3.880 ms` | `2.146 ms` | `1.808x` |
| `ENTITY_SPATIAL` `2,048` `Entity.collideWithShapes` sweeps | Fabric `26.4` server | `8.861 ms` | `5.005 ms` | `1.771x` |
| `ENTITY_SPATIAL` `2,048` `Entity.collideWithShapes` sweeps | NeoForge `26.4.0.25-beta` server | `6.655 ms` | `2.171 ms` | `3.065x` |
| `ENTITY_SPATIAL` `512` `Entity.collideBoundingBox` sweeps | Fabric `26.4` server | `5.820 ms` | `5.244 ms` | `1.110x` |
| `ENTITY_SPATIAL` `512` `Entity.collideBoundingBox` sweeps | NeoForge `26.4.0.25-beta` server | `5.837 ms` | `4.801 ms` | `1.216x` |
| `WORLDGEN_IO` `32` chunk volumes across `6` octaves | Fabric `26.4` server | `40.928 ms` | `13.898 ms` | `2.945x` |
| `WORLDGEN_IO` `32` chunk volumes across `6` octaves | NeoForge `26.4.0.25-beta` server | `38.104 ms` | `13.432 ms` | `2.837x` |
| `LIGHTING_REDSTONE` `6` block-light BFS waves | Fabric `26.4` server | `6.719 ms` | `2.484 ms` | `2.705x` |
| `LIGHTING_REDSTONE` `6` block-light BFS waves | NeoForge `26.4.0.25-beta` server | `5.564 ms` | `1.991 ms` | `2.794x` |
| `ASSET_STARTUP` `3,200` data-pack JSON documents | Fabric `26.4` server | `17.102 ms` | `7.066 ms` | `2.420x` |
| `ASSET_STARTUP` `3,200` data-pack JSON documents | NeoForge `26.4.0.25-beta` server | `15.072 ms` | `7.039 ms` | `2.141x` |
| `NETWORK_CODEC` `256` packets and `1,071,168` payload bytes | Fabric `26.4` server | `25.164 ms` | `10.132 ms` | `2.484x` |
| `NETWORK_CODEC` `256` packets and `1,071,168` payload bytes | NeoForge `26.4.0.25-beta` server | `24.382 ms` | `9.843 ms` | `2.477x` |
| `CHUNK_RENDER` SIMD terrain section mesher, `VisGraph`, and quad sort | Fabric `26.4` Vulkan 1.4 | `37.1689 ms` | `15.9985 ms` | `2.3233x` |
| `CHUNK_RENDER` SIMD terrain section mesher, `VisGraph`, and quad sort | Fabric `26.4` OpenGL 4.6 | `32.0197 ms` | `14.6628 ms` | `2.1837x` |
| `CLIENT_CULLING` section-graph Octree, AOVT sprite cull, and entity DDA | Fabric `26.4` Vulkan 1.4 | `41.5772 ms` | `19.9679 ms` | `2.0822x` |
| `CLIENT_CULLING` section-graph Octree, AOVT sprite cull, and entity DDA | Fabric `26.4` OpenGL 4.6 | `33.7659 ms` | `20.4368 ms` | `1.6522x` |
| `BATCH_IMMEDIATE` `BakedQuad` vertex packing and `NativeImage` RGBA batch | Fabric `26.4` Vulkan 1.4 | `2.0181 ms` | `0.9029 ms` | `2.2351x` |
| `BATCH_IMMEDIATE` `BakedQuad` vertex packing and `NativeImage` RGBA batch | Fabric `26.4` OpenGL 4.6 | `2.1036 ms` | `0.8834 ms` | `2.3811x` |
| `SHADER_PIPELINE` GLSL v4 reflection and `2,048`-box shadow cascade cull | Fabric `26.4` Vulkan 1.4 | `12.9018 ms` | `4.1135 ms` | `3.1364x` |
| `SHADER_PIPELINE` GLSL v4 reflection and `2,048`-box shadow cascade cull | Fabric `26.4` OpenGL 4.6 | `12.7722 ms` | `5.4348 ms` | `2.3501x` |

Read the [Anvil architecture explanation](docs/architecture.md) for C-ABI v4 struct rules, memory ownership, server and client kernel algorithms, run ranges, and Java Flight Recorder limiter data.
