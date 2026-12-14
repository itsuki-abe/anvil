# Anvil

Anvil is an optimization mod for Minecraft `26.4` on Fabric and NeoForge. It runs ten subsystems in a zero-libc Zig `0.16.0` shared library connected through the Java 25 Foreign Function and Memory API. Six server and shared modules accelerate entity broadphase queries, `VoxelShape` collisions, Perlin noise volumes, block light propagation, JSON data-pack parsing, and network packet codecs. Four client modules accelerate chunk visibility, translucent quad sorting, frustum and voxel DDA occlusion culling, immediate vertex packing, `NativeImage` spans, and shaderpack compilation.

## Build and verify

Enter the pinned Nix shell and run all six verification gates with one command:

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

- `fabric/build/libs/anvil-fabric-26.4-0.1.0.jar` is `1,076,187` bytes and targets Fabric Loader `0.20.1` or newer with Fabric API `0.169.3+26.4`.
- `neoforge/build/libs/anvil-neoforge-26.4-0.1.0.jar` is `1,073,854` bytes and targets NeoForge `26.4.0.25-beta` or newer.

## Supported platforms

Each mod JAR embeds six release binaries under `natives/<os>-<arch>/`:

- `natives/linux-x86_64/libanvil.so` at `235,016` bytes
- `natives/linux-aarch64/libanvil.so` at `185,224` bytes
- `natives/windows-x86_64/anvil.dll` at `295,936` bytes
- `natives/windows-aarch64/anvil.dll` at `177,664` bytes
- `natives/macos-x86_64/libanvil.dylib` at `229,452` bytes
- `natives/macos-aarch64/libanvil.dylib` at `217,824` bytes

At startup, `NativeLoader` hashes the embedded binary with SHA-256 and extracts it into `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>` with an atomic rename. It then resolves all forty-six C-ABI v4 symbols through `SymbolLookup.libraryLookup`. On `x86_64` hosts with `AVX2` enabled in `CPUID` and `XGETBV`, `libanvil` dispatches 256-bit kernels containing `694` `%ymm` instructions isolated inside seven `avx2_*.zig` modules. Older `x86_64` hosts stay on baseline `SSE2` instructions. On unsupported operating systems, Anvil moves modules to `FALLBACK_JAVA` and runs Vanilla Java code.

## Configure modules and conflict yield

`AnvilMixinPlugin` checks environment side, loaded mod IDs, and JVM properties before Mixin injection. Dedicated servers load only the six static Mixins and fifteen dynamic server Mixins while keeping all twenty dynamic client Mixins unloaded. When another installed mod owns a domain, Anvil sets that module to `YIELDED_CONFLICT` and skips its Mixins.

| Module | Server state | GPU client state | Yield mod IDs | Accelerated subsystem |
| --- | --- | --- | --- | --- |
| `OFFHEAP_CORE` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `ferritecore` | Native loader, reference-counted engine allocator, FFM arenas, and C-ABI v4 layout checks |
| `ENTITY_SPATIAL` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `lithium` | Off-heap entity `AABB` broadphase with runtime `AVX2` dispatch and cached `VoxelShape` sweeps |
| `WORLDGEN_IO` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `c2me` | Zero-ULP SIMD `PerlinNoise.addToVolume` 3D density accumulation |
| `LIGHTING_REDSTONE` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `lithium` | Off-heap `BlockLightEngine` decrease and increase breadth-first queues |
| `ASSET_STARTUP` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | None | Direct UTF-8 SIMD `StrictJsonParser` tape scanner and `JsonElement` materializer |
| `NETWORK_CODEC` | `ACTIVE_NATIVE` | `ACTIVE_NATIVE` | `krypton` | Zero-`Unsafe` Netty `Varint21` packet framing and RFC 1950 zlib compression |
| `CHUNK_RENDER` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `sodium`, `embeddium` | 4,096-bit `VisGraph` flood-fill and `AVX2` radix translucent quad depth sorting |
| `CLIENT_CULLING` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `entityculling`, `moreculling` | Eight-wide `AVX2` frustum test, nine-ray voxel DDA occlusion culler, Dynamic FPS, and FastQuit |
| `BATCH_IMMEDIATE` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `immediatelyfast` | `AVX2` `BakedQuad` pose transform and vertex packer plus `NativeImage` RGBA SIMD kernels |
| `SHADER_PIPELINE` | `FALLBACK_JAVA` | `ACTIVE_NATIVE` | `iris`, `oculus`, `optifine` | Native `shaders.properties` parser, `#include` GLSL preprocessor with `shaderc` SPIR-V validation, and `AVX2` shadow cascade culler |

Set JVM system properties at launch to override module selection:

- `-Danvil.disable=true` disables every Anvil module and skips every Mixin.
- `-Danvil.module.chunk_render=false` disables one module by lowercase key.
- `-Danvil.forceJavaFallback=true` keeps Mixins loaded for differential tests while routing execution to `FALLBACK_JAVA`.

## Run parity tests and benchmarks

Run the headless server and Wayland GPU client GameTest suites inside `nix develop`:

```bash
nix develop -c ./gradlew :fabric:runGameTest
nix develop -c ./gradlew :neoforge:runGameTestServer
nix develop -c ./scripts/verify-client.sh
```

