# Anvil architecture

Anvil replaces allocation-heavy Minecraft `26.4` Java spatial scans with pure Zig `0.16.0` loops over world-owned off-heap memory slabs. Phase 0 defines C-ABI version `1`, the module conflict state machine, the per-world Foreign Function and Memory lifecycle, the `@Vector(4, f64)` entity broadphase, and the headless differential parity and benchmark suites on Fabric and NeoForge.

## Why Anvil uses a world-owned off-heap SoA bridge

Java-to-native acceleration in Minecraft fails when it crosses the FFM boundary at the wrong granularity.

A per-query native helper must copy entity `AABB` fields from the Java heap into native buffers on every `Level.getEntities` call. A crowded server tick executes over two thousand broadphase queries across one thousand entities, so per-call copying costs more than the Vanilla `LongAVLTreeSet` and `ClassInstanceMultiMap` scan. Moving the full entity tick into native code fails in the opposite direction because mods inject Mixins into `Entity`, `LivingEntity`, and `ServerLevel`.

Anvil maintains one off-heap Structure-of-Arrays slab per `EntitySectionStorage<Entity>`. Java keeps ownership of `Entity` instances, type casts, caller predicates, and game events. Mixins on `Entity.setBoundingBox` and `EntitySection` write coordinates into 64-byte-aligned `Arena.ofShared()` segments and set one dirty bit per slot in `dirty_words`. When a spatial query runs on the owning thread, Zig flushes only dirty slots into per-section arrays, compares four `f64` bounding boxes per vector instruction, and writes matching slot IDs into a reusable result buffer. `ClientLevel` and integrated `ServerLevel` create separate bridges and native `AnvilWorld` handles, so client render ticks and server game ticks never share mutable world state.

## Frozen C-ABI and Java 25 FFM memory ownership

`native/include/anvil.h` and `native/src/abi.zig` define ABI version `1`. Every field uses fixed-width integer and IEEE 754 types: `u32`, `i32`, `u64`, `i64`, and `f64`. Avoiding C `long` prevents LP64 and LLP64 size mismatches between Linux, macOS, and Windows.

Three checks verify struct sizes and byte offsets on every build:

1. Zig `comptime` `@sizeOf` and `@offsetOf` assertions in `native/src/abi.zig` verify `AnvilControlHeader` at `64` bytes, `AnvilSoaView` at `80` bytes, `AnvilAabb` at `48` bytes, and `AnvilQueryStats` at `48` bytes.
2. `scripts/verify-c-abi.c` compiles with `zig cc`, verifies C `_Static_assert` rules against `anvil.h`, and links `anvil_abi_version`, `anvil_world_clear`, `anvil_world_bind_soa`, and `anvil_world_query_aabb`.
3. `AnvilLayouts.verifyLayouts()` checks every Java `StructLayout` size and field offset before `Linker.nativeLinker().downcallHandle` binds native symbols.

`AnvilWorldArena` allocates `min_x`, `min_y`, `min_z`, `max_x`, `max_y`, `max_z`, `section_keys`, `type_masks`, and `dirty_words` with 64-byte alignment. When active slots exceed capacity, `AnvilWorldArena.ensureCapacity` allocates a doubled generation, copies live slot data, and binds the new `AnvilSoaView` via `anvil_world_bind_soa` before closing the old `Arena`. Binding before close guarantees that `AnvilWorld` never holds a dangling pointer. When `resyncFromVanillaSections` rebuilds the mirror after a `FALLBACK_JAVA` interval, it calls `anvil_world_clear` and `AnvilWorldArena.clearDirty` first so removed sections leave zero stale buckets or leaked native bytes.

`EntitySectionStorageMixin` records `Thread.currentThread()` when the storage is constructed. Queries from any other thread bypass `AnvilWorldBridge` and run Vanilla Java `EntitySectionStorage.getEntities` directly. Off-thread `setBoundingBox` or section updates record pending changes under `offThreadLock` for the owner thread to drain before the next native query. Each owner-thread `QueryFrame` manages its `outSlots` segment in a dedicated child `Arena` so buffer growth frees superseded segments immediately.

Minecraft `26.4` `ServerLevel.close()` calls `super.close()` before `PersistentEntitySectionManager.close()` finishes saving entities, and Vanilla never calls `ClientLevel.close()` on disconnect. Anvil therefore closes server bridges at the end of `PersistentEntitySectionManager.close()`, closes `ClientLevel` bridges in `Level.close()` when invoked, and registers an idempotent `Cleaner` action on `AnvilWorldBridge`. Inside `broadphase.zig`, `Engine` carries an atomic `ref_count` retained by the Java engine handle and by every live `World`, so `Cleaner` execution during JVM shutdown cannot free the allocator before the last `World` is destroyed.

