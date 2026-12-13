# Anvil architecture

Anvil replaces allocation-heavy Minecraft `26.4` Java spatial scans with pure Zig `0.16.0` loops over world-owned off-heap memory slabs. Phase 0 establishes C-ABI version `1`, the module conflict state machine, the per-world Foreign Function and Memory bridge, and the `@Vector(4, f64)` entity broadphase. Headless `GameTestServer` suites verify parity and benchmark throughput on Fabric and NeoForge.

## Why Anvil uses a world-owned off-heap SoA bridge

Java-to-native acceleration in Minecraft fails when it crosses the FFM boundary at the wrong granularity.

A per-query native helper copies entity `AABB` fields from the Java heap into native buffers on every `Level.getEntities` call. A crowded server tick runs over two thousand broadphase queries across one thousand entities. Per-call copying therefore costs more than the Vanilla `LongAVLTreeSet` and `ClassInstanceMultiMap` scan. Moving the full entity tick into native code also fails because mods inject Mixins into `Entity`, `LivingEntity`, and `ServerLevel`.

Anvil keeps one off-heap Structure-of-Arrays slab per `EntitySectionStorage<Entity>`. Java retains ownership of `Entity` instances, type casts, caller predicates, and game events. Mixins on `Entity.setBoundingBox` and `EntitySection` write coordinates into 64-byte-aligned `Arena.ofShared()` segments and set one dirty bit per slot in `dirtyWords`. When a spatial query runs on the owning thread, Zig flushes only dirty slots into per-section arrays. Zig then compares four `f64` bounding boxes per vector operation and writes matching slot IDs into a reusable buffer. `ClientLevel` and integrated `ServerLevel` create separate bridges and native `AnvilWorld` handles, so client render ticks and server game ticks never share mutable world state.

## Frozen C-ABI and Java 25 FFM memory ownership

`native/include/anvil.h` and `native/src/abi.zig` define ABI version `1`. Every field uses fixed-width integer and IEEE 754 types: `u32`, `i32`, `u64`, `i64`, and `f64`. Avoiding C `long` prevents LP64 and LLP64 size mismatches across Linux, macOS, and Windows.

Three checks verify struct sizes and byte offsets on every build:

1. Zig `comptime` `@sizeOf` and `@offsetOf` assertions in `native/src/abi.zig` verify `ControlHeader` at `64` bytes, `SoaView` at `80` bytes, `Aabb` at `48` bytes, and `QueryStats` at `48` bytes.
2. `scripts/verify-c-abi.c` compiles with `zig cc`, runs runtime `assert` checks on every C struct size and field offset in `anvil.h`, and links `libanvil` to test `anvil_abi_version`, `anvil_target_info`, `anvil_engine_create`, `anvil_world_create`, and `anvil_world_clear`.
3. `AnvilLayouts.verifyLayouts()` checks every Java `StructLayout` size and field offset before `Linker.nativeLinker().downcallHandle` binds native symbols.

`AnvilWorldArena` allocates `control`, `dirtyWords`, `minX`, `minY`, `minZ`, `maxX`, `maxY`, `maxZ`, and `typeMask` segments with 64-byte alignment and exposes them through `AnvilSoaView`. When active slots exceed capacity, `AnvilWorldArena.ensureCapacity` allocates a doubled generation and copies live slot data. It binds the new `AnvilSoaView` via `anvil_world_bind_soa` before closing the retired `Arena`. Binding before close guarantees that `AnvilWorld` never holds a dangling pointer. When `resyncFromVanillaSections` rebuilds the mirror after a `FALLBACK_JAVA` interval, it calls `anvil_world_clear` and `AnvilWorldArena.clearDirty` first. Removed sections leave zero stale buckets or leaked native bytes.

`EntitySectionStorageMixin` records `Thread.currentThread()` when the storage is constructed. Queries from any other thread bypass `AnvilWorldBridge` and run Vanilla Java `EntitySectionStorage.getEntities` directly. Off-thread `setBoundingBox` or section updates record pending changes under `offThreadLock` for the owner thread to drain before the next native query. Each owner-thread `QueryFrame` allocates its `outSlots` segment inside a dedicated child `Arena` so buffer growth frees superseded segments immediately.

Minecraft `26.4` `ServerLevel.close()` calls `super.close()` before `PersistentEntitySectionManager.close()` finishes saving entities. Vanilla also never calls `ClientLevel.close()` on disconnect. Anvil therefore closes server bridges at the end of `PersistentEntitySectionManager.close()`, closes `ClientLevel` bridges in `Level.close()` when invoked, and registers an idempotent `Cleaner` action on `AnvilWorldBridge`. Inside `broadphase.zig`, `Engine` carries an atomic `ref_count` retained by the Java engine handle and by every live `World`. `Cleaner` execution during JVM shutdown cannot free the allocator before the last `World` is destroyed.

