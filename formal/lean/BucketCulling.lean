/-
  Formal proofs for Anvil's 7+1 directional terrain face bucket culling
  (ChunkRenderScratchPool, AnvilTerrainMesher, terrain_mesher.zig,
  LevelRendererDrawMixin):
    1. Back-face soundness of 7+1 directional bucket visMask over arbitrary
       rational/sub-block coordinate resolution (16 * scale units per section).
    2. Explicit front-facing counterexample for offset / non-outer-plane quads
       and proof that Anvil's bucket-0 routing preserves visibility.
    3. Conservative superset coverage, strict disjointness (no duplicate draws),
       and gap-threshold separation of LevelRendererDrawMixin.anvil$emitBucketDraws.
-/

namespace BucketCulling

structure Vec3i where
  x : Int
  y : Int
  z : Int
  deriving DecidableEq, Repr

def Vec3i.sub (a b : Vec3i) : Vec3i :=
  ⟨a.x - b.x, a.y - b.y, a.z - b.z⟩

def Vec3i.dot (a b : Vec3i) : Int :=
  a.x * b.x + a.y * b.y + a.z * b.z

inductive Dir6 where
  | down
  | up
  | north
  | south
  | west
  | east
  deriving DecidableEq, Repr

def Dir6.ordinal : Dir6 → Nat
  | .down  => 0
  | .up    => 1
  | .north => 2
  | .south => 3
  | .west  => 4
  | .east  => 5

def Dir6.normal : Dir6 → Vec3i
  | .down  => ⟨0, -1, 0⟩
  | .up    => ⟨0, 1, 0⟩
  | .north => ⟨0, 0, -1⟩
  | .south => ⟨0, 0, 1⟩
  | .west  => ⟨-1, 0, 0⟩
  | .east  => ⟨1, 0, 0⟩

def bucketBit (d : Dir6) : Nat :=
  1 <<< (d.ordinal + 1)

def computeVisMask (camSec sec : Vec3i) : Nat :=
  129
  ||| (if camSec.y ≤ sec.y then 2 else 0)
  ||| (if camSec.y ≥ sec.y then 4 else 0)
  ||| (if camSec.z ≤ sec.z then 8 else 0)
  ||| (if camSec.z ≥ sec.z then 16 else 0)
  ||| (if camSec.x ≤ sec.x then 32 else 0)
  ||| (if camSec.x ≥ sec.x then 64 else 0)

private def visMaskFromRel (rx ry rz : Ordering) : Nat :=
  129
  ||| (if ry != .gt then 2 else 0)
  ||| (if ry != .lt then 4 else 0)
  ||| (if rz != .gt then 8 else 0)
  ||| (if rz != .lt then 16 else 0)
  ||| (if rx != .gt then 32 else 0)
  ||| (if rx != .lt then 64 else 0)

private def cmpInt (a b : Int) : Ordering :=
  if a < b then .lt else if a = b then .eq else .gt

private theorem if_le_eq_cmp (a b : Int) (v : Nat) :
    (if a ≤ b then v else 0) = (if cmpInt a b != .gt then v else 0) := by
  unfold cmpInt
  by_cases h1 : a < b
  · have hle : a ≤ b := by omega
    simp [h1, hle]
  · by_cases h2 : a = b
    · have hle : a ≤ b := by omega
      simp [h1, h2, hle]
    · have hnle : ¬(a ≤ b) := by omega
      simp [h1, h2, hnle]

private theorem if_ge_eq_cmp (a b : Int) (v : Nat) :
    (if a ≥ b then v else 0) = (if cmpInt a b != .lt then v else 0) := by
  unfold cmpInt
  by_cases h1 : a < b
  · have hnge : ¬(a ≥ b) := by omega
    simp [h1, hnge]
  · by_cases h2 : a = b
    · have hge : a ≥ b := by omega
      simp [h1, h2, hge]
    · have hge : a ≥ b := by omega
      simp [h1, h2, hge]

private theorem computeVisMask_eq_rel (camSec sec : Vec3i) :
    computeVisMask camSec sec =
      visMaskFromRel (cmpInt camSec.x sec.x) (cmpInt camSec.y sec.y) (cmpInt camSec.z sec.z) := by
  unfold computeVisMask visMaskFromRel
  rw [if_le_eq_cmp camSec.y sec.y 2, if_ge_eq_cmp camSec.y sec.y 4,
      if_le_eq_cmp camSec.z sec.z 8, if_ge_eq_cmp camSec.z sec.z 16,
      if_le_eq_cmp camSec.x sec.x 32, if_ge_eq_cmp camSec.x sec.x 64]

private theorem rel_bit0 (rx ry rz : Ordering) :
    (visMaskFromRel rx ry rz &&& 1) = 1 := by
  cases rx <;> cases ry <;> cases rz <;> decide

private theorem rel_bit7 (rx ry rz : Ordering) :
    (visMaskFromRel rx ry rz &&& 128) = 128 := by
  cases rx <;> cases ry <;> cases rz <;> decide

theorem visMask_bit0_always_set (camSec sec : Vec3i) :
    (computeVisMask camSec sec &&& 1) = 1 := by
  rw [computeVisMask_eq_rel]
  exact rel_bit0 _ _ _

