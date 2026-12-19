------------------------ MODULE SectionGraphCapture ------------------------
\* Formal state-machine and concurrency model of AnvilSectionGraphBridge,
\* SectionOcclusionGraphMixin, and CameraFrustumCaptureMixin:
\*   - ViewArea generation binding (viewAreaGen) & native graph cache
\*   - Async GRAPH_EXECUTOR background snapshot worker (inFlightGen, pendingSnapshot)
\*   - F3+U frustum capture freeze (enterFrustumCapture, deferredDirtyWhileCaptured,
\*     exitFrustumCapture)
\*   - Debug getNode / getOctree Vanilla graph sync quiescence
EXTENDS Integers

CONSTANTS
  MaxViewAreaGen,
  MaxWorldVer

ASSUME
  /\ MaxViewAreaGen \in Nat \ {0}
  /\ MaxWorldVer \in Nat \ {0}

NoPending == [present |-> FALSE, gen |-> 0, worldVer |-> 0]

VARIABLES
  viewAreaGen,
  worldVer,
  camBlock,
  smartCull,
  managingNativeGraph,
  graphDirty,
  graphCacheValid,
  visibleCacheValid,
  installedGen,
  installedWorldVer,
  activeVisibleVer,
  bgInFlight,
  inFlightGen,
  inFlightWorldVer,
  pendingSnapshot,
  frustumCaptured,
  capturedVisibleVer,
  deferredDirtyWhileCaptured,
  hadMutationDuringCapture,
  vanillaGraphNeedsSync,
  hasLastVanillaSync,
  lastSyncedCamBlock,
  lastSyncedSmartCull,
  debugSyncsSinceChange,
  propagationDirty,
  needsFullUpdate,
  needsFrustumUpdate

vars == <<
  viewAreaGen, worldVer, camBlock, smartCull,
  managingNativeGraph, graphDirty, graphCacheValid, visibleCacheValid,
  installedGen, installedWorldVer, activeVisibleVer,
  bgInFlight, inFlightGen, inFlightWorldVer, pendingSnapshot,
  frustumCaptured, capturedVisibleVer, deferredDirtyWhileCaptured,
  hadMutationDuringCapture, vanillaGraphNeedsSync, hasLastVanillaSync,
  lastSyncedCamBlock, lastSyncedSmartCull, debugSyncsSinceChange,
  propagationDirty, needsFullUpdate, needsFrustumUpdate
>>

Init ==
  /\ viewAreaGen = 1
  /\ worldVer = 0
  /\ camBlock = 0
  /\ smartCull = TRUE
  /\ managingNativeGraph = FALSE
  /\ graphDirty = TRUE
  /\ graphCacheValid = FALSE
  /\ visibleCacheValid = FALSE
  /\ installedGen = 0
  /\ installedWorldVer = 0
  /\ activeVisibleVer = 0
  /\ bgInFlight = FALSE
  /\ inFlightGen = 0
  /\ inFlightWorldVer = 0
  /\ pendingSnapshot = NoPending
  /\ frustumCaptured = FALSE
  /\ capturedVisibleVer = 0
  /\ deferredDirtyWhileCaptured = FALSE
  /\ hadMutationDuringCapture = FALSE
  /\ vanillaGraphNeedsSync = TRUE
  /\ hasLastVanillaSync = FALSE
  /\ lastSyncedCamBlock = 0
  /\ lastSyncedSmartCull = TRUE
  /\ debugSyncsSinceChange = 0
  /\ propagationDirty = FALSE
  /\ needsFullUpdate = TRUE
  /\ needsFrustumUpdate = TRUE

