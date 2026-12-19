------------------------ MODULE MdiDrawCacheEpochs ------------------------
\* Formal state-machine and concurrency model of Anvil's Render Thread
\* Multi-Draw Indirect (MDI) chunk draw cache (LevelRendererDrawMixin),
\* RenderSection atomic Snapshot publication (RenderSectionMixin: layerMask + hasMesh),
\* CompiledSectionMesh cached layer slices (CompiledSectionMeshMixin, AnvilCachedLayerSlice),
\* UberGpuBuffer slice lifecycle (UberGpuBufferMixin), and epoch invalidation.
EXTENDS Integers, FiniteSets

CONSTANTS
  Sections,
  MaxMeshEpoch,
  MaxGraphEpoch,
  MaxUberEpoch,
  MaxAlloc,
  FullVis

ASSUME
  /\ IsFiniteSet(Sections)
  /\ Cardinality(Sections) >= 2
  /\ MaxMeshEpoch \in Nat \ {0}
  /\ MaxGraphEpoch \in Nat \ {0}
  /\ MaxUberEpoch \in Nat \ {0}
  /\ MaxAlloc \in Nat \ {0}
  /\ FullVis \in Nat \ {0}

EmptySnap == [
  layerMask |-> 0,
  hasMesh |-> FALSE
]

NoMeshAlloc == [
  alloc |-> 0,
  uberGen |-> 0
]

NoSlice == [
  present |-> FALSE,
  alloc |-> 0,
  closeEpoch |-> 0
]

VARIABLES
  meshEpoch,
  graphEpoch,
  uberCloseEpoch,
  visibleGraphHookActive,
  visibleSections,
  camSec,
  fadeInMs,
  sortTranslucent,
  nextAlloc,
  liveAllocs,
  workerStaging,
  secSnap,
  meshAlloc,
  sliceCache,
  secOrigin,
  secVis,
  prevDrawnVis,
  indirectCacheValid,
  cachedVisibleSize,
  cachedGraphEpoch,
  cachedMeshEpoch,
  cachedUberEpoch,
  cachedCamSec,
  cachedSortTranslucent,
  cachedAnyFading,
  cachedFadeInMs,
  cachedDraws,
  lastRenderedDraws,
  justRendered

vars == <<
  meshEpoch, graphEpoch, uberCloseEpoch, visibleGraphHookActive,
  visibleSections, camSec, fadeInMs, sortTranslucent,
  nextAlloc, liveAllocs, workerStaging, secSnap, meshAlloc, sliceCache,
  secOrigin, secVis, prevDrawnVis,
  indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
  cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
  cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws, justRendered
>>

BumpMeshEpoch ==
  meshEpoch' = meshEpoch + 1

Init ==
  /\ meshEpoch = 1
  /\ graphEpoch = 1
  /\ uberCloseEpoch = 1
  /\ visibleGraphHookActive = TRUE
  /\ visibleSections = Sections
  /\ camSec = 0
  /\ fadeInMs = 1
  /\ sortTranslucent = TRUE
  /\ nextAlloc = 1
  /\ liveAllocs = {}
  /\ workerStaging = [s \in Sections |-> FALSE]
  /\ secSnap = [s \in Sections |-> EmptySnap]
  /\ meshAlloc = [s \in Sections |-> NoMeshAlloc]
  /\ sliceCache = [s \in Sections |-> NoSlice]
  /\ secOrigin = [s \in Sections |-> 0]
  /\ secVis = [s \in Sections |-> FullVis]
  /\ prevDrawnVis = [s \in Sections |-> 0]
  /\ indirectCacheValid = FALSE
  /\ cachedVisibleSize = 0
  /\ cachedGraphEpoch = 0
  /\ cachedMeshEpoch = 0
  /\ cachedUberEpoch = 0
  /\ cachedCamSec = 0
  /\ cachedSortTranslucent = FALSE
  /\ cachedAnyFading = FALSE
  /\ cachedFadeInMs = -1
  /\ cachedDraws = {}
  /\ lastRenderedDraws = {}
  /\ justRendered = FALSE