theorem visMask_bit7_always_set (camSec sec : Vec3i) :
    (computeVisMask camSec sec &&& 128) = 128 := by
  rw [computeVisMask_eq_rel]
  exact rel_bit7 _ _ _

private theorem cmpInt_self (a : Int) : cmpInt a a = .eq := by
  unfold cmpInt
  have h1 : ¬(a < a) := by omega
  simp [h1]

private theorem cmpInt_eq_gt {a b : Int} (h : cmpInt a b = .gt) : b + 1 ≤ a := by
  unfold cmpInt at h
  by_cases h1 : a < b
  · simp [h1] at h
  · by_cases h2 : a = b
    · simp [h1, h2] at h
    · omega

private theorem cmpInt_eq_lt {a b : Int} (h : cmpInt a b = .lt) : a + 1 ≤ b := by
  unfold cmpInt at h
  by_cases h1 : a < b
  · omega
  · by_cases h2 : a = b
    · simp [h1, h2] at h
    · simp [h1, h2] at h

theorem visMask_same_section (sec : Vec3i) :
    computeVisMask sec sec = 255 := by
  rw [computeVisMask_eq_rel, cmpInt_self, cmpInt_self, cmpInt_self]
  decide

private theorem rel_cleared_down (rx ry rz : Ordering)
    (h : (visMaskFromRel rx ry rz &&& 2) = 0) : ry = .gt := by
  cases rx <;> cases ry <;> cases rz <;> first | rfl | contradiction

private theorem rel_cleared_up (rx ry rz : Ordering)
    (h : (visMaskFromRel rx ry rz &&& 4) = 0) : ry = .lt := by
  cases rx <;> cases ry <;> cases rz <;> first | rfl | contradiction

private theorem rel_cleared_north (rx ry rz : Ordering)
    (h : (visMaskFromRel rx ry rz &&& 8) = 0) : rz = .gt := by
  cases rx <;> cases ry <;> cases rz <;> first | rfl | contradiction

private theorem rel_cleared_south (rx ry rz : Ordering)
    (h : (visMaskFromRel rx ry rz &&& 16) = 0) : rz = .lt := by
  cases rx <;> cases ry <;> cases rz <;> first | rfl | contradiction

private theorem rel_cleared_west (rx ry rz : Ordering)
    (h : (visMaskFromRel rx ry rz &&& 32) = 0) : rx = .gt := by
  cases rx <;> cases ry <;> cases rz <;> first | rfl | contradiction

private theorem rel_cleared_east (rx ry rz : Ordering)
    (h : (visMaskFromRel rx ry rz &&& 64) = 0) : rx = .lt := by
  cases rx <;> cases ry <;> cases rz <;> first | rfl | contradiction

def InSectionScaled (scale : Int) (sec pt : Vec3i) : Prop :=
  0 < scale ∧
  16 * sec.x * scale ≤ pt.x ∧ pt.x < 16 * (sec.x + 1) * scale ∧
  16 * sec.y * scale ≤ pt.y ∧ pt.y < 16 * (sec.y + 1) * scale ∧
  16 * sec.z * scale ≤ pt.z ∧ pt.z < 16 * (sec.z + 1) * scale

def OnBlockOuterPlaneScaled
    (scale : Int) (sec : Vec3i) (lx ly lz : Int) (d : Dir6) (pt : Vec3i) : Prop :=
  0 ≤ lx ∧ lx ≤ 15 ∧
  0 ≤ ly ∧ ly ≤ 15 ∧
  0 ≤ lz ∧ lz ≤ 15 ∧
  match d with
  | .down  => pt.y = (16 * sec.y + ly) * scale
  | .up    => pt.y = (16 * sec.y + ly + 1) * scale
  | .north => pt.z = (16 * sec.z + lz) * scale
  | .south => pt.z = (16 * sec.z + lz + 1) * scale
  | .west  => pt.x = (16 * sec.x + lx) * scale
  | .east  => pt.x = (16 * sec.x + lx + 1) * scale

private theorem scale_gap_le
    (scale a b : Int) (hs : 0 < scale) (hab : a + 1 ≤ b) :
    a * scale + scale ≤ b * scale := by
  have hdiff : 0 ≤ (b - (a + 1)) * scale :=
    Int.mul_nonneg (by omega) (by omega)
  have hexpand : (b - (a + 1)) * scale = b * scale - (a * scale + scale) := by
    rw [Int.sub_mul, Int.add_mul, Int.one_mul]
  omega

/--
  7+1 Directional Bucket Back-Face Soundness:
  Over any sub-block integer/rational scale `scale > 0` (`16 * scale` units per section),
  if `computeVisMask camSec sec` clears bit `d.ordinal + 1`, then for EVERY camera point `c`
  in `camSec` and EVERY point `p` on the outer boundary plane of any block `(lx, ly, lz)`
  in `sec` with outward normal `d` and zero offset, `(c - p) · normal(d) ≤ -scale < 0`
  (strictly back-facing, hence `(c - p) · normal(d) ≤ 0`).
