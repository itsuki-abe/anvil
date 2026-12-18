------------------------ MODULE WorldArenaLifecycle ------------------------
\* Formal state-machine and concurrency model of:
\*   - AnvilWorldArena capacity-doubling (allocate new Arena.ofShared ->
\*     bind_soa in Zig -> retire/close old Arena, plus failure rollback)
\*   - AnvilWorldBridge reentrant query callbacks (ownerDepth nested frames,
\*     mid-callback entity remove/move bumping mutationEpoch and re-verifying
\*     slot liveness & AABB intersection)
\*   - Concurrent / arbitrary-order explicit close() vs GC Cleaner releasing
\*     Zig Engine.ref_count atomically via idempotent CAS
EXTENDS Integers, Sequences, FiniteSets

CONSTANTS
  Entities,
  MaxArenaGen,
  MaxDepth,
  MaxMutEpoch

ASSUME
  /\ IsFiniteSet(Entities)
  /\ Cardinality(Entities) >= 2
  /\ MaxArenaGen \in Nat \ {0}
  /\ MaxDepth \in Nat \ {0}
  /\ MaxMutEpoch \in Nat \ {0}

ArenaGens == 1..MaxArenaGen

VARIABLES
  \* Engine & handle reference-counting lifecycle
  engineOwnerOpen,
  bridgeClosed,
  bridgeExplicitCalled,
  bridgeCleanerCalled,
  companionClosed,
  companionExplicitCalled,
  companionCleanerCalled,
  engineRefCount,
  \* AnvilWorldArena multi-step capacity doubling & Zig SoA binding
  arenaState,
  javaCurrentGen,
  zigBoundGen,
  pendingResizeGen,
  nextArenaGen,
  \* Entity broadphase slots & mid-callback mutation tracking
  entityAlive,
  entityInBox,
  mutationEpoch,
  \* Reentrant ownerFastFrames stack (ownerDepth)
  ownerDepth,
  frameStack,
  deliveredInvalidEntity

vars == <<
  engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
  companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
  arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
  entityAlive, entityInBox, mutationEpoch,
  ownerDepth, frameStack, deliveredInvalidEntity
>>

Init ==
  /\ engineOwnerOpen = TRUE
  /\ bridgeClosed = FALSE
  /\ bridgeExplicitCalled = FALSE
  /\ bridgeCleanerCalled = FALSE
  /\ companionClosed = FALSE
  /\ companionExplicitCalled = FALSE
  /\ companionCleanerCalled = FALSE
  /\ engineRefCount = 3
  /\ arenaState = [g \in ArenaGens |-> IF g = 1 THEN "live" ELSE "unallocated"]
  /\ javaCurrentGen = 1
  /\ zigBoundGen = 1
  /\ pendingResizeGen = 0
  /\ nextArenaGen = 2
  /\ entityAlive = [e \in Entities |-> TRUE]
  /\ entityInBox = [e \in Entities |-> TRUE]
  /\ mutationEpoch = 0
  /\ ownerDepth = 0
  /\ frameStack = <<>>
  /\ deliveredInvalidEntity = FALSE

\* Step 1 of AnvilWorldArena.ensureCapacity: allocate new Arena.ofShared()
\* and copy SoA slabs BEFORE rebinding Zig or closing the previous Arena.
BeginArenaGrow ==
  /\ ~bridgeClosed
  /\ pendingResizeGen = 0
  /\ nextArenaGen <= MaxArenaGen
  /\ arenaState' = [arenaState EXCEPT ![nextArenaGen] = "live"]
  /\ pendingResizeGen' = nextArenaGen
  /\ nextArenaGen' = nextArenaGen + 1
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
       javaCurrentGen, zigBoundGen,
       entityAlive, entityInBox, mutationEpoch,
       ownerDepth, frameStack, deliveredInvalidEntity
     >>