\* Worker thread finishes compiling a section mesh off-thread before upload.
WorkerCompileMesh(s) ==
  /\ ~workerStaging[s]
  /\ nextAlloc <= MaxAlloc
  /\ meshEpoch < MaxMeshEpoch
  /\ workerStaging' = [workerStaging EXCEPT ![s] = TRUE]
  /\ UNCHANGED <<
       meshEpoch, graphEpoch, uberCloseEpoch, visibleGraphHookActive,
       visibleSections, camSec, fadeInMs, sortTranslucent,
       nextAlloc, liveAllocs, secSnap, meshAlloc, sliceCache,
       secOrigin, secVis, prevDrawnVis,
       indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
       cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
       cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws, justRendered
     >>

\* Upload compiled mesh into UberGpuBuffer, atomically swap RenderSection.Snapshot
\* (layerMask + compiledMesh), attach fresh empty AnvilCachedLayerSlice[] on the new
\* CompiledSectionMesh, retire any prior UberGpuBuffer allocation, and bump meshEpoch.
PublishSectionMesh(s) ==
  /\ workerStaging[s]
  /\ nextAlloc <= MaxAlloc
  /\ meshEpoch < MaxMeshEpoch
  /\ LET oldPair == <<meshAlloc[s].alloc, meshAlloc[s].uberGen>>
         newPair == <<nextAlloc, uberCloseEpoch>>
         nextSnap == [
           layerMask |-> 1,
           hasMesh |-> TRUE
         ]
         nextAllocRec == [
           alloc |-> nextAlloc,
           uberGen |-> uberCloseEpoch
         ]
         initVis == IF fadeInMs = 0 THEN FullVis ELSE 0
     IN /\ liveAllocs' = (liveAllocs \ {oldPair}) \cup {newPair}
        /\ nextAlloc' = nextAlloc + 1
        /\ workerStaging' = [workerStaging EXCEPT ![s] = FALSE]
        /\ secSnap' = [secSnap EXCEPT ![s] = nextSnap]
        /\ meshAlloc' = [meshAlloc EXCEPT ![s] = nextAllocRec]
        /\ sliceCache' = [sliceCache EXCEPT ![s] = NoSlice]
        /\ secVis' = [secVis EXCEPT ![s] = initVis]
        /\ prevDrawnVis' = [prevDrawnVis EXCEPT ![s] = 0]
        /\ BumpMeshEpoch
        /\ justRendered' = FALSE
        /\ UNCHANGED <<
             graphEpoch, uberCloseEpoch, visibleGraphHookActive,
             visibleSections, camSec, fadeInMs, sortTranslucent, secOrigin,
             indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
             cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
             cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws
           >>

\* UberGpuBuffer.freeAllocation on translucent resort or eviction invalidates
\* CompiledSectionMeshMixin.anvil$layerSlices and bumps meshEpoch.
UberFreeAllocation(s) ==
  /\ secSnap[s].hasMesh
  /\ <<meshAlloc[s].alloc, meshAlloc[s].uberGen>> \in liveAllocs
  /\ meshEpoch < MaxMeshEpoch
  /\ liveAllocs' = liveAllocs \ {<<meshAlloc[s].alloc, meshAlloc[s].uberGen>>}
  /\ sliceCache' = [sliceCache EXCEPT ![s] = NoSlice]
  /\ BumpMeshEpoch
  /\ justRendered' = FALSE
  /\ UNCHANGED <<
       graphEpoch, uberCloseEpoch, visibleGraphHookActive,
       visibleSections, camSec, fadeInMs, sortTranslucent,
       nextAlloc, workerStaging, secSnap, meshAlloc, secOrigin, secVis, prevDrawnVis,
       indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
       cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
       cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws
     >>

\* RenderSection.reset clears Snapshot to EMPTY and bumps meshEpoch.
ResetSection(s) ==
  /\ secSnap[s].hasMesh
  /\ meshEpoch < MaxMeshEpoch
  /\ liveAllocs' = liveAllocs \ {<<meshAlloc[s].alloc, meshAlloc[s].uberGen>>}
  /\ secSnap' = [secSnap EXCEPT ![s] = EmptySnap]
  /\ meshAlloc' = [meshAlloc EXCEPT ![s] = NoMeshAlloc]
  /\ sliceCache' = [sliceCache EXCEPT ![s] = NoSlice]
  /\ prevDrawnVis' = [prevDrawnVis EXCEPT ![s] = 0]
  /\ BumpMeshEpoch
  /\ justRendered' = FALSE
  /\ UNCHANGED <<
       graphEpoch, uberCloseEpoch, visibleGraphHookActive,
       visibleSections, camSec, fadeInMs, sortTranslucent,
       nextAlloc, workerStaging, secOrigin, secVis,
       indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
       cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
       cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws
     >>