-/
theorem directional_bucket_strictly_backfacing
    (scale : Int) (camSec sec c p : Vec3i) (lx ly lz : Int) (d : Dir6)
    (hCam : InSectionScaled scale camSec c)
    (hFace : OnBlockOuterPlaneScaled scale sec lx ly lz d p)
    (hCleared : (computeVisMask camSec sec &&& bucketBit d) = 0) :
    Vec3i.dot (Vec3i.sub c p) d.normal ≤ -scale := by
  rw [computeVisMask_eq_rel] at hCleared
  obtain ⟨hScale, hcx0, hcx1, hcy0, hcy1, hcz0, hcz1⟩ := hCam
  obtain ⟨hlx0, hlx1, hly0, hly1, hlz0, hlz1, hPlane⟩ := hFace
  cases d with
  | down =>
    have hSecLt : sec.y + 1 ≤ camSec.y := cmpInt_eq_gt (rel_cleared_down _ _ _ hCleared)
    have hStep : (16 * sec.y + ly) * scale + scale ≤ (16 * camSec.y) * scale :=
      scale_gap_le scale (16 * sec.y + ly) (16 * camSec.y) hScale (by omega)
    dsimp only at hPlane
    simp only [Vec3i.dot, Vec3i.sub, Dir6.normal]
    omega
  | up =>
    have hSecLt : camSec.y + 1 ≤ sec.y := cmpInt_eq_lt (rel_cleared_up _ _ _ hCleared)
    have hStep : (16 * (camSec.y + 1)) * scale + scale ≤ (16 * sec.y + ly + 1) * scale :=
      scale_gap_le scale (16 * (camSec.y + 1)) (16 * sec.y + ly + 1) hScale (by omega)
    dsimp only at hPlane
    simp only [Vec3i.dot, Vec3i.sub, Dir6.normal]
    omega
  | north =>
    have hSecLt : sec.z + 1 ≤ camSec.z := cmpInt_eq_gt (rel_cleared_north _ _ _ hCleared)
    have hStep : (16 * sec.z + lz) * scale + scale ≤ (16 * camSec.z) * scale :=
      scale_gap_le scale (16 * sec.z + lz) (16 * camSec.z) hScale (by omega)
    dsimp only at hPlane
    simp only [Vec3i.dot, Vec3i.sub, Dir6.normal]
    omega
  | south =>
    have hSecLt : camSec.z + 1 ≤ sec.z := cmpInt_eq_lt (rel_cleared_south _ _ _ hCleared)
    have hStep : (16 * (camSec.z + 1)) * scale + scale ≤ (16 * sec.z + lz + 1) * scale :=
      scale_gap_le scale (16 * (camSec.z + 1)) (16 * sec.z + lz + 1) hScale (by omega)
    dsimp only at hPlane
    simp only [Vec3i.dot, Vec3i.sub, Dir6.normal]
    omega
  | west =>
    have hSecLt : sec.x + 1 ≤ camSec.x := cmpInt_eq_gt (rel_cleared_west _ _ _ hCleared)
    have hStep : (16 * sec.x + lx) * scale + scale ≤ (16 * camSec.x) * scale :=
      scale_gap_le scale (16 * sec.x + lx) (16 * camSec.x) hScale (by omega)
    dsimp only at hPlane
    simp only [Vec3i.dot, Vec3i.sub, Dir6.normal]
    omega
  | east =>
    have hSecLt : camSec.x + 1 ≤ sec.x := cmpInt_eq_lt (rel_cleared_east _ _ _ hCleared)
    have hStep : (16 * (camSec.x + 1)) * scale + scale ≤ (16 * sec.x + lx + 1) * scale :=
      scale_gap_le scale (16 * (camSec.x + 1)) (16 * sec.x + lx + 1) hScale (by omega)
    dsimp only at hPlane
    simp only [Vec3i.dot, Vec3i.sub, Dir6.normal]
    omega

theorem directional_bucket_backface_sound
    (scale : Int) (camSec sec c p : Vec3i) (lx ly lz : Int) (d : Dir6)
    (hCam : InSectionScaled scale camSec c)
    (hFace : OnBlockOuterPlaneScaled scale sec lx ly lz d p)
    (hCleared : (computeVisMask camSec sec &&& bucketBit d) = 0) :
    Vec3i.dot (Vec3i.sub c p) d.normal ≤ 0 := by
  have hStrict := directional_bucket_strictly_backfacing scale camSec sec c p lx ly lz d hCam hFace hCleared
  have hPos : 0 < scale := hCam.1
  omega

/--
  Bucket assignment predicate from AnvilTerrainMesher.java & terrain_mesher.zig:
  Any face lacking `outerPlane` or carrying a block model `hasOffset` maps to bucket 0.
-/
def assignBucket
    (hasCullDir prelitFluid noNominalDir outerPlane hasOffset : Bool)
    (nominalDir cullDir : Dir6) : Nat :=
  if hasCullDir && !prelitFluid && !noNominalDir && outerPlane && !hasOffset && (nominalDir == cullDir)
  then cullDir.ordinal + 1
  else 0

