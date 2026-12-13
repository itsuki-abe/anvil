# Anvil

Anvil is an optimization mod for Minecraft `26.4` on Fabric and NeoForge. It runs spatial queries in a zero-libc Zig `0.16.0` shared library connected through the Java 25 Foreign Function and Memory API.

## Build and verify

Enter the pinned Nix shell and run every verification gate with one command:

```bash
nix develop -c ./scripts/verify-all.sh
```

To package only the distributable mod JARs, run Gradle inside `nix develop`:

```bash
nix develop -c ./gradlew :fabric:build :neoforge:build
```

The build writes two production JARs that bundle all six native targets and exclude test classes:

- `fabric/build/libs/anvil-fabric-26.4-0.1.0.jar` targets Fabric Loader `0.20.1` or newer and Fabric API `0.169.3+26.4`.
- `neoforge/build/libs/anvil-neoforge-26.4-0.1.0.jar` targets NeoForge `26.4.0.25-beta` or newer.

## Supported platforms

Each mod JAR embeds six release binaries under `natives/<os>-<arch>/`:

- `natives/linux-x86_64/libanvil.so`
- `natives/linux-aarch64/libanvil.so`
- `natives/windows-x86_64/anvil.dll`
- `natives/windows-aarch64/anvil.dll`
- `natives/macos-x86_64/libanvil.dylib`
- `natives/macos-aarch64/libanvil.dylib`

At startup, `NativeLoader` hashes the embedded binary with SHA-256 and extracts it into `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>` with an atomic rename. It then binds C-ABI symbols through `SymbolLookup.libraryLookup`. On unsupported systems, Anvil moves active modules to `FALLBACK_JAVA` and runs Vanilla Java code.

## Configure modules and conflict yield

`AnvilMixinPlugin` checks loaded mod IDs and JVM properties before Mixin injection. When another installed mod owns a domain, Anvil sets that module to `YIELDED_CONFLICT` and skips its Mixins.

| Module | Status | Yield mod IDs | Scope |
| --- | --- | --- | --- |
| `OFFHEAP_CORE` | Phase 0 active | `ferritecore` | Native loader, FFM arena lifecycle, and ABI layout checks |
| `ENTITY_SPATIAL` | Phase 0 active | `lithium` | Off-heap SoA entity mirror and 4-lane `f64` SIMD AABB broadphase |
| `WORLDGEN_IO` | Planned for Phase 2 | `c2me` | SIMD noise density batching and parallel chunk codecs |
| `LIGHTING_REDSTONE` | Planned for Phase 1 | `lithium` | Native light propagation queues and redstone wire scheduling |
| `ASSET_STARTUP` | Planned for Phase 1 | None | Off-heap deduplicated `BlockState` and model tables |
| `CLIENT_CULLING` | Planned for Phase 2 | `sodium`, `entityculling` | Off-heap frustum and software occlusion culling |
| `NETWORK_CODEC` | Planned for Phase 1 | `krypton` | Pure Zig packet framing and chunk deflate compression |

Set JVM system properties at launch to override module selection:

- `-Danvil.disable=true` disables every Anvil module and skips every Mixin.
- `-Danvil.module.entity_spatial=false` disables one module by lowercase name.
- `-Danvil.forceJavaFallback=true` keeps Mixins loaded for differential tests while routing execution to `FALLBACK_JAVA`.

## Run headless parity tests and benchmarks

Run the headless Minecraft `26.4` `GameTestServer` suites on each loader:

```bash
nix develop -c ./gradlew :fabric:runGameTest
nix develop -c ./gradlew :neoforge:runGameTestServer
```

Each run executes `ParityOracle.runLiveShadowAndReplaySuite` across live `ServerLevel.tick` cycles, verifies all three `AnvilFaultMode` negative controls in `ParityOracle.runNegativeFaultControlsSuite`, and updates the committed benchmark reports in `bench/results/fabric-26.4.json` and `bench/results/neoforge-26.4.json`.

| Target with `1,024` entities and `7` alternating pairs | `FALLBACK_JAVA` query median | `ACTIVE_NATIVE` query median | Query speedup | `ServerLevel.tick` median reduction |
| --- | --- | --- | --- | --- |
| Fabric `26.4` `GameTestServer` | `3.943 ms` | `2.996 ms` | `1.316x` | `22.8%` from `16.792 ms` to `12.955 ms` |
| NeoForge `26.4.0.25-beta` `GameTestServer` | `5.330 ms` | `3.049 ms` | `1.748x` | `27.3%` from `19.544 ms` to `14.204 ms` |

Read the [Anvil architecture explanation](docs/architecture.md) for memory ownership rules, `SectionPos` ordering proofs, run ranges, and Java Flight Recorder limiter data.