\* RenderSection.setSectionNode repositions section originPos and bumps meshEpoch.
RepositionSectionNode(s) ==
  /\ secOrigin[s] = 0
  /\ meshEpoch < MaxMeshEpoch
  /\ liveAllocs' = liveAllocs \ {<<meshAlloc[s].alloc, meshAlloc[s].uberGen>>}
  /\ secOrigin' = [secOrigin EXCEPT ![s] = 1]
  /\ secSnap' = [secSnap EXCEPT ![s] = EmptySnap]
  /\ meshAlloc' = [meshAlloc EXCEPT ![s] = NoMeshAlloc]
  /\ sliceCache' = [sliceCache EXCEPT ![s] = NoSlice]
  /\ prevDrawnVis' = [prevDrawnVis EXCEPT ![s] = 0]
  /\ BumpMeshEpoch
  /\ justRendered' = FALSE
  /\ UNCHANGED <<
       graphEpoch, uberCloseEpoch, visibleGraphHookActive,
       visibleSections, camSec, fadeInMs, sortTranslucent,
       nextAlloc, workerStaging, secVis,
       indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
       cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
       cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws
     >>

\* UberGpuBuffer.close closes current GPU backing buffer and bumps uberCloseEpoch
\* without touching CompiledSectionMesh slices directly (closeEpoch mismatch invalidates them).
UberCloseBuffer ==
  /\ uberCloseEpoch < MaxUberEpoch
  /\ uberCloseEpoch' = uberCloseEpoch + 1
  /\ liveAllocs' = {}
  /\ justRendered' = FALSE
  /\ UNCHANGED <<
       meshEpoch, graphEpoch, visibleGraphHookActive,
       visibleSections, camSec, fadeInMs, sortTranslucent,
       nextAlloc, workerStaging, secSnap, meshAlloc, sliceCache,
       secOrigin, secVis, prevDrawnVis,
       indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
       cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
       cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws
     >>

\* SectionOcclusionGraph.addSectionsInFrustum updates visibleSections and bumps visibleGraphEpoch.
UpdateVisibleGraph(newVis) ==
  /\ newVis /= visibleSections
  /\ graphEpoch < MaxGraphEpoch
  /\ visibleSections' = newVis
  /\ visibleGraphHookActive' = TRUE
  /\ graphEpoch' = graphEpoch + 1
  /\ justRendered' = FALSE
  /\ UNCHANGED <<
       meshEpoch, uberCloseEpoch, camSec, fadeInMs, sortTranslucent,
       nextAlloc, liveAllocs, workerStaging, secSnap, meshAlloc, sliceCache,
       secOrigin, secVis, prevDrawnVis,
       indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
       cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
       cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws
     >>

\* Camera crosses a 16-block section boundary (changing directional bucket visMask).
MoveCameraSection ==
  /\ camSec = 0
  /\ camSec' = 1
  /\ justRendered' = FALSE
  /\ UNCHANGED <<
       meshEpoch, graphEpoch, uberCloseEpoch, visibleGraphHookActive,
       visibleSections, fadeInMs, sortTranslucent,
       nextAlloc, liveAllocs, workerStaging, secSnap, meshAlloc, sliceCache,
       secOrigin, secVis, prevDrawnVis,
       indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
       cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
       cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws
     >>

\* Chunk fade-in clock advances opacity toward 1.0 (FullVis) without bumping mesh/graph epochs.
AdvanceFadeProgress(s) ==
  /\ fadeInMs > 0
  /\ secSnap[s].hasMesh
  /\ secVis[s] < FullVis
  /\ secVis' = [secVis EXCEPT ![s] = @ + 1]
  /\ justRendered' = FALSE
  /\ UNCHANGED <<
       meshEpoch, graphEpoch, uberCloseEpoch, visibleGraphHookActive,
       visibleSections, camSec, fadeInMs, sortTranslucent,
       nextAlloc, liveAllocs, workerStaging, secSnap, meshAlloc, sliceCache,
       secOrigin, prevDrawnVis,
       indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
       cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
       cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws
     >>