theorem non_outer_or_offset_maps_to_bucket0
    (hasCullDir prelitFluid noNominalDir outerPlane hasOffset : Bool)
    (nominalDir cullDir : Dir6)
    (hUnbucketed : (!outerPlane || hasOffset) = true) :
    assignBucket hasCullDir prelitFluid noNominalDir outerPlane hasOffset nominalDir cullDir = 0 := by
  unfold assignBucket
  cases outerPlane <;> cases hasOffset <;> simp at hUnbucketed ⊢

theorem non_outer_or_offset_always_drawn
    (camSec sec : Vec3i)
    (hasCullDir prelitFluid noNominalDir outerPlane hasOffset : Bool)
    (nominalDir cullDir : Dir6)
    (hUnbucketed : (!outerPlane || hasOffset) = true) :
    (computeVisMask camSec sec &&&
      (1 <<< assignBucket hasCullDir prelitFluid noNominalDir outerPlane hasOffset nominalDir cullDir)) ≠ 0 := by
  rw [non_outer_or_offset_maps_to_bucket0 _ _ _ _ _ _ _ hUnbucketed]
  change (computeVisMask camSec sec &&& 1) ≠ 0
  rw [visMask_bit0_always_set]
  decide

/--
  Counterexample proving why `!outerPlane || hasOffset` MUST map to bucket 0:
  With `scale = 10`, `sec = (0, 0, 0)`, and `camSec = (0, 1, 0)` (`camSec.y > sec.y`),
  bucket bit 1 (`DOWN`) is cleared (`visMask &&& 2 = 0`), yet an offset/oversized `DOWN`
  face on top-row block `ly = 15` at `p.y = 165` (`15.0 + 1.5` blocks) is strictly
  front-facing (`(c - p) · normal(DOWN) = +3 > 0`) from camera `c = (0, 162, 0)` in `camSec`.
-/
theorem non_outer_or_offset_front_facing_counterexample :
    ∃ (scale : Int) (camSec sec c p : Vec3i) (d : Dir6),
      InSectionScaled scale camSec c ∧
      (computeVisMask camSec sec &&& bucketBit d) = 0 ∧
      16 * sec.y * scale ≤ p.y ∧ p.y ≤ (16 * sec.y + 15) * scale + 15 ∧
      Vec3i.dot (Vec3i.sub c p) d.normal > 0 := by
  refine ⟨10, ⟨0, 1, 0⟩, ⟨0, 0, 0⟩, ⟨5, 162, 5⟩, ⟨5, 165, 5⟩, .down, ?_⟩
  refine ⟨?_, by decide, by dsimp; omega, by unfold Vec3i.dot Vec3i.sub Dir6.normal; dsimp; omega⟩
  unfold InSectionScaled; dsimp; omega

/--
  Gap-merging draw interval emission from `LevelRendererDrawMixin.anvil$emitBucketDraws`.
-/
structure DrawRange where
  startFace : Nat
  faceCount : Nat
  deriving DecidableEq, Repr

def DrawRange.contains (r : DrawRange) (f : Nat) : Prop :=
  r.startFace ≤ f ∧ f < r.startFace + r.faceCount

def emitBucketDrawsLoop
    (counts : List Nat)
    (visMask gapThreshold bIdx faceCursor : Nat)
    (active : Option (Nat × Nat × Nat)) : List DrawRange :=
  match counts with
  | [] =>
    match active with
    | none => []
    | some (rs, rf, _) => [⟨rs, rf⟩]
  | cnt :: rest =>
    if cnt = 0 then
      emitBucketDrawsLoop rest visMask gapThreshold (bIdx + 1) faceCursor active
    else if (visMask &&& (1 <<< bIdx)) != 0 then
      match active with
      | none =>
        emitBucketDrawsLoop rest visMask gapThreshold (bIdx + 1) (faceCursor + cnt) (some (faceCursor, cnt, 0))
      | some (rs, rf, gf) =>
        if gf ≤ gapThreshold then
          emitBucketDrawsLoop rest visMask gapThreshold (bIdx + 1) (faceCursor + cnt) (some (rs, rf + gf + cnt, 0))
        else
          ⟨rs, rf⟩ ::
            emitBucketDrawsLoop rest visMask gapThreshold (bIdx + 1) (faceCursor + cnt) (some (faceCursor, cnt, 0))
    else
      match active with
      | none =>
        emitBucketDrawsLoop rest visMask gapThreshold (bIdx + 1) (faceCursor + cnt) none
      | some (rs, rf, gf) =>
        emitBucketDrawsLoop rest visMask gapThreshold (bIdx + 1) (faceCursor + cnt) (some (rs, rf, gf + cnt))

def emitBucketDraws (bucketCounts : List Nat) (visMask gapThreshold : Nat) : List DrawRange :=
  emitBucketDrawsLoop bucketCounts visMask gapThreshold 0 0 none

def listSum : List Nat → Nat
  | [] => 0
  | x :: xs => x + listSum xs

def ActiveInv (faceCursor : Nat) : Option (Nat × Nat × Nat) → Prop
  | none => True
  | some (rs, rf, gf) => 0 < rf ∧ rs + rf + gf = faceCursor