`NativeLoader` reads the embedded binary from classpath resource `natives/<targetId>/<libFileName>` and writes `<gameDir>/.anvil/natives/<targetId>/<sha256_prefix16>-<libFileName>`. It writes a temporary sibling file, verifies the SHA-256 digest, and renames the file atomically so concurrent launches never truncate a mapped library.

## SectionPos interval proof and mid-query mutation parity

Vanilla `EntitySectionStorage.forEachAccessibleNonEmptySection` walks a `LongAVLTreeSet` of packed `SectionPos` keys in ascending signed `i64` order. Minecraft `26.4` `SectionPos.asLong(x, y, z)` packs three signed coordinates into 64 bits:

- `x` occupies bits `42` through `63` as a signed 22-bit integer whose top bit sets the `i64` sign.
- `z` occupies bits `20` through `41` as a signed 22-bit integer.
- `y` occupies bits `0` through `19` as a signed 20-bit integer.

For a fixed `x`, sweeping all 42 lower bits from `0` to all ones spans `pack(x, 0, 0)` through `pack(x, -1, -1)` in ascending order. Two's-complement `-1` fills every bit of the field with `1`. Adding `1` to that upper bound carries into bit `42` and produces `pack(x + 1, 0, 0)`. Uniting those ranges across `x` from `minX` to `maxX` yields one contiguous signed `i64` interval from `pack(minX, 0, 0)` to `pack(maxX, -1, -1)`.

`native/src/spatial/broadphase.zig` keeps active `SectionBucket` IDs sorted by `section_key` alongside a hash map for `O(1)` bucket lookup. Each `anvil_world_query_aabb` call runs three stages:

1. **Coordinate validation.** Any `NaN` bound returns `ANVIL_OK` with `0` hits. Finite bounds outside signed 22-bit X or Z or signed 20-bit Y section limits return `ANVIL_ERR_FALLBACK_REQUIRED` so Java runs Vanilla traversal without integer overflow.
2. **Dirty bitset flush.** `flushDirtySlots` scans non-zero `dirty_words` with `@ctz`, clears each processed bit, and updates moved slots. Removing a slot from its previous section shifts trailing entries left by one position to match `ArrayList.remove(Object)` inside `ClassInstanceMultiMap`. Flushed slot counts accumulate in `pending_flushed_dirty_slots` until a query succeeds without `ANVIL_ERR_BUFFER_TOO_SMALL`, which preserves exact stats across buffer resize retries.
3. **Section scan and 4-lane `f64` SIMD test.** Binary search finds the first active section at or above `pack(minX, 0, 0)` and walks through `pack(maxX, -1, -1)`, filtering unpacked `z` and `y` coordinates. Within each matching section, `@Vector(4, f64)` loads four entity bounds and evaluates strict open overlap:
	```text
	(min_x < q.max_x) & (max_x > q.min_x) &
	(min_y < q.max_y) & (max_y > q.min_y) &
	(min_z < q.max_z) & (max_z > q.min_z)
	```
	For each matched lane, a scalar `u64` bitwise test checks `(bucket.type_masks[idx] & required_type_mask) != 0` when `required_type_mask` is non-zero before appending slot IDs in lane order. Remaining tail slots run the same test.

Two Java checks preserve Vanilla semantics on interface queries and mutating callbacks. First, when `EntityTypeTest.getBaseClass()` is not assignable to `Entity`, such as the Vanilla `Enemy` interface, `AnvilWorldBridge.queryTyped` returns `QueryOutcome.FALLBACK_REQUIRED` so Vanilla `ClassInstanceMultiMap.find` runs unchanged. Second, `AnvilWorldBridge` snapshots `entitiesBySlot` before invoking caller callbacks and increments `mutationEpoch` on entity add, remove, visibility change, or `setBoundingBox`. Unmutated queries pay zero extra checks. When a callback mutates world state mid-iteration, remaining hits verify that the captured `Entity` still occupies the same slot in an accessible section within the expanded section bounds and still intersects the query `AABB`.

## Module conflict resolution

`ModuleRegistry` resolves every `AnvilModuleId` once during `AnvilMixinPlugin.onLoad`:

