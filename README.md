# Anvil

Anvil is an optimization mod for Minecraft `26.4` on Fabric and NeoForge. It runs six server and shared subsystems in a zero-libc Zig `0.16.0` shared library connected through the Java 25 Foreign Function and Memory API. Accelerated paths cover entity spatial queries, `VoxelShape` collisions, Perlin noise volumes, block light propagation, JSON data-pack parsing, and network packet codecs.

## Build and verify

Enter the pinned Nix shell and run every verification gate with one command:

```bash
nix develop -c ./scripts/verify-all.sh
```

To refresh the committed seven-pair alternating benchmark reports in `bench/results/`, pass both update variables:

```bash
ANVIL_UPDATE_BASE_BENCH=1 ANVIL_UPDATE_SLICE_BENCH=1 nix develop -c ./scripts/verify-all.sh
```

To package only the distributable mod JARs, run Gradle inside `nix develop`:

```bash
nix develop -c ./gradlew :fabric:build :neoforge:build
```

The build writes two production JARs that bundle all six native targets and exclude test classes:

- `fabric/build/libs/anvil-fabric-26.4-0.1.0.jar` is `525,196` bytes and targets Fabric Loader `0.20.1` or newer with Fabric API `0.169.3+26.4`.
- `neoforge/build/libs/anvil-neoforge-26.4-0.1.0.jar` is `523,140` bytes and targets NeoForge `26.4.0.25-beta` or newer.

## Supported platforms

Each mod JAR embeds six release binaries under `natives/<os>-<arch>/`:

- `natives/linux-x86_64/libanvil.so`
- `natives/linux-aarch64/libanvil.so`
- `natives/windows-x86_64/anvil.dll`
- `natives/windows-aarch64/anvil.dll`
- `natives/macos-x86_64/libanvil.dylib`
- `natives/macos-aarch64/libanvil.dylib`

At startup, `NativeLoader` hashes the embedded binary with SHA-256 and extracts it into `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>` with an atomic rename. It then binds C-ABI v2 symbols through `SymbolLookup.libraryLookup`. On `x86_64` hosts with `AVX2` enabled in `CPUID` and `XGETBV`, `libanvil` dispatches 256-bit `f64` kernels isolated inside `avx2_kernels.zig`. Older `x86_64` hosts stay on baseline `SSE2` instructions. On unsupported operating systems, Anvil moves modules to `FALLBACK_JAVA` and runs Vanilla Java code.

## Configure modules and conflict yield

`AnvilMixinPlugin` checks loaded mod IDs and JVM properties before Mixin injection. When another installed mod owns a domain, Anvil sets that module to `YIELDED_CONFLICT` and skips its Mixins.

| Module | Headless `26.4` state | Yield mod IDs | Accelerated subsystem |
| --- | --- | --- | --- |
| `OFFHEAP_CORE` | `ACTIVE_NATIVE` | `ferritecore` | Native loader, reference-counted engine allocator, FFM arenas, and C-ABI v2 layout checks |
| `ENTITY_SPATIAL` | `ACTIVE_NATIVE` | `lithium` | Off-heap entity `AABB` broadphase with runtime `AVX2` dispatch and cached `VoxelShape` movement sweeps |
| `WORLDGEN_IO` | `ACTIVE_NATIVE` | `c2me` | Zero-ULP SIMD `PerlinNoise.addToVolume` 3D density accumulation |
| `LIGHTING_REDSTONE` | `ACTIVE_NATIVE` | `lithium` | Off-heap `BlockLightEngine` decrease and increase breadth-first queues |
| `ASSET_STARTUP` | `ACTIVE_NATIVE` | None | Direct UTF-8 SIMD `StrictJsonParser` tape scanner and `JsonElement` materializer |
| `NETWORK_CODEC` | `ACTIVE_NATIVE` | `krypton` | Zero-`Unsafe` Netty `Varint21` packet framing and RFC 1950 zlib compression |
| `CLIENT_CULLING` | `FALLBACK_JAVA` | `sodium`, `entityculling` | Phase 2 frustum and software occlusion culling for GPU clients |