def AllAfter (bound : Nat) (rs : List DrawRange) : Prop :=
  ∀ r ∈ rs, bound ≤ r.startFace

inductive SeparatedRanges (gapThreshold : Nat) : List DrawRange → Prop where
  | nil : SeparatedRanges gapThreshold []
  | cons (r : DrawRange) (rs : List DrawRange) :
      0 < r.faceCount →
      AllAfter (r.startFace + r.faceCount + gapThreshold + 1) rs →
      SeparatedRanges gapThreshold rs →
      SeparatedRanges gapThreshold (r :: rs)

private theorem allAfter_mono {a b : Nat} (hab : a ≤ b) {rs : List DrawRange}
    (h : AllAfter b rs) : AllAfter a rs := by
  intro r hr
  have := h r hr
  omega

private theorem loop_lower_bound
    (counts : List Nat) (visMask gapThreshold bIdx faceCursor : Nat)
    (active : Option (Nat × Nat × Nat))
    (hInv : ActiveInv faceCursor active) :
    AllAfter
      (match active with | none => faceCursor | some (rs, _, _) => rs)
      (emitBucketDrawsLoop counts visMask gapThreshold bIdx faceCursor active) := by
  induction counts generalizing bIdx faceCursor active with
  | nil =>
    cases active with
    | none => simp [emitBucketDrawsLoop, AllAfter]
    | some triple =>
      rcases triple with ⟨rs, rf, gf⟩
      simp [emitBucketDrawsLoop, AllAfter]
  | cons cnt rest ih =>
    unfold emitBucketDrawsLoop
    by_cases hZero : cnt = 0
    · simp only [hZero, ↓reduceIte]
      exact ih (bIdx + 1) faceCursor active hInv
    · simp only [hZero, ↓reduceIte]
      by_cases hVis : ((visMask &&& (1 <<< bIdx)) != 0) = true
      · simp only [hVis, ↓reduceIte]
        cases active with
        | none =>
          have hSub := ih (bIdx + 1) (faceCursor + cnt) (some (faceCursor, cnt, 0))
            (by simp [ActiveInv]; omega)
          simpa using hSub
        | some triple =>
          rcases triple with ⟨rs, rf, gf⟩
          simp only [ActiveInv] at hInv
          by_cases hGap : gf ≤ gapThreshold
          · simp only [hGap, ↓reduceIte]
            have hSub := ih (bIdx + 1) (faceCursor + cnt) (some (rs, rf + gf + cnt, 0))
              (by simp [ActiveInv]; omega)
            simpa using hSub
          · simp only [hGap, ↓reduceIte]
            have hSub := ih (bIdx + 1) (faceCursor + cnt) (some (faceCursor, cnt, 0))
              (by simp [ActiveInv]; omega)
            intro r hr
            simp only [List.mem_cons] at hr
            rcases hr with rfl | hTail
            · dsimp; omega
            · have := hSub r hTail
              simp at this
              omega
      · have hVisF : ((visMask &&& (1 <<< bIdx)) != 0) = false := by
          exact Bool.eq_false_iff.mpr hVis
        simp only [hVisF, Bool.false_eq_true, ↓reduceIte]
        cases active with
        | none =>
          have hSub := ih (bIdx + 1) (faceCursor + cnt) none trivial
          dsimp at hSub ⊢
          exact allAfter_mono (by omega) hSub
        | some triple =>
          rcases triple with ⟨rs, rf, gf⟩
          simp only [ActiveInv] at hInv
          have hSub := ih (bIdx + 1) (faceCursor + cnt) (some (rs, rf, gf + cnt))
            (by simp [ActiveInv]; omega)
          simpa using hSub