1. `-Danvil.disable=true` or `-Danvil.module.<id>=false` sets the module state to `DISABLED_CONFIG`.
2. Detected conflicting mods declared on `AnvilModuleId.conflictingModIds()` set the module state to `YIELDED_CONFLICT`, including `ferritecore` for `OFFHEAP_CORE` and `lithium` for `ENTITY_SPATIAL`.
3. `AnvilMixinPlugin.shouldApplyMixin` returns `false` for `DISABLED_CONFIG` and `YIELDED_CONFLICT`, which leaves Vanilla bytecode unmodified.
4. Remaining active modules load `libanvil` through `NativeLoader`, unless `-Danvil.forceJavaFallback=true` forces `FALLBACK_JAVA`.

## Differential parity verification and negative fault controls

Test classes live in `:common` `src/harness/java` and loader `gametest` source sets so production JARs contain zero test code. `ParityOracle` verifies identical observable results between `FALLBACK_JAVA` and `ACTIVE_NATIVE`:

- **Live shadow parity.** `ParityOracle.runLiveShadowAndReplaySuite` attaches a shadow observer during live `ServerLevel.tick` cycles across `ArmorStand`, `ItemEntity`, `Cow`, `Pig`, `Villager`, and `Minecart` entities. It also tests mid-callback slot reuse, non-`Entity` interface `EntityTypeTest` queries, off-thread query fallbacks, and cross-section movement. Every native query must match `anvilQueryVanillaReference` in count, identity, and iteration order.
- **Deterministic replay digest.** `WorldTickDigest.sha256Entities` hashes raw IEEE 754 `Double.doubleToRawLongBits` coordinates, velocity vectors, bounding boxes, `onGround`, and removal flags with SHA-256 across identical seeded replays under `FALLBACK_JAVA` and `ACTIVE_NATIVE`.
- **Zero-work refusal and negative controls.** `ParityOracle.evaluateWorkloadCount` rejects runs with zero observed queries or hits. `ParityOracle.runNegativeFaultControlsSuite` injects three faults through `AnvilControlHeader.fault_mode` and confirms that each fault triggers a parity failure before restoring `ANVIL_FAULT_NONE`:
	1. `ANVIL_FAULT_INCLUSIVE_MAX_X` uses `<=` on `min_x <= query.max_x` and fails on boundary-touching boxes.
	2. `ANVIL_FAULT_REVERSE_SECTION_ORDER` reverses hit order within each visited section and fails ordered ID checks.
	3. `ANVIL_FAULT_SKIP_SCALAR_TAIL` skips the `count % 4` scalar remainder and fails on non-multiple-of-four section counts.

## Phase 0 benchmark results and limiter analysis

Benchmarks ran on `agent-server` with a 12th Gen Intel Core i5-12400 CPU, 12 logical cores, NixOS, OpenJDK `25.0.5.1+2`, and Zig `0.16.0` `-Doptimize=ReleaseFast`. Background build containers held host 1-minute load average between `14` and `20`. Every benchmark therefore interleaved alternating pairs of `FALLBACK_JAVA` and `ACTIVE_NATIVE` and reversed execution order on odd pairs so both modes saw identical host noise. Every run recorded `error_count = 0` and `checksum_matched = true`.

### Standalone Zig broadphase benchmark

`zig build run-bench -Doptimize=ReleaseFast` tests `1,024` entities and `1,024` AABB queries per pass across 3 warmup pairs and 7 measured alternating pairs:

- **Flat Zig scalar scan.** Median pass latency is `1.048 ms`, with a range from `1.030 ms` to `1.097 ms`.
- **Zig `@Vector(4, f64)` section broadphase.** Median pass latency is `0.829 ms`, with a range from `0.813 ms` to `0.939 ms` and a `1.26x` speedup over the flat Zig scalar scan.
- **Work counters and syscalls.** Each pass visits `3,435` sections, evaluates `53,977` SIMD vectors across `221,104` tested entities, emits `22,240` hits, and makes `0` syscalls inside timed passes under `strace -c`.

### Headless Minecraft `26.4` `GameTestServer` benchmark

`AnvilBenchRunner` spawns `1,024` live entities across `ArmorStand`, `ItemEntity`, `Cow`, `Pig`, `Villager`, and `Minecart` inside a walled `5 x 5` chunk arena spanning negative and positive sections. Before measuring, it despawns and respawns a deterministic subset to fragment slot IDs away from spawn order. The isolated query pass keeps the mirror hot and toggles `ModuleRegistry.setQueryDispatchFallbackOverride` across 12 warmup pairs and 7 measured alternating pairs of `1,024` queries with `64` bounding-box updates per pass. An order-sensitive rolling hash `hash = hash * 31L + entity.getId()` verifies identical results. The end-to-end server tick pass runs 1 warmup pair and 7 alternating pairs of `40`-tick `ServerLevel.tick` windows covering full 20-tick and 40-tick `Villager` AI sensor cycles.