\* Step 2a of ensureCapacity: anvil_world_bind_soa succeeds in Zig,
\* current generation advances, and ONLY THEN is the retired Arena closed.
CommitArenaBindSoa ==
  /\ ~bridgeClosed
  /\ pendingResizeGen /= 0
  /\ LET prevGen == javaCurrentGen
         newGen == pendingResizeGen
     IN /\ zigBoundGen' = newGen
        /\ javaCurrentGen' = newGen
        /\ arenaState' = [arenaState EXCEPT ![prevGen] = "closed"]
        /\ pendingResizeGen' = 0
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
       nextArenaGen, entityAlive, entityInBox, mutationEpoch,
       ownerDepth, frameStack, deliveredInvalidEntity
     >>

\* Step 2b of ensureCapacity: rebindSoa throws/fails -> close newly allocated
\* Arena and keep Zig bound to the untouched live previous Arena.
RollbackArenaBindFailure ==
  /\ ~bridgeClosed
  /\ pendingResizeGen /= 0
  /\ arenaState' = [arenaState EXCEPT ![pendingResizeGen] = "closed"]
  /\ pendingResizeGen' = 0
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
       javaCurrentGen, zigBoundGen, nextArenaGen,
       entityAlive, entityInBox, mutationEpoch,
       ownerDepth, frameStack, deliveredInvalidEntity
     >>

MatchingEntities ==
  {e \in Entities : entityAlive[e] /\ entityInBox[e]}

\* Owner thread begins a top-level or nested reentrant AABB query (ownerDepth++).
\* Native broadphase snapshots matching slots at snapshotEpoch = mutationEpoch.
EnterQuery ==
  /\ ~bridgeClosed
  /\ pendingResizeGen = 0
  /\ ownerDepth < MaxDepth
  /\ LET frame == [
           remaining |-> MatchingEntities,
           snapEpoch |-> mutationEpoch
         ]
     IN /\ ownerDepth' = ownerDepth + 1
        /\ frameStack' = Append(frameStack, frame)
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
       arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
       entityAlive, entityInBox, mutationEpoch, deliveredInvalidEntity
     >>

\* Deliver next candidate hit in the active query frame (top of frameStack).
\* Matches AnvilWorldBridge: if mutationEpoch != snapshotEpoch, re-verifies
\* isStillMatchingAfterMutation(entity, box) before invoking consumer.accept.
StepQueryHit(e) ==
  /\ ~bridgeClosed
  /\ pendingResizeGen = 0
  /\ ownerDepth > 0
  /\ LET top == frameStack[ownerDepth]
     IN /\ e \in top.remaining
        /\ LET updatedTop == [top EXCEPT !.remaining = @ \ {e}]
               stillValid == IF mutationEpoch /= top.snapEpoch
                             THEN (entityAlive[e] /\ entityInBox[e])
                             ELSE TRUE
               deliver == stillValid
           IN /\ frameStack' = [frameStack EXCEPT ![ownerDepth] = updatedTop]
              /\ deliveredInvalidEntity' =
                   (deliveredInvalidEntity \/ (deliver /\ ~(entityAlive[e] /\ entityInBox[e])))
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
       arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
       entityAlive, entityInBox, mutationEpoch, ownerDepth
     >>

\* Pop completed or aborted query frame (releaseFrame: ownerDepth--).
ExitQuery ==
  /\ ~bridgeClosed
  /\ pendingResizeGen = 0
  /\ ownerDepth > 0
  /\ ownerDepth' = ownerDepth - 1
  /\ frameStack' = SubSeq(frameStack, 1, ownerDepth - 1)
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
       arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
       entityAlive, entityInBox, mutationEpoch, deliveredInvalidEntity
     >>

\* Entity removed from section (either between queries or mid-callback!), bumping mutationEpoch.
RemoveEntity(e) ==
  /\ ~bridgeClosed
  /\ pendingResizeGen = 0
  /\ entityAlive[e]
  /\ mutationEpoch < MaxMutEpoch
  /\ entityAlive' = [entityAlive EXCEPT ![e] = FALSE]
  /\ mutationEpoch' = mutationEpoch + 1
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
       arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
       entityInBox, ownerDepth, frameStack, deliveredInvalidEntity
     >>