private theorem loop_separated_and_bounded
    (counts : List Nat) (visMask gapThreshold bIdx faceCursor : Nat)
    (active : Option (Nat × Nat × Nat))
    (hInv : ActiveInv faceCursor active) :
    SeparatedRanges gapThreshold
      (emitBucketDrawsLoop counts visMask gapThreshold bIdx faceCursor active) ∧
    (∀ r ∈ emitBucketDrawsLoop counts visMask gapThreshold bIdx faceCursor active,
      r.startFace + r.faceCount ≤ faceCursor + listSum counts) := by
  induction counts generalizing bIdx faceCursor active with
  | nil =>
    cases active with
    | none =>
      simp [emitBucketDrawsLoop, listSum]
      exact SeparatedRanges.nil
    | some triple =>
      rcases triple with ⟨rs, rf, gf⟩
      simp only [ActiveInv] at hInv
      simp only [emitBucketDrawsLoop, listSum, List.mem_singleton]
      refine ⟨SeparatedRanges.cons ⟨rs, rf⟩ [] hInv.1 (by simp [AllAfter]) SeparatedRanges.nil, ?_⟩
      intro r hr; subst hr; dsimp; omega
  | cons cnt rest ih =>
    unfold emitBucketDrawsLoop
    by_cases hZero : cnt = 0
    · simp only [hZero, ↓reduceIte, listSum, Nat.zero_add]
      exact ih (bIdx + 1) faceCursor active hInv
    · simp only [hZero, ↓reduceIte]
      by_cases hVis : ((visMask &&& (1 <<< bIdx)) != 0) = true
      · simp only [hVis, ↓reduceIte]
        cases active with
        | none =>
          obtain ⟨hSep, hBnd⟩ := ih (bIdx + 1) (faceCursor + cnt) (some (faceCursor, cnt, 0))
            (by simp [ActiveInv]; omega)
          refine ⟨hSep, ?_⟩
          intro r hr; have := hBnd r hr; simp [listSum]; omega
        | some triple =>
          rcases triple with ⟨rs, rf, gf⟩
          simp only [ActiveInv] at hInv
          by_cases hGap : gf ≤ gapThreshold
          · simp only [hGap, ↓reduceIte]
            obtain ⟨hSep, hBnd⟩ := ih (bIdx + 1) (faceCursor + cnt) (some (rs, rf + gf + cnt, 0))
              (by simp [ActiveInv]; omega)
            refine ⟨hSep, ?_⟩
            intro r hr; have := hBnd r hr; simp [listSum]; omega
          · simp only [hGap, ↓reduceIte]
            have hNextInv : ActiveInv (faceCursor + cnt) (some (faceCursor, cnt, 0)) := by
              simp [ActiveInv]; omega
            obtain ⟨hSep, hBnd⟩ := ih (bIdx + 1) (faceCursor + cnt) (some (faceCursor, cnt, 0)) hNextInv
            have hLow := loop_lower_bound rest visMask gapThreshold (bIdx + 1) (faceCursor + cnt)
              (some (faceCursor, cnt, 0)) hNextInv
            simp only at hLow
            have hHeadSep : SeparatedRanges gapThreshold
                (⟨rs, rf⟩ :: emitBucketDrawsLoop rest visMask gapThreshold (bIdx + 1) (faceCursor + cnt)
                  (some (faceCursor, cnt, 0))) := by
              refine SeparatedRanges.cons ⟨rs, rf⟩ _ hInv.1 ?_ hSep
              dsimp
              exact allAfter_mono (by omega) hLow
            refine ⟨hHeadSep, ?_⟩
            intro r hr
            simp only [List.mem_cons] at hr
            rcases hr with rfl | hTail
            · dsimp [listSum]; omega
            · have := hBnd r hTail; simp [listSum]; omega
      · have hVisF : ((visMask &&& (1 <<< bIdx)) != 0) = false := by
          exact Bool.eq_false_iff.mpr hVis
        simp only [hVisF, Bool.false_eq_true, ↓reduceIte]
        cases active with
        | none =>
          obtain ⟨hSep, hBnd⟩ := ih (bIdx + 1) (faceCursor + cnt) none trivial
          refine ⟨hSep, ?_⟩
          intro r hr; have := hBnd r hr; simp [listSum]; omega
        | some triple =>
          rcases triple with ⟨rs, rf, gf⟩
          simp only [ActiveInv] at hInv
          obtain ⟨hSep, hBnd⟩ := ih (bIdx + 1) (faceCursor + cnt) (some (rs, rf, gf + cnt))
            (by simp [ActiveInv]; omega)
          refine ⟨hSep, ?_⟩
          intro r hr; have := hBnd r hr; simp [listSum]; omega

theorem emitBucketDraws_separated_and_bounded
    (bucketCounts : List Nat) (visMask gapThreshold : Nat) :
    SeparatedRanges gapThreshold (emitBucketDraws bucketCounts visMask gapThreshold) ∧
    (∀ r ∈ emitBucketDraws bucketCounts visMask gapThreshold,
      r.startFace + r.faceCount ≤ listSum bucketCounts) := by
  have := loop_separated_and_bounded bucketCounts visMask gapThreshold 0 0 none trivial
  simpa [emitBucketDraws] using this

/--
  No face index is ever covered by two distinct emitted DrawRanges (zero duplicate draws).
-/
theorem separated_no_duplicate_draw
    {gapThreshold f : Nat} {rs : List DrawRange}
    (hSep : SeparatedRanges gapThreshold rs) :
    ∀ r1 ∈ rs, ∀ r2 ∈ rs, r1.contains f → r2.contains f → r1 = r2 := by
  induction hSep with
  | nil => intro r1 h1; simp at h1
  | cons r tail hPos hAfter _ ih =>
    intro r1 h1 r2 h2 hf1 hf2
    simp only [List.mem_cons] at h1 h2
    unfold DrawRange.contains at hf1 hf2
    rcases h1 with rfl | h1t <;> rcases h2 with rfl | h2t
    · rfl
    · have := hAfter r2 h2t; omega
    · have := hAfter r1 h1t; omega
    · exact ih r1 h1t r2 h2t hf1 hf2