\* Toggle chunkSectionFadeInTime option between 0ms and >0ms.
DisableFadeOption ==
  /\ fadeInMs = 1
  /\ fadeInMs' = 0
  /\ prevDrawnVis' = [s \in Sections |-> 0]
  /\ justRendered' = FALSE
  /\ UNCHANGED <<
       meshEpoch, graphEpoch, uberCloseEpoch, visibleGraphHookActive,
       visibleSections, camSec, sortTranslucent,
       nextAlloc, liveAllocs, workerStaging, secSnap, meshAlloc, sliceCache,
       secOrigin, secVis,
       indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
       cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
       cachedAnyFading, cachedFadeInMs, cachedDraws, lastRenderedDraws
     >>

CacheHitPredicate ==
  /\ indirectCacheValid
  /\ visibleGraphHookActive
  /\ Cardinality(visibleSections) = cachedVisibleSize
  /\ graphEpoch = cachedGraphEpoch
  /\ meshEpoch = cachedMeshEpoch
  /\ uberCloseEpoch = cachedUberEpoch
  /\ camSec = cachedCamSec
  /\ sortTranslucent = cachedSortTranslucent
  /\ fadeInMs = cachedFadeInMs
  /\ (fadeInMs = 0 \/ ~cachedAnyFading)

\* AnvilCachedLayerSlice.buildSectionSnapshot fast path reuses cached slice directly
\* when present and closeEpoch == uberCloseEpoch, WITHOUT re-querying liveAllocs.
HasReusableSlice(s) ==
  /\ secSnap[s].layerMask > 0
  /\ secSnap[s].hasMesh
  /\ sliceCache[s].present
  /\ sliceCache[s].closeEpoch = uberCloseEpoch

CanPopulateSlice(s) ==
  /\ secSnap[s].layerMask > 0
  /\ secSnap[s].hasMesh
  /\ ~HasReusableSlice(s)
  /\ <<meshAlloc[s].alloc, meshAlloc[s].uberGen>> \in liveAllocs
  /\ meshAlloc[s].uberGen = uberCloseEpoch

LiveRenderableSections ==
  {s \in visibleSections : HasReusableSlice(s) \/ CanPopulateSlice(s)}

ResolvedSliceAlloc(s) ==
  IF HasReusableSlice(s) THEN sliceCache[s].alloc ELSE meshAlloc[s].alloc

ResolvedSliceEpoch(s) ==
  IF HasReusableSlice(s) THEN sliceCache[s].closeEpoch ELSE uberCloseEpoch

NextSliceEntry(s) ==
  IF s \in visibleSections
  THEN IF HasReusableSlice(s)
       THEN sliceCache[s]
       ELSE IF CanPopulateSlice(s)
            THEN [present |-> TRUE, alloc |-> meshAlloc[s].alloc, closeEpoch |-> uberCloseEpoch]
            ELSE NoSlice
  ELSE sliceCache[s]

EffectiveVis(s) ==
  IF fadeInMs = 0 THEN FullVis ELSE secVis[s]

RebuiltDraws ==
  {[
     sec |-> s,
     alloc |-> ResolvedSliceAlloc(s),
     uberGen |-> ResolvedSliceEpoch(s),
     originPos |-> secOrigin[s],
     drawnVis |-> EffectiveVis(s)
   ] : s \in LiveRenderableSections}

\* Render Thread LevelRendererDrawMixin.anvil$prepareChunkRendersIndirect.
PrepareChunkRendersIndirect ==
  IF CacheHitPredicate
  THEN /\ lastRenderedDraws' = cachedDraws
       /\ prevDrawnVis' = [s \in Sections |->
            IF \E d \in cachedDraws : d.sec = s
            THEN (CHOOSE d \in cachedDraws : d.sec = s).drawnVis
            ELSE prevDrawnVis[s]]
       /\ justRendered' = TRUE
       /\ UNCHANGED <<
            meshEpoch, graphEpoch, uberCloseEpoch, visibleGraphHookActive,
            visibleSections, camSec, fadeInMs, sortTranslucent,
            nextAlloc, liveAllocs, workerStaging, secSnap, meshAlloc, sliceCache,
            secOrigin, secVis,
            indirectCacheValid, cachedVisibleSize, cachedGraphEpoch,
            cachedMeshEpoch, cachedUberEpoch, cachedCamSec, cachedSortTranslucent,
            cachedAnyFading, cachedFadeInMs, cachedDraws
          >>
  ELSE LET draws == RebuiltDraws
           anyFading == (fadeInMs > 0 /\ \E s \in LiveRenderableSections : secVis[s] < FullVis)
       IN /\ sliceCache' = [s \in Sections |-> NextSliceEntry(s)]
          /\ cachedDraws' = draws
          /\ lastRenderedDraws' = draws
          /\ cachedVisibleSize' = Cardinality(visibleSections)
          /\ cachedGraphEpoch' = graphEpoch
          /\ cachedMeshEpoch' = meshEpoch
          /\ cachedUberEpoch' = uberCloseEpoch
          /\ cachedCamSec' = camSec
          /\ cachedSortTranslucent' = sortTranslucent
          /\ cachedAnyFading' = anyFading
          /\ cachedFadeInMs' = fadeInMs
          /\ indirectCacheValid' = TRUE
          /\ prevDrawnVis' = [s \in Sections |->
               IF s \in LiveRenderableSections THEN EffectiveVis(s) ELSE prevDrawnVis[s]]
          /\ justRendered' = TRUE
          /\ UNCHANGED <<
               meshEpoch, graphEpoch, uberCloseEpoch, visibleGraphHookActive,
               visibleSections, camSec, fadeInMs, sortTranslucent,
               nextAlloc, liveAllocs, workerStaging, secSnap, meshAlloc, secOrigin, secVis
             >>

