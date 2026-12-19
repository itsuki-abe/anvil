---- MODULE ConfigAndCacheEpochs ----
EXTENDS Naturals

CONSTANTS MaxGen, MaxEpoch, Workers, Slots

VARIABLES
  configGen,
  publishedA,
  publishedB,
  workerSnapGen,
  workerSnapA,
  workerSnapB,
  workerPhase,
  slotDataEpoch,
  cacheEpoch,
  cacheValid,
  skipDecision

vars == <<configGen, publishedA, publishedB, workerSnapGen, workerSnapA, workerSnapB, workerPhase, slotDataEpoch, cacheEpoch, cacheValid, skipDecision>>

TypeOK ==
  /\ configGen \in 0..MaxGen
  /\ publishedA \in 0..MaxGen
  /\ publishedB \in 0..MaxGen
  /\ workerSnapGen \in [Workers -> 0..MaxGen]
  /\ workerSnapA \in [Workers -> 0..MaxGen]
  /\ workerSnapB \in [Workers -> 0..MaxGen]
  /\ workerPhase \in [Workers -> {"idle", "holding"}]
  /\ slotDataEpoch \in [Slots -> 0..MaxEpoch]
  /\ cacheEpoch \in [Slots -> 0..MaxEpoch]
  /\ cacheValid \in [Slots -> BOOLEAN]
  /\ skipDecision \in [Slots -> BOOLEAN]

Init ==
  /\ configGen = 0
  /\ publishedA = 0
  /\ publishedB = 0
  /\ workerSnapGen = [w \in Workers |-> 0]
  /\ workerSnapA = [w \in Workers |-> 0]
  /\ workerSnapB = [w \in Workers |-> 0]
  /\ workerPhase = [w \in Workers |-> "idle"]
  /\ slotDataEpoch = [s \in Slots |-> 0]
  /\ cacheEpoch = [s \in Slots |-> 0]
  /\ cacheValid = [s \in Slots |-> TRUE]
  /\ skipDecision = [s \in Slots |-> FALSE]

UpdateConfig ==
  /\ configGen < MaxGen
  /\ LET nextG == configGen + 1 IN
     /\ configGen' = nextG
     /\ publishedA' = nextG
     /\ publishedB' = nextG
  /\ UNCHANGED <<workerSnapGen, workerSnapA, workerSnapB, workerPhase, slotDataEpoch, cacheEpoch, cacheValid, skipDecision>>

WorkerReadSnapshot(w) ==
  /\ workerPhase[w] = "idle"
  /\ workerSnapGen' = [workerSnapGen EXCEPT ![w] = configGen]
  /\ workerSnapA' = [workerSnapA EXCEPT ![w] = publishedA]
  /\ workerSnapB' = [workerSnapB EXCEPT ![w] = publishedB]
  /\ workerPhase' = [workerPhase EXCEPT ![w] = "holding"]
  /\ UNCHANGED <<configGen, publishedA, publishedB, slotDataEpoch, cacheEpoch, cacheValid, skipDecision>>

WorkerFinish(w) ==
  /\ workerPhase[w] = "holding"
  /\ workerPhase' = [workerPhase EXCEPT ![w] = "idle"]
  /\ UNCHANGED <<configGen, publishedA, publishedB, workerSnapGen, workerSnapA, workerSnapB, slotDataEpoch, cacheEpoch, cacheValid, skipDecision>>

MutateContainer(s) ==
  /\ slotDataEpoch[s] < MaxEpoch
  /\ slotDataEpoch' = [slotDataEpoch EXCEPT ![s] = slotDataEpoch[s] + 1]
  /\ cacheValid' = [cacheValid EXCEPT ![s] = FALSE]
  /\ skipDecision' = [skipDecision EXCEPT ![s] = FALSE]
  /\ UNCHANGED <<configGen, publishedA, publishedB, workerSnapGen, workerSnapA, workerSnapB, workerPhase, cacheEpoch>>

RefreshCache(s) ==
  /\ cacheEpoch' = [cacheEpoch EXCEPT ![s] = slotDataEpoch[s]]
  /\ cacheValid' = [cacheValid EXCEPT ![s] = TRUE]
  /\ skipDecision' = [skipDecision EXCEPT ![s] = FALSE]
  /\ UNCHANGED <<configGen, publishedA, publishedB, workerSnapGen, workerSnapA, workerSnapB, workerPhase, slotDataEpoch>>

TrySkipSlot(s) ==
  /\ IF cacheValid[s]
     THEN skipDecision' = [skipDecision EXCEPT ![s] = TRUE]
     ELSE skipDecision' = [skipDecision EXCEPT ![s] = FALSE]
  /\ UNCHANGED <<configGen, publishedA, publishedB, workerSnapGen, workerSnapA, workerSnapB, workerPhase, slotDataEpoch, cacheEpoch, cacheValid>>

Next ==
  \/ UpdateConfig
  \/ \E w \in Workers : WorkerReadSnapshot(w) \/ WorkerFinish(w)
  \/ \E s \in Slots : MutateContainer(s) \/ RefreshCache(s) \/ TrySkipSlot(s)

Spec == Init /\ [][Next]_vars

NoTornConfigSnapshot ==
  \A w \in Workers :
    workerPhase[w] = "holding" =>
      (workerSnapA[w] = workerSnapGen[w] /\ workerSnapB[w] = workerSnapGen[w])

NoStaleContainerSkipAfterMutation ==
  \A s \in Slots :
    skipDecision[s] => cacheEpoch[s] = slotDataEpoch[s]

====