private theorem loop_covers_active
    (counts : List Nat) (visMask gapThreshold bIdx faceCursor : Nat)
    (rs rf gf f : Nat)
    (hInv : ActiveInv faceCursor (some (rs, rf, gf)))
    (hf : rs ≤ f ∧ f < rs + rf) :
    ∃ r ∈ emitBucketDrawsLoop counts visMask gapThreshold bIdx faceCursor (some (rs, rf, gf)),
      r.contains f := by
  induction counts generalizing bIdx faceCursor rs rf gf with
  | nil =>
    refine ⟨⟨rs, rf⟩, by simp [emitBucketDrawsLoop], hf⟩
  | cons cnt rest ih =>
    unfold emitBucketDrawsLoop
    simp only [ActiveInv] at hInv
    by_cases hZero : cnt = 0
    · simp only [hZero, ↓reduceIte]
      exact ih (bIdx + 1) faceCursor rs rf gf hInv hf
    · simp only [hZero, ↓reduceIte]
      by_cases hVis : ((visMask &&& (1 <<< bIdx)) != 0) = true
      · simp only [hVis, ↓reduceIte]
        by_cases hGap : gf ≤ gapThreshold
        · simp only [hGap, ↓reduceIte]
          exact ih (bIdx + 1) (faceCursor + cnt) rs (rf + gf + cnt) 0
            (by simp [ActiveInv]; omega) (by omega)
        · simp only [hGap, ↓reduceIte]
          exact ⟨⟨rs, rf⟩, by simp, hf⟩
      · have hVisF : ((visMask &&& (1 <<< bIdx)) != 0) = false := by
          exact Bool.eq_false_iff.mpr hVis
        simp only [hVisF, Bool.false_eq_true, ↓reduceIte]
        exact ih (bIdx + 1) (faceCursor + cnt) rs rf (gf + cnt)
          (by simp [ActiveInv]; omega) hf

def IsVisibleFaceInList : List Nat → Nat → Nat → Nat → Nat → Prop
  | [], _, _, _, _ => False
  | cnt :: rest, visMask, bIdx, cursor, f =>
    (((visMask &&& (1 <<< bIdx)) != 0) = true ∧ cursor ≤ f ∧ f < cursor + cnt) ∨
    IsVisibleFaceInList rest visMask (bIdx + 1) (cursor + cnt) f

private theorem loop_covers_visible
    (counts : List Nat) (visMask gapThreshold bIdx faceCursor f : Nat)
    (active : Option (Nat × Nat × Nat))
    (hInv : ActiveInv faceCursor active)
    (hVisFace : IsVisibleFaceInList counts visMask bIdx faceCursor f) :
    ∃ r ∈ emitBucketDrawsLoop counts visMask gapThreshold bIdx faceCursor active,
      r.contains f := by
  induction counts generalizing bIdx faceCursor active with
  | nil => simp [IsVisibleFaceInList] at hVisFace
  | cons cnt rest ih =>
    simp only [IsVisibleFaceInList] at hVisFace
    unfold emitBucketDrawsLoop
    by_cases hZero : cnt = 0
    · simp only [hZero, ↓reduceIte]
      rcases hVisFace with ⟨_, h1, h2⟩ | hRest
      · omega
      · simpa [hZero] using ih (bIdx + 1) faceCursor active hInv (by simpa [hZero] using hRest)
    · simp only [hZero, ↓reduceIte]
      rcases hVisFace with ⟨hVis, hfLo, hfHi⟩ | hRest
      · simp only [hVis, ↓reduceIte]
        cases active with
        | none =>
          exact loop_covers_active rest visMask gapThreshold (bIdx + 1) (faceCursor + cnt)
            faceCursor cnt 0 f (by simp [ActiveInv]; omega) ⟨hfLo, hfHi⟩
        | some triple =>
          rcases triple with ⟨rs, rf, gf⟩
          simp only [ActiveInv] at hInv
          by_cases hGap : gf ≤ gapThreshold
          · simp only [hGap, ↓reduceIte]
            exact loop_covers_active rest visMask gapThreshold (bIdx + 1) (faceCursor + cnt)
              rs (rf + gf + cnt) 0 f (by simp [ActiveInv]; omega) (by omega)
          · simp only [hGap, ↓reduceIte]
            obtain ⟨r, hrMem, hrCont⟩ := loop_covers_active rest visMask gapThreshold (bIdx + 1)
              (faceCursor + cnt) faceCursor cnt 0 f (by simp [ActiveInv]; omega) ⟨hfLo, hfHi⟩
            exact ⟨r, List.mem_cons_of_mem _ hrMem, hrCont⟩
      · by_cases hVis : ((visMask &&& (1 <<< bIdx)) != 0) = true
        · simp only [hVis, ↓reduceIte]
          cases active with
          | none =>
            exact ih (bIdx + 1) (faceCursor + cnt) (some (faceCursor, cnt, 0))
              (by simp [ActiveInv]; omega) hRest
          | some triple =>
            rcases triple with ⟨rs, rf, gf⟩
            simp only [ActiveInv] at hInv
            by_cases hGap : gf ≤ gapThreshold
            · simp only [hGap, ↓reduceIte]
              exact ih (bIdx + 1) (faceCursor + cnt) (some (rs, rf + gf + cnt, 0))
                (by simp [ActiveInv]; omega) hRest
            · simp only [hGap, ↓reduceIte]
              obtain ⟨r, hrMem, hrCont⟩ := ih (bIdx + 1) (faceCursor + cnt)
                (some (faceCursor, cnt, 0)) (by simp [ActiveInv]; omega) hRest
              exact ⟨r, List.mem_cons_of_mem _ hrMem, hrCont⟩
        · have hVisF : ((visMask &&& (1 <<< bIdx)) != 0) = false := by
            exact Bool.eq_false_iff.mpr hVis
          simp only [hVisF, Bool.false_eq_true, ↓reduceIte]
          cases active with
          | none =>
            exact ih (bIdx + 1) (faceCursor + cnt) none trivial hRest
          | some triple =>
            rcases triple with ⟨rs, rf, gf⟩
            simp only [ActiveInv] at hInv
            exact ih (bIdx + 1) (faceCursor + cnt) (some (rs, rf, gf + cnt))
              (by simp [ActiveInv]; omega) hRest