\* SectionOcclusionGraph.waitAndReset -> bindViewArea increments viewAreaGen,
\* drops pendingSnapshot, exits capture, and marks Vanilla sync needed.
BindNewViewArea ==
  /\ viewAreaGen < MaxViewAreaGen
  /\ viewAreaGen' = viewAreaGen + 1
  /\ managingNativeGraph' = FALSE
  /\ graphDirty' = TRUE
  /\ graphCacheValid' = FALSE
  /\ visibleCacheValid' = FALSE
  /\ installedGen' = 0
  /\ pendingSnapshot' = NoPending
  /\ frustumCaptured' = FALSE
  /\ deferredDirtyWhileCaptured' = FALSE
  /\ hadMutationDuringCapture' = FALSE
  /\ vanillaGraphNeedsSync' = TRUE
  /\ hasLastVanillaSync' = FALSE
  /\ debugSyncsSinceChange' = 0
  /\ propagationDirty' = FALSE
  /\ needsFullUpdate' = TRUE
  /\ needsFrustumUpdate' = TRUE
  /\ UNCHANGED <<
       worldVer, camBlock, smartCull, installedWorldVer, activeVisibleVer,
       bgInFlight, inFlightGen, inFlightWorldVer, capturedVisibleVer,
       lastSyncedCamBlock, lastSyncedSmartCull
     >>

\* Chunk load/unload or schedulePropagationFrom arrives.
\* During frustum capture, deferredDirtyWhileCaptured records the mutation
\* without mutating the captured visible graph!
ChunkOrPropagationArrival ==
  /\ worldVer < MaxWorldVer
  /\ worldVer' = worldVer + 1
  /\ propagationDirty' = TRUE
  /\ graphDirty' = TRUE
  /\ visibleCacheValid' = FALSE
  /\ IF frustumCaptured
     THEN /\ deferredDirtyWhileCaptured' = TRUE
          /\ hadMutationDuringCapture' = TRUE
          /\ UNCHANGED <<vanillaGraphNeedsSync, hasLastVanillaSync, debugSyncsSinceChange, needsFrustumUpdate>>
     ELSE /\ vanillaGraphNeedsSync' = TRUE
          /\ hasLastVanillaSync' = FALSE
          /\ debugSyncsSinceChange' = 0
          /\ needsFrustumUpdate' = TRUE
          /\ UNCHANGED <<deferredDirtyWhileCaptured, hadMutationDuringCapture>>
  /\ UNCHANGED <<
       viewAreaGen, camBlock, smartCull, managingNativeGraph, graphCacheValid,
       installedGen, installedWorldVer, activeVisibleVer,
       bgInFlight, inFlightGen, inFlightWorldVer, pendingSnapshot,
       frustumCaptured, capturedVisibleVer,
       lastSyncedCamBlock, lastSyncedSmartCull, needsFullUpdate
     >>

\* Camera block move or smartCull toggle.
CameraOrSmartCullChange(newCam, newCull) ==
  /\ (newCam /= camBlock \/ newCull /= smartCull)
  /\ camBlock' = newCam
  /\ smartCull' = newCull
  /\ IF frustumCaptured
     THEN /\ deferredDirtyWhileCaptured' = TRUE
          /\ hadMutationDuringCapture' = TRUE
          /\ UNCHANGED <<
               graphDirty, visibleCacheValid, vanillaGraphNeedsSync,
               debugSyncsSinceChange, needsFrustumUpdate
             >>
     ELSE /\ graphDirty' = TRUE
          /\ visibleCacheValid' = FALSE
          /\ IF ~hasLastVanillaSync \/ lastSyncedCamBlock /= newCam \/ lastSyncedSmartCull /= newCull
             THEN /\ vanillaGraphNeedsSync' = TRUE
                  /\ debugSyncsSinceChange' = 0
             ELSE UNCHANGED <<vanillaGraphNeedsSync, debugSyncsSinceChange>>
          /\ needsFrustumUpdate' = TRUE
          /\ UNCHANGED <<deferredDirtyWhileCaptured, hadMutationDuringCapture>>
  /\ UNCHANGED <<
       viewAreaGen, worldVer, managingNativeGraph, graphCacheValid,
       installedGen, installedWorldVer, activeVisibleVer,
       bgInFlight, inFlightGen, inFlightWorldVer, pendingSnapshot,
       frustumCaptured, capturedVisibleVer, hasLastVanillaSync,
       lastSyncedCamBlock, lastSyncedSmartCull, propagationDirty, needsFullUpdate
     >>