\* Entity moves AABB outside or inside query box (including mid-callback!), bumping mutationEpoch.
MoveEntityAabb(e, nowInBox) ==
  /\ ~bridgeClosed
  /\ pendingResizeGen = 0
  /\ entityAlive[e]
  /\ entityInBox[e] /= nowInBox
  /\ mutationEpoch < MaxMutEpoch
  /\ entityInBox' = [entityInBox EXCEPT ![e] = nowInBox]
  /\ mutationEpoch' = mutationEpoch + 1
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
       arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
       entityAlive, ownerDepth, frameStack, deliveredInvalidEntity
     >>

\* Re-add a previously removed entity (may interleave with BeginArenaGrow).
AddEntity(e, inBox) ==
  /\ ~bridgeClosed
  /\ pendingResizeGen = 0
  /\ ~entityAlive[e]
  /\ mutationEpoch < MaxMutEpoch
  /\ entityAlive' = [entityAlive EXCEPT ![e] = TRUE]
  /\ entityInBox' = [entityInBox EXCEPT ![e] = inBox]
  /\ mutationEpoch' = mutationEpoch + 1
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled, engineRefCount,
       arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
       ownerDepth, frameStack, deliveredInvalidEntity
     >>

\* CleanupAction body shared by AnvilWorldBridge.close() and GC Cleaner:
\* AtomicBoolean closed.compareAndSet(false, true) ensures destroyWorld
\* (which unbinds Zig and decrements Engine.ref_count) and worldArena.close()
\* execute at most once across arbitrary close() / Cleaner orderings.
BridgeCleanupCas ==
  IF ~bridgeClosed
  THEN /\ bridgeClosed' = TRUE
       /\ zigBoundGen' = 0
       /\ arenaState' = [arenaState EXCEPT ![javaCurrentGen] = "closed"]
       /\ engineRefCount' = engineRefCount - 1
  ELSE UNCHANGED <<bridgeClosed, zigBoundGen, arenaState, engineRefCount>>

ExplicitCloseBridge ==
  /\ ~bridgeExplicitCalled
  /\ ownerDepth = 0
  /\ pendingResizeGen = 0
  /\ bridgeExplicitCalled' = TRUE
  /\ BridgeCleanupCas
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled,
       javaCurrentGen, pendingResizeGen, nextArenaGen,
       entityAlive, entityInBox, mutationEpoch,
       ownerDepth, frameStack, deliveredInvalidEntity
     >>

CleanerRunBridge ==
  /\ ~bridgeCleanerCalled
  /\ ownerDepth = 0
  /\ pendingResizeGen = 0
  /\ bridgeCleanerCalled' = TRUE
  /\ BridgeCleanupCas
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeExplicitCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled,
       javaCurrentGen, pendingResizeGen, nextArenaGen,
       entityAlive, entityInBox, mutationEpoch,
       ownerDepth, frameStack, deliveredInvalidEntity
     >>

CompanionCleanupCas ==
  IF ~companionClosed
  THEN /\ companionClosed' = TRUE
       /\ engineRefCount' = engineRefCount - 1
  ELSE UNCHANGED <<companionClosed, engineRefCount>>

ExplicitCloseCompanion ==
  /\ ~companionExplicitCalled
  /\ companionExplicitCalled' = TRUE
  /\ CompanionCleanupCas
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionCleanerCalled,
       arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
       entityAlive, entityInBox, mutationEpoch,
       ownerDepth, frameStack, deliveredInvalidEntity
     >>

CleanerRunCompanion ==
  /\ ~companionCleanerCalled
  /\ companionCleanerCalled' = TRUE
  /\ CompanionCleanupCas
  /\ UNCHANGED <<
       engineOwnerOpen, bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionExplicitCalled,
       arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
       entityAlive, entityInBox, mutationEpoch,
       ownerDepth, frameStack, deliveredInvalidEntity
     >>