`NativeLoader` extracts the platform binary from `/natives/<os>-<arch>/` into `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>`. It writes a temporary sibling file, checks the written SHA-256 digest, and renames the file atomically so concurrent game launches never truncate a mapped library.

## SectionPos interval proof and mid-query mutation parity

Vanilla `EntitySectionStorage.forEachAccessibleNonEmptySection` walks a `LongAVLTreeSet` of packed `SectionPos` keys in ascending signed `i64` order. Minecraft `26.4` `SectionPos.asLong(x, y, z)` packs three signed coordinates into 64 bits:

- `x` occupies bits `42` through `63` as a signed 22-bit integer whose top bit sets the `i64` sign.
- `z` occupies bits `20` through `41` as a signed 22-bit integer.
- `y` occupies bits `0` through `19` as a signed 20-bit integer.

For a fixed `x`, sweeping all 42 lower bits from `0` to all ones spans `pack(x, 0, 0)` through `pack(x, -1, -1)` in ascending order because two's-complement `-1` fills every bit of the field with `1`. Adding `1` to that upper bound carries into bit `42` and produces `pack(x + 1, 0, 0)`. Uniting those ranges across `x` from `minX` to `maxX` yields one contiguous signed `i64` interval from `pack(minX, 0, 0)` to `pack(maxX, -1, -1)`.

`native/src/spatial/broadphase.zig` keeps active `SectionBucket` IDs sorted by `section_key` alongside a hash map for `O(1)` bucket lookup. Each `anvil_world_query_aabb` call runs three stages:

1. **Coordinate validation.** Any `NaN` bound returns `ANVIL_OK` with `0` hits. Finite bounds outside signed 22-bit X or Z or signed 20-bit Y section limits return `ANVIL_ERR_FALLBACK_REQUIRED` so Java runs Vanilla traversal without integer overflow.
2. **Dirty bitset flush.** `flushDirtySlots` scans non-zero `dirty_words` with `@ctz`, clears each processed bit, and updates moved slots. Removing a slot from its previous section shifts trailing entries left by one position to match `ArrayList.remove(Object)` inside `ClassInstanceMultiMap`. Flushed slot counts accumulate in `pending_flushed_dirty_slots` until a query completes without `ANVIL_ERR_BUFFER_TOO_SMALL`, preserving exact stats across buffer resize retries.
3. **Section scan and 4-lane `f64` SIMD test.** Binary search finds the first active section at or above `pack(minX, 0, 0)` and walks through `pack(maxX, -1, -1)`, filtering unpacked `z` and `y` coordinates. Within each matching section, `@Vector(4, f64)` loads four entity bounds and evaluates strict open overlap:
	```text
	(min_x < q.max_x) & (max_x > q.min_x) &
	(min_y < q.max_y) & (max_y > q.min_y) &
	(min_z < q.max_z) & (max_z > q.min_z)
	```
	When `required_type_mask` is non-zero, a `@Vector(4, u32)` mask checks coarse entity flags before appending slot IDs in lane order. Remaining tail slots use the same scalar test.

Two Java checks preserve Vanilla semantics on edge callbacks and interface queries. First, when `EntityTypeTest.getBaseClass()` is not assignable to `Entity`, such as the Vanilla `Enemy` interface, `AnvilWorldBridge.queryTyped` returns `QueryOutcome.FALLBACK_REQUIRED` so Vanilla `ClassInstanceMultiMap.find` runs unchanged. Second, `AnvilWorldBridge` snapshots `entitiesBySlot` before invoking caller callbacks and tracks a monotonic `mutationEpoch` incremented on entity add, remove, visibility change, or `setBoundingBox`. Unmutated queries pay zero extra checks. If a callback mutates world state mid-iteration, remaining hits verify that the captured `Entity` still occupies the same slot in an accessible section within the expanded section bounds and still intersects the query `AABB`.

## Module conflict resolution

`ModuleRegistry` resolves every `AnvilModuleId` once during `AnvilMixinPlugin.onLoad`:

1. `-Danvil.disable=true` or `-Danvil.module.<id>=false` sets the module state to `DISABLED_CONFIG`.
2. Detected conflicting mods on `AnvilModuleDescriptor` set the module state to `YIELDED_CONFLICT`, including `ferritecore` for `OFFHEAP_CORE` and `lithium` for `ENTITY_SPATIAL`.
3. `AnvilMixinPlugin.shouldApplyMixin` returns `false` for `DISABLED_CONFIG` and `YIELDED_CONFLICT`, leaving Vanilla bytecode unmodified.
4. Remaining active modules load `libanvil` through `NativeLoader`, unless `-Danvil.forceJavaFallback=true` forces `FALLBACK_JAVA`.

## Differential parity verification and negative fault controls

Test classes live in `:common` `src/harness/java` and loader `gametest` source sets so production JARs contain zero test code. `ParityOracle` verifies identical observable results between `FALLBACK_JAVA` and `ACTIVE_NATIVE`:

- **Live shadow parity.** `ParityOracle.runLiveShadowAndReplaySuite` attaches a shadow observer while executing live `ServerLevel.tick` cycles, mid-callback slot-reuse probes, non-`Entity` interface `EntityTypeTest` checks, off-thread query fallback checks, and cross-section moves across `ArmorStand`, `ItemEntity`, `Cow`, `Pig`, `Villager`, and `Minecart` entities. Every native query must match `anvilQueryVanillaReference` in count, identity, and iteration order.
- **Deterministic replay digest.** `WorldTickDigest.sha256Entities` hashes raw IEEE 754 `Double.doubleToRawLongBits` coordinates, velocity vectors, bounding boxes, `onGround`, and removal flags with SHA-256 across identical seeded replays under `FALLBACK_JAVA` and `ACTIVE_NATIVE`.
- **Zero-work refusal and negative controls.** `ParityOracle.evaluateWorkloadCount` rejects runs with zero observed queries or hits. `ParityOracle.runNegativeFaultControlsSuite` injects three faults through `AnvilControlHeader.fault_mode` and confirms that each fault triggers a parity failure before resetting `ANVIL_FAULT_NONE`:
	1. `ANVIL_FAULT_INCLUSIVE_MAX_X` uses `<=` on `min_x <= query.max_x` and fails on boundary-touching boxes.
	2. `ANVIL_FAULT_REVERSE_SECTION_ORDER` reverses hit order within each visited section and fails ordered ID checks.
	3. `ANVIL_FAULT_SKIP_SCALAR_TAIL` skips the `count % 4` scalar remainder and fails on non-multiple-of-four section counts.

## Phase 0 benchmark results and limiter analysis

Benchmarks ran on `agent-server` with a 12th Gen Intel Core i5-12400 processor, 12 logical CPUs, NixOS, OpenJDK `25.0.5.1+2`, and Zig `0.16.0` `-Doptimize=ReleaseFast`. Concurrent background build containers kept host 1-minute load average between `14` and `20`, so every benchmark interleaved alternating pairs of `FALLBACK_JAVA` and `ACTIVE_NATIVE` and reversed execution order on odd pairs so both modes shared identical host noise. Every run recorded `error_count = 0` and `checksum_matched = true`.

### Standalone Zig broadphase (`zig build run-bench -Doptimize=ReleaseFast`)

The standalone runner tests `1,024` entities and `1,024` AABB queries per pass across 3 warmup pairs and 7 measured alternating pairs:

- **Flat Zig scalar scan.** Median pass latency is `1.048 ms`, with a range of `1.030 ms` to `1.097 ms`.
- **Zig `@Vector(4, f64)` section broadphase.** Median pass latency is `0.829 ms`, with a range of `0.813 ms` to `0.939 ms`, for a `1.26x` speedup over the flat Zig scalar scan.
- **Work counters and syscalls.** Each pass visits `3,435` sections, evaluates `53,977` SIMD vectors across `221,104` tested entities, emits `22,240` hits, and makes `0` syscalls inside timed passes under `strace -c`.

### Headless Minecraft `26.4` `GameTestServer` (`AnvilBenchRunner`)

`AnvilBenchRunner` spawns `1,024` live entities across `ArmorStand`, `ItemEntity`, `Cow`, `Pig`, `Villager`, and `Minecart` inside a walled `5 x 5` chunk arena spanning negative and positive sections. Before measuring, it despawns and respawns a deterministic subset to fragment slot assignments so memory order does not match entity spawn order. For the isolated query pass, both modes keep the mirror hot and toggle `ModuleRegistry.setQueryDispatchFallbackOverride` across 12 warmup pairs and 7 measured alternating pairs of `1,024` queries with `64` bounding-box updates per pass and an order-sensitive rolling hash `hash = hash * 31L + entity.getId()`. For the end-to-end server tick measurement, it runs 1 warmup pair and 7 alternating pairs of `40`-tick `ServerLevel.tick` windows covering full 20-tick and 40-tick `Villager` AI sensor cycles.