\* Async GRAPH_EXECUTOR worker starts background section-graph traversal.
DispatchAsyncGraphWorker ==
  /\ ~frustumCaptured
  /\ graphCacheValid
  /\ ~graphDirty
  /\ ~bgInFlight
  /\ bgInFlight' = TRUE
  /\ inFlightGen' = viewAreaGen
  /\ inFlightWorldVer' = worldVer
  /\ graphDirty' = FALSE
  /\ UNCHANGED <<
       viewAreaGen, worldVer, camBlock, smartCull,
       managingNativeGraph, graphCacheValid, visibleCacheValid,
       installedGen, installedWorldVer, activeVisibleVer, pendingSnapshot,
       frustumCaptured, capturedVisibleVer, deferredDirtyWhileCaptured,
       hadMutationDuringCapture, vanillaGraphNeedsSync, hasLastVanillaSync,
       lastSyncedCamBlock, lastSyncedSmartCull, debugSyncsSinceChange,
       propagationDirty, needsFullUpdate, needsFrustumUpdate
     >>

\* Async GRAPH_EXECUTOR worker completes and publishes pendingSnapshot.
\* Note: worker may complete even after frustum capture was entered or ViewArea changed!
CompleteAsyncGraphWorker ==
  /\ bgInFlight
  /\ bgInFlight' = FALSE
  /\ pendingSnapshot' = [
       present |-> TRUE,
       gen |-> inFlightGen,
       worldVer |-> inFlightWorldVer
     ]
  /\ IF ~frustumCaptured
     THEN needsFrustumUpdate' = TRUE
     ELSE UNCHANGED needsFrustumUpdate
  /\ UNCHANGED <<
       viewAreaGen, worldVer, camBlock, smartCull,
       managingNativeGraph, graphDirty, graphCacheValid, visibleCacheValid,
       installedGen, installedWorldVer, activeVisibleVer,
       inFlightGen, inFlightWorldVer,
       frustumCaptured, capturedVisibleVer, deferredDirtyWhileCaptured,
       hadMutationDuringCapture, vanillaGraphNeedsSync, hasLastVanillaSync,
       lastSyncedCamBlock, lastSyncedSmartCull, debugSyncsSinceChange,
       propagationDirty, needsFullUpdate
     >>

\* Native traversal in tryTraverseAndPopulate (when frustum is NOT captured):
\* installs matching-generation pendingSnapshot (dropping stale viewAreaGen!)
\* or performs synchronous graph rebuild when dirty.
TraverseAndPopulateNative ==
  /\ ~frustumCaptured
  /\ LET snapMatches == pendingSnapshot.present /\ pendingSnapshot.gen = viewAreaGen
         needSync == graphDirty \/ (~graphCacheValid /\ ~snapMatches)
         nextGen == viewAreaGen
         nextVer == IF needSync
                    THEN worldVer
                    ELSE IF snapMatches
                         THEN pendingSnapshot.worldVer
                         ELSE installedWorldVer
         needVanillaNote == ~hasLastVanillaSync
                            \/ lastSyncedCamBlock /= camBlock
                            \/ lastSyncedSmartCull /= smartCull
     IN /\ pendingSnapshot' = NoPending
        /\ installedGen' = nextGen
        /\ installedWorldVer' = nextVer
        /\ activeVisibleVer' = nextVer
        /\ managingNativeGraph' = TRUE
        /\ graphCacheValid' = TRUE
        /\ visibleCacheValid' = TRUE
        /\ graphDirty' = FALSE
        /\ propagationDirty' = FALSE
        /\ needsFullUpdate' = FALSE
        /\ needsFrustumUpdate' = FALSE
        /\ hadMutationDuringCapture' = FALSE
        /\ IF needVanillaNote
           THEN /\ vanillaGraphNeedsSync' = TRUE
                /\ debugSyncsSinceChange' = 0
           ELSE UNCHANGED <<vanillaGraphNeedsSync, debugSyncsSinceChange>>
        /\ UNCHANGED <<
             viewAreaGen, worldVer, camBlock, smartCull,
             bgInFlight, inFlightGen, inFlightWorldVer,
             frustumCaptured, capturedVisibleVer, deferredDirtyWhileCaptured,
             hasLastVanillaSync, lastSyncedCamBlock, lastSyncedSmartCull
           >>

