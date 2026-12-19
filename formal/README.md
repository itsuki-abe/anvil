# Anvil formal verification suite (Lean 4 + TLA+)

Anvil pairs exhaustive TLA+ concurrency and state-machine model checking with pure Lean 4.19.0 algebraic, geometric, and bit-vector proofs coupled directly to compiled Java 25 and Zig `0.16.0` (`libanvil`) code via differential JSON test vectors.

## Entrypoint

Run inside `nix develop`:

```bash
nix develop -c ./scripts/verify-formal.sh
```

`scripts/verify-formal.sh` verifies SHA-256 digests of Lean `4.19.0` and `tla2tools` `1.7.4`, checks zero `sorry`/`axiom` tokens across all ninety-nine theorems and lemmas and `formal/guard.sh` obligation retention (twenty-two self-test checks covering `.github/workflows/*.yml`, `scripts/verify-all.sh`, `scripts/verify-formal.sh`, `formal/lean/*.lean`, `formal/tla/*.tla`, `formal/tla/*.cfg`, and `FormalSpecsParityTest.java`), compiles and executes all four Lean 4 proof modules with `-DwarningAsError=true` to emit fresh JSON test vectors into `$ANVIL_FORMAL_CASES`, exhaustively model-checks all four TLA+ specifications (`160,604` distinct states) plus five negative-control mutations, and runs `dev.itsuki.anvil.FormalSpecsParityTest` against live Java and Zig FFM kernels.

## TLA+ state-machine & concurrency specifications (`formal/tla/`)

- **`MdiDrawCacheEpochs.tla` / `.cfg`**: Models `LevelRendererDrawMixin` Multi-Draw Indirect caching, `RenderSectionMixin` atomic `Snapshot` (`layerMask` + `hasMesh`) publication, `CompiledSectionMeshMixin` `AnvilCachedLayerSlice` `closeEpoch` reuse without tautological `liveAllocs` pre-filtering, `UberGpuBufferMixin` `freeAllocation`/`close` invalidation, and chunk fade-in progression (`89,028` distinct states; `NoFreedSliceRendered`, `NoTornSnapshot`, `FadeProgressMonotonicity`; negative controls `free_alloc_no_epoch_bump` and `free_alloc_no_slice_invalidate`).
- **`SectionGraphCapture.tla` / `.cfg`**: Models `AnvilSectionGraphBridge` `viewAreaGen` transitions, async `GRAPH_EXECUTOR` background snapshot completion gated on `!frustumCaptured`, `F3+U` frustum capture freeze and deferred dirty flushing, and `getNode`/`getOctree` debug Vanilla sync quiescence (`44,528` distinct states; `CapturedGraphFrozen`, `NoStaleGenerationInstalled`, `StationaryDebugQuiescence`, `UncaptureRestoresCoherence`; negative control `install_stale_viewarea_gen`).
- **`ConfigAndCacheEpochs.tla` / `.cfg`**: Models atomic config snapshot publication (`configGen`/`publishedA`/`publishedB`) and container/hopper cache epoch invalidation on mutation (`4,536` distinct states; `NoTornConfigSnapshot`, `NoStaleContainerSkipAfterMutation`; negative control `skip_cache_invalidate_on_mutate`).
- **`WorldArenaLifecycle.tla` / `.cfg`**: Models `AnvilWorldArena` capacity-doubling (`Arena.ofShared` -> `anvil_world_bind_soa` -> retire old `Arena`, plus failure rollback), `AnvilWorldBridge` nested reentrant `ownerDepth` queries with `mutationEpoch` re-verification, and arbitrary-order explicit `close()` vs GC `Cleaner` releasing `Engine.ref_count` (`22,512` distinct states; `ZigNeverPointsToClosedArena`, `NoRemovedOrOutOfBoundsEntityDelivered`, `RefCountNeverUnderflows`, `RefCountZeroWhenAllDestroyed`; negative control `skip_mutation_epoch_recheck`).

## Lean 4 proof modules & differential vector generators (`formal/lean/`)

- **`BucketCulling.lean` (`32` theorems/lemmas)**: Proves 7+1 directional terrain face bucket back-face soundness over arbitrary sub-block rational scales, exhibits an explicit front-facing counterexample for offset/non-outer-plane quads justifying bucket-0 routing, and proves conservative visible coverage and strict disjointness of `AnvilBucketDrawEmitter.emitBucketDraws` gap-merging.
- **`SpatialPacking.lean` (`17` theorems/lemmas)**: Proves `SectionPos.asLong` 64-bit signed interval bounds and `MAX_SECTION_X = 2097150` margin safety (`BitVec 64`), `AnvilCompactNeighborTable` mixed-radix lookup bijection, and 32-bit two's-complement soundness of `AnvilTrackedBoundsList.computeTileMask` across all $2^{256}$ rectangle pairs.
- **`Phase6Kernels.lean` (`10` theorems/lemmas)**: Proves incremental `LevelChunkSection` counter updates (`getListAt_le_recount`, `addProps_subProps_nonEmpty`, `recountList_updateListAt_eq`), aquifer neighborhood flat-index bounds and injectivity (`aquiferIndex_lt`, `aquiferIndex_injective`), sorted `Top4` nearest-4 insertion/fold (`insertTop4_preserves_sorted`, `foldTop4_sorted`), and `BlockPos` bit-packing round-trips (`pack_unpack_blockpos_x`, `pack_unpack_blockpos_y`, `pack_unpack_blockpos_z`).
- **`DiscreteKernels.lean` (`40` theorems/lemmas)**: Proves `div255` magic multiplication exactness (`0x80808081 >>> 39`), `Varint21` 1/2/3-byte framing round-trip bijection and zero/wide/incomplete error classification, `std140` uniform alignment and interval non-overlap after the 480-byte `AnvilIrisBuiltins` header, queue-order-independent convergence of two-phase decrease-then-increase block-light propagation to the unique lattice fixed point, 16-bucket Redstone wire network fixed-point uniqueness (`anvil_redstone_solve_wire_network`), and sky-light column occlusion monotonicity (`anvil_light_propagate_sky_batch`).