| Metric | Fabric `26.4` (`bench/results/fabric-26.4.json`) | NeoForge `26.4.0.25-beta` (`bench/results/neoforge-26.4.json`) |
| --- | --- | --- |
| `FALLBACK_JAVA` query median and range | `3.943 ms` (`3.484` to `5.539 ms`) | `5.330 ms` (`4.838` to `5.594 ms`) |
| `ACTIVE_NATIVE` query median and range | `2.996 ms` (`2.053` to `3.468 ms`) | `3.049 ms` (`2.268` to `3.763 ms`) |
| Isolated query speedup | `1.316x` | `1.748x` |
| `FALLBACK_JAVA` `ServerLevel.tick` median and range | `16.792 ms` (`14.974` to `27.268 ms`) | `19.544 ms` (`18.699` to `21.208 ms`) |
| `ACTIVE_NATIVE` `ServerLevel.tick` median and range | `12.955 ms` (`10.675` to `16.760 ms`) | `14.204 ms` (`13.635` to `17.835 ms`) |
| `ServerLevel.tick` median time saved and queries per tick | `22.8%` across `2066` queries | `27.3%` across `2071` queries |
| `queries_executed` and `dirty_slots_flushed` | `1024` and `64` | `1024` and `64` |
| `sections_visited` and `simd_vectors_evaluated` | `4266` and `86090` | `4263` and `87468` |
| `entities_tested` and `intersections_emitted` | `351641` and `48586` | `354551` and `48584` |
| `error_count` and `checksum_matched` | `0` and `true` | `0` and `true` |

### Profiled limiter

An unreported Java 25 Flight Recorder run launched from the CLI with `-XX:StartFlightRecording=settings=profile` collected `194` `Server thread` execution and native samples inside `AnvilBenchRunner`:

1. **Java post-query slot materialization and predicate callbacks limit isolated queries.** `AnvilNative.queryAabbRaw` executes in roughly `0.83 ms` to `1.09 ms` for `1,024` queries over `351,641` to `354,551` tested entity bounds because portable baseline `x86_64` lowers `@Vector(4, f64)` to paired 128-bit SSE2 `cmppd` instructions. The remaining `1.9 ms` to `2.0 ms` in `ACTIVE_NATIVE` spends its samples in `ScopedMemoryAccess.getIntUnalignedInternal` reading `48,584` to `48,586` matched slot indices, `AnvilWorldBridge` `Entity[]` lookups, `EntityTypeTest.tryCast`, `Level.lambda$getEntities$0` and `lambda$getEntities$1` predicates, and `ArrayList` accumulation.
2. **Block collision and mob AI sensors bound full `ServerLevel.tick` latency.** Across `2,066` to `2,071` broadphase queries per tick, `ACTIVE_NATIVE` cuts median full-tick time by `3.837 ms` on Fabric and `5.340 ms` on NeoForge. The remaining `12.955 ms` to `14.204 ms` per tick is dominated by `SingleValuePalette.valueFor`, `Long2ObjectOpenHashMap.get`, `BlockCollisions.computeNext`, and `Villager` `Brain` and `SecondaryPoiSensor` updates.

## Phase 1 and Phase 2 plan

Subsequent modules plug into `ModuleRegistry`, `AnvilMixinPlugin`, `AnvilWorldArena`, and `ParityOracle` under the same verification gates:

- **`ENTITY_SPATIAL` Phase 1b.** Add runtime `AVX2` and `NEON` dispatch inside `libanvil` and mirror block `VoxelShape` palettes for `Entity.collideBoundingBox`.
- **`ASSET_STARTUP`.** Move deduplicated `BlockState` neighbor tables and model quad data into read-only `OFFHEAP_CORE` slabs.
- **`LIGHTING_REDSTONE`.** Replace boxed `LongFIFOQueue` light queues and recursive wire updates with flat Zig ring buffers verified by chunk state SHA-256 digests.
- **`NETWORK_CODEC`.** Run pure Zig packet framing and deflate compression directly on Netty direct `ByteBuf` addresses.
- **`WORLDGEN_IO`.** Offload batch `DensityFunction` noise grids and chunk decompression into worker-owned Zig arenas.
- **`CLIENT_CULLING`.** Evaluate frustum planes and software occlusion over the `ENTITY_SPATIAL` slab before entity render submission.