DestroyEngineOwner ==
  /\ engineOwnerOpen
  /\ engineOwnerOpen' = FALSE
  /\ engineRefCount' = engineRefCount - 1
  /\ UNCHANGED <<
       bridgeClosed, bridgeExplicitCalled, bridgeCleanerCalled,
       companionClosed, companionExplicitCalled, companionCleanerCalled,
       arenaState, javaCurrentGen, zigBoundGen, pendingResizeGen, nextArenaGen,
       entityAlive, entityInBox, mutationEpoch,
       ownerDepth, frameStack, deliveredInvalidEntity
     >>

TerminalQuiescent ==
  /\ ~engineOwnerOpen
  /\ bridgeExplicitCalled
  /\ bridgeCleanerCalled
  /\ companionExplicitCalled
  /\ companionCleanerCalled
  /\ UNCHANGED vars

Next ==
  \/ BeginArenaGrow
  \/ CommitArenaBindSoa
  \/ RollbackArenaBindFailure
  \/ EnterQuery
  \/ \E e \in Entities : StepQueryHit(e)
  \/ ExitQuery
  \/ \E e \in Entities : RemoveEntity(e)
  \/ \E e \in Entities, b \in BOOLEAN : MoveEntityAabb(e, b)
  \/ \E e \in Entities, b \in BOOLEAN : AddEntity(e, b)
  \/ ExplicitCloseBridge
  \/ CleanerRunBridge
  \/ ExplicitCloseCompanion
  \/ CleanerRunCompanion
  \/ DestroyEngineOwner
  \/ TerminalQuiescent

Spec == Init /\ [][Next]_vars

TypeOK ==
  /\ engineOwnerOpen \in BOOLEAN
  /\ bridgeClosed \in BOOLEAN
  /\ bridgeExplicitCalled \in BOOLEAN
  /\ bridgeCleanerCalled \in BOOLEAN
  /\ companionClosed \in BOOLEAN
  /\ companionExplicitCalled \in BOOLEAN
  /\ companionCleanerCalled \in BOOLEAN
  /\ engineRefCount \in 0..3
  /\ arenaState \in [ArenaGens -> {"unallocated", "live", "closed"}]
  /\ javaCurrentGen \in ArenaGens
  /\ zigBoundGen \in 0..MaxArenaGen
  /\ pendingResizeGen \in 0..MaxArenaGen
  /\ nextArenaGen \in 1..(MaxArenaGen + 1)
  /\ mutationEpoch \in 0..MaxMutEpoch
  /\ ownerDepth \in 0..MaxDepth
  /\ Len(frameStack) = ownerDepth
  /\ deliveredInvalidEntity \in BOOLEAN

\* Zig AnvilWorld never points to an unallocated or closed Arena across initial bind,
\* capacity doubling, rebind failure rollback, or CleanupAction teardown.
ZigNeverPointsToClosedArena ==
  /\ (zigBoundGen /= 0 => arenaState[zigBoundGen] = "live")
  /\ (~bridgeClosed => (zigBoundGen = javaCurrentGen /\ arenaState[javaCurrentGen] = "live"))

\* Mid-callback entity removal or AABB movement out of query bounds is always caught
\* by mutationEpoch re-verification across arbitrary nested ownerDepth frames.
NoRemovedOrOutOfBoundsEntityDelivered ==
  ~deliveredInvalidEntity

\* Engine.ref_count never underflows and always matches exact live retaining handles.
RefCountNeverUnderflows ==
  /\ engineRefCount >= 0
  /\ engineRefCount =
       (IF engineOwnerOpen THEN 1 ELSE 0)
       + (IF ~bridgeClosed THEN 1 ELSE 0)
       + (IF ~companionClosed THEN 1 ELSE 0)

\* Once Engine owner and all bridges/contexts are destroyed (via close() and/or Cleaner),
\* Engine.ref_count reaches 0, Zig is unbound, and zero Arenas leak in "live" state.
RefCountZeroWhenAllDestroyed ==
  (~engineOwnerOpen /\ bridgeClosed /\ companionClosed) =>
    /\ engineRefCount = 0
    /\ zigBoundGen = 0
    /\ \A g \in ArenaGens : arenaState[g] /= "live"

=============================================================================