Set JVM system properties at launch to override module selection:

- `-Danvil.disable=true` disables every Anvil module and skips every Mixin.
- `-Danvil.module.entity_spatial=false` disables one module by lowercase key.
- `-Danvil.forceJavaFallback=true` keeps Mixins loaded for differential tests while routing execution to `FALLBACK_JAVA`.

## Run headless parity tests and benchmarks

Run the headless Minecraft `26.4` `GameTestServer` suites on each loader:

```bash
nix develop -c ./gradlew :fabric:runGameTest
nix develop -c ./gradlew :neoforge:runGameTestServer
```

Each run activates all six server-capable native modules simultaneously and executes live shadow and deterministic replay checks. It also verifies all thirteen fault-injection negative controls and measures seven alternating `FALLBACK_JAVA` and `ACTIVE_NATIVE` pairs per benchmark.

| Workload across `7` alternating pairs | Loader | `FALLBACK_JAVA` median | `ACTIVE_NATIVE` median | Speedup or reduction |
| --- | --- | --- | --- | --- |
| `ServerLevel.tick` with `1,024` entities | Fabric `26.4` | `12.799 ms` | `9.718 ms` | `24.1%` tick time saved |
| `ServerLevel.tick` with `1,024` entities | NeoForge `26.4.0.25-beta` | `13.881 ms` | `10.041 ms` | `27.7%` tick time saved |
| `ENTITY_SPATIAL` `1,024` broadphase queries | Fabric `26.4` | `4.197 ms` | `2.625 ms` | `1.599x` |
| `ENTITY_SPATIAL` `1,024` broadphase queries | NeoForge `26.4.0.25-beta` | `3.660 ms` | `2.175 ms` | `1.683x` |
| `ENTITY_SPATIAL` `2,048` `Entity.collideWithShapes` sweeps | Fabric `26.4` | `8.109 ms` | `2.575 ms` | `3.150x` |
| `ENTITY_SPATIAL` `2,048` `Entity.collideWithShapes` sweeps | NeoForge `26.4.0.25-beta` | `6.266 ms` | `1.697 ms` | `3.692x` |
| `ENTITY_SPATIAL` `512` `Entity.collideBoundingBox` sweeps | Fabric `26.4` | `5.368 ms` | `4.488 ms` | `1.196x` |
| `ENTITY_SPATIAL` `512` `Entity.collideBoundingBox` sweeps | NeoForge `26.4.0.25-beta` | `5.071 ms` | `4.211 ms` | `1.204x` |
| `WORLDGEN_IO` `32` chunk volumes across `6` octaves | Fabric `26.4` | `37.458 ms` | `12.806 ms` | `2.925x` |
| `WORLDGEN_IO` `32` chunk volumes across `6` octaves | NeoForge `26.4.0.25-beta` | `36.411 ms` | `12.859 ms` | `2.832x` |
| `LIGHTING_REDSTONE` `6` block-light BFS waves | Fabric `26.4` | `5.332 ms` | `2.021 ms` | `2.638x` |
| `LIGHTING_REDSTONE` `6` block-light BFS waves | NeoForge `26.4.0.25-beta` | `5.582 ms` | `2.088 ms` | `2.674x` |
| `ASSET_STARTUP` `3,200` data-pack JSON documents | Fabric `26.4` | `16.727 ms` | `7.389 ms` | `2.264x` |
| `ASSET_STARTUP` `3,200` data-pack JSON documents | NeoForge `26.4.0.25-beta` | `15.879 ms` | `6.859 ms` | `2.315x` |
| `NETWORK_CODEC` `256` packets and `1,071,168` payload bytes | Fabric `26.4` | `27.372 ms` | `11.754 ms` | `2.329x` |
| `NETWORK_CODEC` `256` packets and `1,071,168` payload bytes | NeoForge `26.4.0.25-beta` | `24.266 ms` | `9.747 ms` | `2.489x` |

Read the [Anvil architecture explanation](docs/architecture.md) for C-ABI v2 struct rules, memory ownership, and `SectionPos` and IEEE 754 parity proofs. That guide also covers run ranges and Java Flight Recorder limiter data.