| Metric | Fabric `26.4` | NeoForge `26.4.0.25-beta` |
| --- | --- | --- |
| Committed report path | `bench/results/fabric-26.4.json` | `bench/results/neoforge-26.4.json` |
| `FALLBACK_JAVA` query median | `3.943 ms` | `5.330 ms` |
| `FALLBACK_JAVA` query min to max | `3.484 ms` to `5.539 ms` | `4.838 ms` to `5.594 ms` |
| `ACTIVE_NATIVE` query median | `2.996 ms` | `3.049 ms` |
| `ACTIVE_NATIVE` query min to max | `2.053 ms` to `3.468 ms` | `2.268 ms` to `3.763 ms` |
| Isolated query speedup | `1.316x` | `1.748x` |
| `FALLBACK_JAVA` `ServerLevel.tick` median | `16.792 ms` | `19.544 ms` |
| `FALLBACK_JAVA` `ServerLevel.tick` min to max | `14.974 ms` to `27.268 ms` | `18.699 ms` to `21.208 ms` |
| `ACTIVE_NATIVE` `ServerLevel.tick` median | `12.955 ms` | `14.204 ms` |
| `ACTIVE_NATIVE` `ServerLevel.tick` min to max | `10.675 ms` to `16.760 ms` | `13.635 ms` to `17.835 ms` |
| `ServerLevel.tick` median time saved | `22.8%` across `2066` queries | `27.3%` across `2071` queries |
| `queries_executed` | `1024` | `1024` |
| `dirty_slots_flushed` | `64` | `64` |
| `sections_visited` | `4266` | `4263` |
| `simd_vectors_evaluated` | `86090` | `87468` |
| `entities_tested` | `351641` | `354551` |
| `intersections_emitted` | `48586` | `48584` |
| `error_count` | `0` | `0` |
| `checksum_matched` | `true` | `true` |

### Profiled limiter

An unreported Java 25 Flight Recorder run launched from the CLI with `-XX:StartFlightRecording=settings=profile` collected `194` `Server thread` samples inside `AnvilBenchRunner`:

1. **Java post-query slot materialization and predicate callbacks limit isolated queries.** `AnvilNative.queryAabbRaw` takes roughly `0.83 ms` to `1.09 ms` for `1,024` queries over `351,641` to `354,551` tested entity bounds. Portable baseline `x86_64` codegen lowers `@Vector(4, f64)` to paired 128-bit SSE2 `cmppd` instructions. The remaining `1.9 ms` to `2.0 ms` in `ACTIVE_NATIVE` lands in `ScopedMemoryAccess.getIntUnalignedInternal` reading `48,584` to `48,586` matched slot indices, `Entity[]` array reads, `EntityTypeTest.tryCast`, `Level` filter predicates, and `ArrayList` growth.
2. **Block collision and mob AI sensors bound full `ServerLevel.tick` latency.** Across `2,066` to `2,071` broadphase queries per tick, `ACTIVE_NATIVE` reduces median full-tick time by `3.837 ms` on Fabric and `5.340 ms` on NeoForge. The remaining `12.955 ms` to `14.204 ms` per tick spends most samples in `SingleValuePalette.valueFor`, `Long2ObjectOpenHashMap.get`, `BlockCollisions.computeNext`, and `Villager` `Brain` and `SecondaryPoiSensor` updates.

## Phase 1 and Phase 2 plan

Subsequent modules plug into `ModuleRegistry`, `AnvilMixinPlugin`, `AnvilWorldArena`, and `ParityOracle` under the same verification gates:

- **`ENTITY_SPATIAL` Phase 1b.** Add runtime `AVX2` and `NEON` dispatch inside `libanvil` and mirror block `VoxelShape` palettes for `Entity.collideBoundingBox`.
- **`ASSET_STARTUP`.** Move deduplicated `BlockState` neighbor tables and model quad data into read-only `OFFHEAP_CORE` slabs.
- **`LIGHTING_REDSTONE`.** Replace boxed `LongFIFOQueue` light queues and recursive wire updates with flat Zig ring buffers verified by chunk state SHA-256 digests.
- **`NETWORK_CODEC`.** Run pure Zig packet framing and deflate compression directly on Netty direct `ByteBuf` addresses.
- **`WORLDGEN_IO`.** Offload batch `DensityFunction` noise grids and chunk decompression into worker-owned Zig arenas.
- **`CLIENT_CULLING`.** Evaluate frustum planes and software occlusion over the `ENTITY_SPATIAL` slab before entity render submission.