Server runs on Fabric and NeoForge activate six modules simultaneously and verify thirteen fault-injection negative controls. Headless Wayland Vulkan 1.4 and OpenGL 4.6 `ClientGameTest` runs on Fabric via `:fabric:runClientGameTest` activate all ten modules simultaneously, while NeoForge runs `:neoforge:runGameTestServer` plus NeoForge client bytecode and FFM parity verification. Each Fabric GPU backend verifies `854 x 480` screenshots at `0.0000` mean squared error on Intel UHD Graphics 730 and software `llvmpipe` plus ten negative controls.

| Workload across `7` alternating pairs | Runtime | `FALLBACK_JAVA` median | `ACTIVE_NATIVE` median | Speedup or reduction |
| --- | --- | --- | --- | --- |
| `ServerLevel.tick` with `1,024` entities | Fabric `26.4` server | `14.729 ms` | `10.052 ms` | `31.8%` tick time saved |
| `ServerLevel.tick` with `1,024` entities | NeoForge `26.4.0.25-beta` server | `14.418 ms` | `10.301 ms` | `28.6%` tick time saved |
| `ENTITY_SPATIAL` `1,024` broadphase queries | Fabric `26.4` server | `4.308 ms` | `2.544 ms` | `1.694x` |
| `ENTITY_SPATIAL` `1,024` broadphase queries | NeoForge `26.4.0.25-beta` server | `3.880 ms` | `2.146 ms` | `1.808x` |
| `ENTITY_SPATIAL` `2,048` `Entity.collideWithShapes` sweeps | Fabric `26.4` server | `6.585 ms` | `2.398 ms` | `2.746x` |
| `ENTITY_SPATIAL` `2,048` `Entity.collideWithShapes` sweeps | NeoForge `26.4.0.25-beta` server | `6.681 ms` | `2.089 ms` | `3.199x` |
| `ENTITY_SPATIAL` `512` `Entity.collideBoundingBox` sweeps | Fabric `26.4` server | `5.417 ms` | `4.482 ms` | `1.209x` |
| `ENTITY_SPATIAL` `512` `Entity.collideBoundingBox` sweeps | NeoForge `26.4.0.25-beta` server | `5.494 ms` | `4.595 ms` | `1.195x` |
| `WORLDGEN_IO` `32` chunk volumes across `6` octaves | Fabric `26.4` server | `37.329 ms` | `13.031 ms` | `2.865x` |
| `WORLDGEN_IO` `32` chunk volumes across `6` octaves | NeoForge `26.4.0.25-beta` server | `37.566 ms` | `13.382 ms` | `2.807x` |
| `LIGHTING_REDSTONE` `6` block-light BFS waves | Fabric `26.4` server | `5.601 ms` | `2.068 ms` | `2.708x` |
| `LIGHTING_REDSTONE` `6` block-light BFS waves | NeoForge `26.4.0.25-beta` server | `5.550 ms` | `2.014 ms` | `2.757x` |
| `ASSET_STARTUP` `3,200` data-pack JSON documents | Fabric `26.4` server | `16.285 ms` | `6.900 ms` | `2.360x` |
| `ASSET_STARTUP` `3,200` data-pack JSON documents | NeoForge `26.4.0.25-beta` server | `15.934 ms` | `7.709 ms` | `2.067x` |
| `NETWORK_CODEC` `256` packets and `1,071,168` payload bytes | Fabric `26.4` server | `24.476 ms` | `9.778 ms` | `2.503x` |
| `NETWORK_CODEC` `256` packets and `1,071,168` payload bytes | NeoForge `26.4.0.25-beta` server | `23.562 ms` | `9.202 ms` | `2.561x` |
| `CHUNK_RENDER` `VisGraph` BFS and translucent quad sort | Fabric `26.4` Vulkan 1.4 | `25.8724 ms` | `11.1708 ms` | `2.3161x` |
| `CHUNK_RENDER` `VisGraph` BFS and translucent quad sort | Fabric `26.4` OpenGL 4.6 | `27.8309 ms` | `11.4677 ms` | `2.4269x` |
| `CLIENT_CULLING` `200` entity and block-entity extract and submit passes | Fabric `26.4` Vulkan 1.4 | `25.8385 ms` | `8.1877 ms` | `3.1558x` |
| `CLIENT_CULLING` `200` entity and block-entity extract and submit passes | Fabric `26.4` OpenGL 4.6 | `13.6988 ms` | `7.2751 ms` | `1.8830x` |
| `BATCH_IMMEDIATE` `BakedQuad` vertex packing and `NativeImage` RGBA batch | Fabric `26.4` Vulkan 1.4 | `1.0838 ms` | `0.5406 ms` | `2.0048x` |
| `BATCH_IMMEDIATE` `BakedQuad` vertex packing and `NativeImage` RGBA batch | Fabric `26.4` OpenGL 4.6 | `1.0857 ms` | `0.4717 ms` | `2.3017x` |
| `SHADER_PIPELINE` GLSL `#include` preprocessing and shadow cascade cull | Fabric `26.4` Vulkan 1.4 | `10.3702 ms` | `2.6381 ms` | `3.9309x` |
| `SHADER_PIPELINE` GLSL `#include` preprocessing and shadow cascade cull | Fabric `26.4` OpenGL 4.6 | `6.7325 ms` | `2.7556 ms` | `2.4432x` |

Read the [Anvil architecture explanation](docs/architecture.md) for C-ABI v4 struct rules, memory ownership, server and client kernel algorithms, run ranges, and Java Flight Recorder limiter data.
