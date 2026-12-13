# Anvil

Anvil is an all-in-one optimization mod for Minecraft `26.4` on Fabric and NeoForge. It moves hot server and client data paths into a zero-libc Zig `0.16.0` shared library connected through the Java 25 Foreign Function and Memory (FFM) API.

## Build and verify

Enter the pinned Nix environment (`zig 0.16.0`, `jdk25_headless`, `python3`, `file`, `unzip`) and run the verification script:

```bash
nix develop -c ./scripts/verify-all.sh
```

To build only the distributable mod JARs after running checks, execute Gradle directly inside `nix develop`:

```bash
nix develop -c ./gradlew :fabric:build :neoforge:build
```

The build writes two single-JAR artifacts, each bundling all six native binaries:

- `fabric/build/libs/anvil-fabric-26.4-0.1.0.jar` for Fabric Loader `0.20.1+` and Fabric API `0.169.3+26.4`.
- `neoforge/build/libs/anvil-neoforge-26.4-0.1.0.jar` for NeoForge `26.4.0.25-beta+`.

## Supported platforms

Every Fabric and NeoForge JAR embeds shared libraries for six targets under `natives/<os>-<arch>/`:

- `natives/linux-x86_64/libanvil.so`
- `natives/linux-aarch64/libanvil.so`
- `natives/windows-x86_64/anvil.dll`
- `natives/windows-aarch64/anvil.dll`
- `natives/macos-x86_64/libanvil.dylib`
- `natives/macos-aarch64/libanvil.dylib`

At startup, `NativeLoader` computes the SHA-256 digest of the embedded binary, extracts it to a content-addressed cache path via an atomic temporary-file rename, and binds symbols through `SymbolLookup.libraryLookup`. On unsupported operating systems or architectures, Anvil transitions active modules to `FALLBACK_JAVA` and continues with Vanilla Java logic.

## Configure modules and conflict auto-yield

`AnvilMixinPlugin` inspects loaded mod IDs and JVM properties before Mixin bytecode injection. When a specialized mod already covers a domain, Anvil sets that module to `YIELDED_CONFLICT` and skips its Mixins.

| Module | Status | Auto-yield mod IDs | Scope |
| --- | --- | --- | --- |
| `OFFHEAP_CORE` | Phase 0 active | None | Native loader, FFM arena lifecycle, and ABI verification |
| `ENTITY_SPATIAL` | Phase 0 active | `lithium` | Off-heap SoA entity mirror and 4-wide `f64` SIMD AABB broadphase |
| `WORLDGEN_IO` | Planned (Phase 2) | `c2me` | SIMD noise density batching and parallel chunk codecs |
| `LIGHTING_REDSTONE` | Planned (Phase 1) | `lithium` | Native light propagation queues and redstone wire scheduling |
| `ASSET_STARTUP` | Planned (Phase 1) | `ferritecore` | Off-heap canonicalized `BlockState` and model tables |
| `CLIENT_CULLING` | Planned (Phase 2) | `sodium`, `entityculling` | Off-heap frustum and software occlusion culling |
| `NETWORK_CODEC` | Planned (Phase 1) | `krypton` | Pure Zig packet framing and chunk deflate compression |

Pass JVM system properties to override module resolution at launch:

- `-Danvil.disable=true` disables all Anvil modules and skips all Mixins.
- `-Danvil.module.entity_spatial=false` disables an individual module by lowercase name.
- `-Danvil.forceJavaFallback=true` keeps Mixins active for parity testing while forcing `FALLBACK_JAVA`.
- `-Danvil.parityMode=SHADOW_PARITY` checks every native spatial query against Vanilla Java in real time.

## Run headless parity and benchmarks

Run the headless Minecraft `26.4` `GameTestServer` verification suites on each loader:

```bash
nix develop -c ./gradlew :fabric:runGameTest
nix develop -c ./gradlew :neoforge:runGameTestServer
```

Each run executes multi-tick `SHADOW_PARITY` and `REPLAY_PARITY` verification, confirms that all three negative `AnvilFaultMode` injections and the empty-work check fail loudly, and writes a 7-pair alternating benchmark report (`fabric/runs/gametest/anvil-bench-fabric.json` and `neoforge/runs/gametest/anvil-bench-neoforge.json`).

| Target (`1,024` entities, `1,024` queries/pass, 7 pairs) | `FALLBACK_JAVA` median | `ACTIVE_NATIVE` median | Query speedup | Push-pass time saved |
| --- | --- | --- | --- | --- |
| Fabric `26.4` `GameTestServer` | `2.922 ms` | `1.379 ms` | `2.12x` | `57.6%` (`1.007 ms` to `0.427 ms`) |
| NeoForge `26.4.0.25-beta` `GameTestServer` | `2.937 ms` | `1.360 ms` | `2.16x` | `58.5%` (`0.980 ms` to `0.407 ms`) |

Read [docs/architecture.md](docs/architecture.md) for full run spreads, work counters, Java Flight Recorder limiter analysis, and the Phase 1 and Phase 2 design.
