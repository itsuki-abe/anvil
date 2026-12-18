# Anvil formal verification suite (Lean 4 + TLA+)

Anvil pairs exhaustive TLA+ concurrency and state-machine model checking with pure Lean 4.19.0 algebraic, geometric, and bit-vector proofs coupled directly to compiled Java 25 and Zig `0.16.0` (`libanvil`) code via differential JSON test vectors.

## Entrypoint

Run inside `nix develop`:

```bash
nix develop -c ./scripts/verify-formal.sh
```

`scripts/verify-formal.sh` verifies SHA-256 digests of Lean `4.19.0` and `tla2tools` `1.7.4`, checks zero `sorry`/`axiom` tokens and `formal/guard.sh` obligation retention, compiles and executes all three Lean 4 proof modules with `-DwarningAsError=true` to emit fresh JSON test vectors into `$ANVIL_FORMAL_CASES`, exhaustively model-checks all three TLA+ specifications plus a negative-control mutation, and runs `dev.itsuki.anvil.FormalSpecsParityTest` against live Java and Zig FFM kernels.

## TLA+ state-machine & concurrency specifications (`formal/tla/`)

- **`MdiDrawCacheEpochs.tla` / `.cfg`**: Models `LevelRendererDrawMixin` Multi-Draw Indirect caching, `RenderSectionMixin` atomic `Snapshot` publication, `UberGpuBufferMixin` `freeAllocation`/`close` epoch invalidation, and chunk fade-in progression (`NoFreedSliceRendered`, `NoTornSnapshot`, `FadeProgressMonotonicity`).
- **`SectionGraphCapture.tla` / `.cfg`**: Models `AnvilSectionGraphBridge` `viewAreaGen` transitions, async `GRAPH_EXECUTOR` background snapshot completion, `F3+U` frustum capture freeze and deferred dirty flushing, and `getNode`/`getOctree` debug Vanilla sync quiescence (`CapturedGraphFrozen`, `NoStaleGenerationInstalled`, `StationaryDebugQuiescence`, `UncaptureRestoresCoherence`).
- **`WorldArenaLifecycle.tla` / `.cfg`**: Models `AnvilWorldArena` capacity-doubling (`Arena.ofShared` -> `anvil_world_bind_soa` -> retire old `Arena`, plus failure rollback), `AnvilWorldBridge` nested reentrant `ownerDepth` queries with `mutationEpoch` re-verification, and arbitrary-order explicit `close()` vs GC `Cleaner` releasing `Engine.ref_count` (`ZigNeverPointsToClosedArena`, `NoRemovedOrOutOfBoundsEntityDelivered`, `RefCountNeverUnderflows`, `RefCountZeroWhenAllDestroyed`).

## Lean 4 proof modules & differential vector generators (`formal/lean/`)

- **`BucketCulling.lean`**: Proves 7+1 directional terrain face bucket back-face soundness over arbitrary sub-block rational scales, exhibits an explicit front-facing counterexample for offset/non-outer-plane quads justifying bucket-0 routing, and proves conservative visible coverage and strict disjointness of `anvil$emitBucketDraws` gap-merging.
- **`SpatialPacking.lean`**: Proves `SectionPos.asLong` 64-bit signed interval bounds and `MAX_SECTION_X = 2097150` margin safety (`BitVec 64`), `AnvilCompactNeighborTable` mixed-radix lookup bijection, and 32-bit two's-complement soundness of `AnvilTrackedBoundsList.computeTileMask` across all $2^{256}$ rectangle pairs.
- **`DiscreteKernels.lean`**: Proves `div255` magic multiplication exactness (`0x80808081 >>> 39`), `Varint21` 1/2/3-byte framing round-trip bijection and zero/wide/incomplete error classification, `std140` uniform alignment and interval non-overlap after the 480-byte `AnvilIrisBuiltins` header, and queue-order-independent convergence of two-phase decrease-then-increase block-light propagation to the unique lattice fixed point.