/--
  Gap-Merge Conservative Coverage Theorem:
  100% of face indices belonging to visible buckets in `bucketCounts` are covered by
  `emitBucketDraws bucketCounts visMask gapThreshold`, and each face index is covered
  by at most one `DrawRange`.
-/
theorem emitBucketDraws_covers_all_visible_faces
    (bucketCounts : List Nat) (visMask gapThreshold f : Nat)
    (hVis : IsVisibleFaceInList bucketCounts visMask 0 0 f) :
    ∃ r ∈ emitBucketDraws bucketCounts visMask gapThreshold, r.contains f :=
  loop_covers_visible bucketCounts visMask gapThreshold 0 0 f none trivial hVis

theorem emitBucketDraws_unique_draw_per_visible_face
    (bucketCounts : List Nat) (visMask gapThreshold f : Nat) :
    ∀ r1 ∈ emitBucketDraws bucketCounts visMask gapThreshold,
    ∀ r2 ∈ emitBucketDraws bucketCounts visMask gapThreshold,
      r1.contains f → r2.contains f → r1 = r2 :=
  separated_no_duplicate_draw (emitBucketDraws_separated_and_bounded bucketCounts visMask gapThreshold).1

-- Minimal RFC-8259 JSON emitter for test vector generation (avoids importing `Lean` compiler).
private def jsonInt (n : Int) : String := toString n
private def jsonNat (n : Nat) : String := toString n
private def jsonArr (xs : List String) : String := "[" ++ String.intercalate "," xs ++ "]"
private def jsonObj (kvs : List (String × String)) : String :=
  "{" ++ String.intercalate "," (kvs.map fun (k, v) => "\"" ++ k ++ "\":" ++ v) ++ "}"

private def encodeVisCase (camSec sec : Vec3i) : String :=
  jsonObj [
    ("camSecX", jsonInt camSec.x),
    ("camSecY", jsonInt camSec.y),
    ("camSecZ", jsonInt camSec.z),
    ("secX", jsonInt sec.x),
    ("secY", jsonInt sec.y),
    ("secZ", jsonInt sec.z),
    ("visMask", jsonNat (computeVisMask camSec sec))
  ]

private def encodeGapCase (counts : List Nat) (visMask gapThreshold : Nat) : String :=
  let ranges := emitBucketDraws counts visMask gapThreshold
  let maxIndices := ranges.foldl (fun acc r => max acc (r.faceCount * 6)) 0
  jsonObj [
    ("bucketCounts", jsonArr (counts.map jsonNat)),
    ("visMask", jsonNat visMask),
    ("gapThreshold", jsonNat gapThreshold),
    ("maxIndices", jsonNat maxIndices),
    ("draws", jsonArr (ranges.map fun r =>
      jsonObj [
        ("startFace", jsonNat r.startFace),
        ("faceCount", jsonNat r.faceCount),
        ("indexCount", jsonNat (r.faceCount * 6)),
        ("baseVertex", jsonNat (r.startFace * 4))
      ]))
  ]

private def visTestCoords : List Int := [-2, 0, 2]

private def visCases : List String :=
  visTestCoords.flatMap fun cx =>
    visTestCoords.flatMap fun cy =>
      visTestCoords.map fun cz =>
        encodeVisCase ⟨cx, cy, cz⟩ ⟨0, 0, 0⟩

private def gapCases : List String := [
  encodeGapCase [4, 8, 12, 6, 10, 5, 7] 0xFF 16,
  encodeGapCase [0, 8, 12, 6, 10, 5, 7] 129 16,
  encodeGapCase [5, 16, 7, 17, 9, 0, 4] (129 ||| 4 ||| 16 ||| 64) 16,
  encodeGapCase [5, 16, 7, 17, 9, 0, 4] (129 ||| 4 ||| 16 ||| 64) 0,
  encodeGapCase [10, 5, 8, 4, 6, 3, 12] (129 ||| 8 ||| 64) 16,
  encodeGapCase [0, 0, 0, 0, 0, 0, 0] 129 16,
  encodeGapCase [3, 20, 0, 5, 8, 9, 11] (129 ||| 8 ||| 32) 16
]

end BucketCulling

def main : IO Unit := do
  let payload := BucketCulling.jsonObj [
    ("visMaskCases", BucketCulling.jsonArr BucketCulling.visCases),
    ("gapMergeCases", BucketCulling.jsonArr BucketCulling.gapCases)
  ]
  IO.println payload