\* F3+U Camera.captureFrustum -> anvil$onFrustumCaptureActivated:
\* Materializes Vanilla graph baseline if needed and freezes capturedVisibleVer.
EnterFrustumCapture ==
  /\ ~frustumCaptured
  /\ frustumCaptured' = TRUE
  /\ capturedVisibleVer' = activeVisibleVer
  /\ deferredDirtyWhileCaptured' = (needsFullUpdate \/ graphDirty \/ propagationDirty)
  /\ hadMutationDuringCapture' = (needsFullUpdate \/ graphDirty \/ propagationDirty)
  /\ IF vanillaGraphNeedsSync
     THEN /\ vanillaGraphNeedsSync' = FALSE
          /\ hasLastVanillaSync' = TRUE
          /\ lastSyncedCamBlock' = camBlock
          /\ lastSyncedSmartCull' = smartCull
          /\ debugSyncsSinceChange' = 1
     ELSE UNCHANGED <<
            vanillaGraphNeedsSync, hasLastVanillaSync,
            lastSyncedCamBlock, lastSyncedSmartCull, debugSyncsSinceChange
          >>
  /\ UNCHANGED <<
       viewAreaGen, worldVer, camBlock, smartCull,
       managingNativeGraph, graphDirty, graphCacheValid, visibleCacheValid,
       installedGen, installedWorldVer, activeVisibleVer,
       bgInFlight, inFlightGen, inFlightWorldVer, pendingSnapshot,
       propagationDirty, needsFullUpdate, needsFrustumUpdate
     >>

\* Frame update while frustumCaptured = TRUE keeps captured graph frozen.
RenderCapturedFrame ==
  /\ frustumCaptured
  /\ activeVisibleVer' = capturedVisibleVer
  /\ UNCHANGED <<
       viewAreaGen, worldVer, camBlock, smartCull,
       managingNativeGraph, graphDirty, graphCacheValid, visibleCacheValid,
       installedGen, installedWorldVer,
       bgInFlight, inFlightGen, inFlightWorldVer, pendingSnapshot,
       frustumCaptured, capturedVisibleVer, deferredDirtyWhileCaptured,
       hadMutationDuringCapture, vanillaGraphNeedsSync, hasLastVanillaSync,
       lastSyncedCamBlock, lastSyncedSmartCull, debugSyncsSinceChange,
       propagationDirty, needsFullUpdate, needsFrustumUpdate
     >>

\* Camera.killFrustum -> anvil$onFrustumCaptureCleared:
\* Flushes deferredDirtyWhileCaptured and marks needsFrustumUpdate = TRUE.
ExitFrustumCapture ==
  /\ frustumCaptured
  /\ frustumCaptured' = FALSE
  /\ needsFrustumUpdate' = TRUE
  /\ IF deferredDirtyWhileCaptured
     THEN /\ deferredDirtyWhileCaptured' = FALSE
          /\ propagationDirty' = TRUE
          /\ hasLastVanillaSync' = FALSE
          /\ vanillaGraphNeedsSync' = TRUE
          /\ debugSyncsSinceChange' = 0
          /\ graphDirty' = TRUE
          /\ visibleCacheValid' = FALSE
          /\ needsFullUpdate' = TRUE
     ELSE /\ deferredDirtyWhileCaptured' = FALSE
          /\ IF ~hasLastVanillaSync \/ lastSyncedCamBlock /= camBlock \/ lastSyncedSmartCull /= smartCull
             THEN /\ vanillaGraphNeedsSync' = TRUE
                  /\ debugSyncsSinceChange' = 0
             ELSE UNCHANGED <<vanillaGraphNeedsSync, debugSyncsSinceChange>>
          /\ UNCHANGED <<
               propagationDirty, hasLastVanillaSync, graphDirty,
               visibleCacheValid, needsFullUpdate
             >>
  /\ UNCHANGED <<
       viewAreaGen, worldVer, camBlock, smartCull,
       managingNativeGraph, graphCacheValid,
       installedGen, installedWorldVer, activeVisibleVer,
       bgInFlight, inFlightGen, inFlightWorldVer, pendingSnapshot,
       capturedVisibleVer, hadMutationDuringCapture,
       lastSyncedCamBlock, lastSyncedSmartCull
     >>