Next ==
  \/ \E s \in Sections : WorkerCompileMesh(s)
  \/ \E s \in Sections : PublishSectionMesh(s)
  \/ \E s \in Sections : UberFreeAllocation(s)
  \/ \E s \in Sections : ResetSection(s)
  \/ \E s \in Sections : RepositionSectionNode(s)
  \/ UberCloseBuffer
  \/ \E vis \in {Sections, {CHOOSE x \in Sections : TRUE}} : UpdateVisibleGraph(vis)
  \/ MoveCameraSection
  \/ \E s \in Sections : AdvanceFadeProgress(s)
  \/ DisableFadeOption
  \/ PrepareChunkRendersIndirect

Spec == Init /\ [][Next]_vars

TypeOK ==
  /\ meshEpoch \in 1..MaxMeshEpoch
  /\ graphEpoch \in 1..MaxGraphEpoch
  /\ uberCloseEpoch \in 1..MaxUberEpoch
  /\ visibleGraphHookActive \in BOOLEAN
  /\ visibleSections \subseteq Sections
  /\ camSec \in {0, 1}
  /\ fadeInMs \in {0, 1}
  /\ sortTranslucent \in BOOLEAN
  /\ nextAlloc \in 1..(MaxAlloc + 1)
  /\ liveAllocs \subseteq ((1..MaxAlloc) \X (1..MaxUberEpoch))
  /\ indirectCacheValid \in BOOLEAN
  /\ justRendered \in BOOLEAN

\* Every draw group emitted or replayed from the MDI indirect draw cache points to a
\* currently live UberGpuBuffer allocation matching the visible section's active mesh.
NoFreedSliceRendered ==
  justRendered =>
    \A d \in lastRenderedDraws :
      /\ <<d.alloc, d.uberGen>> \in liveAllocs
      /\ d.uberGen = uberCloseEpoch
      /\ d.sec \in visibleSections
      /\ secSnap[d.sec].hasMesh
      /\ meshAlloc[d.sec].alloc = d.alloc
      /\ meshAlloc[d.sec].uberGen = d.uberGen

\* RenderSection.Snapshot (layerMask + hasMesh) swaps atomically and emitted draws
\* always carry the RenderSection's live secOrigin.
NoTornSnapshot ==
  /\ \A s \in Sections :
       (secSnap[s].layerMask > 0 <=> (secSnap[s].hasMesh /\ meshAlloc[s].alloc > 0))
  /\ (justRendered =>
       \A d \in lastRenderedDraws :
         /\ secSnap[d.sec].layerMask > 0
         /\ d.originPos = secOrigin[d.sec])

\* While any visible section is mid-fade (visibility < 1.0), cachedAnyFading stays TRUE and
\* the MDI cache never freezes stale fade opacity or regresses fade progress.
FadeProgressMonotonicity ==
  /\ (indirectCacheValid /\ cachedFadeInMs > 0 /\ (\E d \in cachedDraws : d.drawnVis < FullVis))
       => cachedAnyFading
  /\ (justRendered =>
       \A d \in lastRenderedDraws :
         /\ d.drawnVis = EffectiveVis(d.sec)
         /\ d.drawnVis >= prevDrawnVis[d.sec])

=============================================================================