\* Debug F3 getNode / getOctree read -> anvil$syncVanillaGraphForDebug:
\* Syncs Vanilla graph at most once when vanillaGraphNeedsSync = TRUE,
\* preserving needsFullUpdate and needsFrustumUpdate when managingNativeGraph.
DebugReadGetNodeOrOctree ==
  IF vanillaGraphNeedsSync
  THEN /\ vanillaGraphNeedsSync' = FALSE
       /\ hasLastVanillaSync' = TRUE
       /\ lastSyncedCamBlock' = camBlock
       /\ lastSyncedSmartCull' = smartCull
       /\ debugSyncsSinceChange' = debugSyncsSinceChange + 1
       /\ UNCHANGED <<
            viewAreaGen, worldVer, camBlock, smartCull,
            managingNativeGraph, graphDirty, graphCacheValid, visibleCacheValid,
            installedGen, installedWorldVer, activeVisibleVer,
            bgInFlight, inFlightGen, inFlightWorldVer, pendingSnapshot,
            frustumCaptured, capturedVisibleVer, deferredDirtyWhileCaptured,
            hadMutationDuringCapture, propagationDirty,
            needsFullUpdate, needsFrustumUpdate
          >>
  ELSE UNCHANGED vars

Next ==
  \/ BindNewViewArea
  \/ ChunkOrPropagationArrival
  \/ \E c \in {0, 1}, sc \in BOOLEAN : CameraOrSmartCullChange(c, sc)
  \/ DispatchAsyncGraphWorker
  \/ CompleteAsyncGraphWorker
  \/ TraverseAndPopulateNative
  \/ EnterFrustumCapture
  \/ RenderCapturedFrame
  \/ ExitFrustumCapture
  \/ DebugReadGetNodeOrOctree

Spec == Init /\ [][Next]_vars

TypeOK ==
  /\ viewAreaGen \in 1..MaxViewAreaGen
  /\ worldVer \in 0..MaxWorldVer
  /\ camBlock \in {0, 1}
  /\ smartCull \in BOOLEAN
  /\ managingNativeGraph \in BOOLEAN
  /\ graphDirty \in BOOLEAN
  /\ graphCacheValid \in BOOLEAN
  /\ visibleCacheValid \in BOOLEAN
  /\ installedGen \in 0..MaxViewAreaGen
  /\ installedWorldVer \in 0..MaxWorldVer
  /\ activeVisibleVer \in 0..MaxWorldVer
  /\ bgInFlight \in BOOLEAN
  /\ frustumCaptured \in BOOLEAN
  /\ deferredDirtyWhileCaptured \in BOOLEAN
  /\ hadMutationDuringCapture \in BOOLEAN
  /\ vanillaGraphNeedsSync \in BOOLEAN
  /\ hasLastVanillaSync \in BOOLEAN
  /\ debugSyncsSinceChange \in 0..2

\* While F3+U frustum capture is active, the captured visible set never mutates.
CapturedGraphFrozen ==
  frustumCaptured => (activeVisibleVer = capturedVisibleVer)

\* Async worker snapshots from an older ViewArea generation are never installed.
NoStaleGenerationInstalled ==
  /\ installedGen <= viewAreaGen
  /\ (graphCacheValid => installedGen = viewAreaGen)

\* Arbitrary consecutive debug getNode/getOctree calls with unchanged inputs
\* trigger at most 1 Vanilla graph rebuild.
StationaryDebugQuiescence ==
  debugSyncsSinceChange <= 1

\* Any deferred chunk, propagation, or camera mutation during frustum capture
\* leaves the graph marked dirty with needsFrustumUpdate immediately upon uncapture
\* (until consumed by the next post-uncapture traversal).
UncaptureRestoresCoherence ==
  (~frustumCaptured /\ hadMutationDuringCapture) =>
    (graphDirty /\ needsFullUpdate /\ needsFrustumUpdate /\ propagationDirty)

=============================================================================
