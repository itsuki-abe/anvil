/-
  Formal proofs for Anvil's packed spatial & discrete indexing structures:
    1. `SectionPos.asLong` 64-bit signed interval packing (`broadphase.zig`):
       round-trip bit extraction, signed `i64` interval bounds
       `pack(x0, 0, 0) <=_s pack(x, y, z) <=_s pack(x1, -1, -1)`, contiguous
       carry across X boundaries, and `MAX_SECTION_X = 2097150` margin safety.
    2. `AnvilCompactNeighborTable` mixed-radix state lookup bijection:
       exact equivalence of signed Java offset arithmetic, range preservation,
       target property update, and invariance of all lower/higher radix digits.
    3. `AnvilTrackedBoundsList` 64-bit 8x8 HUD/screen tile-mask filter:
       bit-exact 32-bit Java two's-complement proof across all $2^{256}$ pairs
       of `[left, top, right, bottom)` `int` rectangles (negative, clamped,
       extreme `INT_MIN`/`INT_MAX`, and degenerate) that intersecting bounds
       never produce a zero mask intersection.
-/
import Std.Tactic.BVDecide

namespace SpatialPacking

def MIN_SECTION_X : BitVec 32 := -2097152#32
def MAX_SECTION_X : BitVec 32 := 2097150#32
def MAX_SIGNED_22 : BitVec 32 := 2097151#32
def MIN_SECTION_Z : BitVec 32 := -2097152#32
def MAX_SECTION_Z : BitVec 32 := 2097151#32
def MIN_SECTION_Y : BitVec 32 := -524288#32
def MAX_SECTION_Y : BitVec 32 := 524287#32

def packSectionPos (x y z : BitVec 32) : BitVec 64 :=
  (((x.signExtend 64) &&& 0x3FFFFF#64) <<< 42) |||
  (((z.signExtend 64) &&& 0x3FFFFF#64) <<< 20) |||
  ((y.signExtend 64) &&& 0xFFFFF#64)

def unpackSectionX (key : BitVec 64) : BitVec 32 :=
  (key.sshiftRight 42).truncate 32

def unpackSectionZ (key : BitVec 64) : BitVec 32 :=
  ((key <<< 22).sshiftRight 42).truncate 32

def unpackSectionY (key : BitVec 64) : BitVec 32 :=
  ((key <<< 44).sshiftRight 44).truncate 32

theorem sectionPos_roundtrip
    (x y z : BitVec 32)
    (hxLo : MIN_SECTION_X.sle x = true) (hxHi : x.sle MAX_SIGNED_22 = true)
    (hyLo : MIN_SECTION_Y.sle y = true) (hyHi : y.sle MAX_SECTION_Y = true)
    (hzLo : MIN_SECTION_Z.sle z = true) (hzHi : z.sle MAX_SECTION_Z = true) :
    unpackSectionX (packSectionPos x y z) = x ∧
    unpackSectionY (packSectionPos x y z) = y ∧
    unpackSectionZ (packSectionPos x y z) = z := by
  unfold MIN_SECTION_X MAX_SIGNED_22 MIN_SECTION_Y MAX_SECTION_Y MIN_SECTION_Z MAX_SECTION_Z at *
  unfold packSectionPos unpackSectionX unpackSectionY unpackSectionZ
  bv_decide

theorem sectionPos_signed_interval_lower
    (x0 x y z : BitVec 32)
    (hx0Lo : MIN_SECTION_X.sle x0 = true)
    (hle : x0.sle x = true)
    (hxHi : x.sle MAX_SIGNED_22 = true) :
    (packSectionPos x0 0#32 0#32).sle (packSectionPos x y z) = true := by
  unfold MIN_SECTION_X MAX_SIGNED_22 at *
  unfold packSectionPos
  bv_decide

theorem sectionPos_signed_interval_upper
    (x x1 y z : BitVec 32)
    (hxLo : MIN_SECTION_X.sle x = true)
    (hle : x.sle x1 = true)
    (hx1Hi : x1.sle MAX_SIGNED_22 = true) :
    (packSectionPos x y z).sle (packSectionPos x1 (-1#32) (-1#32)) = true := by
  unfold MIN_SECTION_X MAX_SIGNED_22 at *
  unfold packSectionPos
  bv_decide

theorem sectionPos_x_boundary_contiguous_and_margin_safe
    (x : BitVec 32)
    (hxLo : MIN_SECTION_X.sle x = true)
    (hxHi : x.sle MAX_SECTION_X = true) :
    (x + 1#32).sle MAX_SIGNED_22 = true ∧
    packSectionPos x (-1#32) (-1#32) + 1#64 = packSectionPos (x + 1#32) 0#32 0#32 ∧
    (packSectionPos x (-1#32) (-1#32)).slt (packSectionPos (x + 1#32) 0#32 0#32) = true := by
  unfold MIN_SECTION_X MAX_SECTION_X MAX_SIGNED_22 at *
  unfold packSectionPos
  bv_decide

/-
  Mixed-radix state index transition (`AnvilCompactNeighborTable.lookup`):
    cur = (idx / S) % R
    next = idx + (newVal - cur) * S
-/
def radixDigit (idx stride count : Nat) : Nat :=
  (idx / stride) % count

def neighborLookupNat (idx stride count newVal : Nat) : Nat :=
  idx - ((idx / stride) % count) * stride + newVal * stride

def neighborLookupInt (idx stride count newVal : Int) : Int :=
  idx + (newVal - (idx / stride) % count) * stride

private theorem cur_mul_stride_le (idx stride count : Nat) :
    ((idx / stride) % count) * stride ≤ idx := by
  by_cases hS : stride = 0
  · subst hS; simp
  · have hModLe : (idx / stride) % count ≤ idx / stride := Nat.mod_le _ _
    have hMulLe : ((idx / stride) % count) * stride ≤ (idx / stride) * stride :=
      Nat.mul_le_mul_right stride hModLe
    have hDivLe : (idx / stride) * stride ≤ idx := Nat.div_mul_le_self idx stride
    omega

private theorem div_mul_add_mod (a b : Nat) : (a / b) * b + a % b = a := by
  rw [Nat.mul_comm, Nat.div_add_mod]

private theorem idx_decompose_radix (idx stride count : Nat) :
    idx = ((idx / stride) / count) * (count * stride) +
          ((idx / stride) % count) * stride +
          (idx % stride) := by
  have h1 : (idx / stride) * stride + idx % stride = idx := div_mul_add_mod idx stride
  have h2 : ((idx / stride) / count) * count + (idx / stride) % count = idx / stride :=
    div_mul_add_mod (idx / stride) count
  have h3 : (((idx / stride) / count) * count + (idx / stride) % count) * stride =
            (idx / stride) * stride := by rw [h2]
  rw [Nat.add_mul, Nat.mul_assoc] at h3
  omega

private theorem neighbor_canonical_form
    (idx stride count newVal : Nat) :
    neighborLookupNat idx stride count newVal =
      (((idx / stride) / count) * count + newVal) * stride + (idx % stride) := by
  unfold neighborLookupNat
  have hDec := idx_decompose_radix idx stride count
  have hExpand :
      (((idx / stride) / count) * count + newVal) * stride =
      ((idx / stride) / count) * (count * stride) + newVal * stride := by
    rw [Nat.add_mul, Nat.mul_assoc]
  omega

theorem neighborLookup_int_matches_nat
    (idx stride count newVal : Nat) :
    (neighborLookupNat idx stride count newVal : Int) =
      neighborLookupInt (idx : Int) (stride : Int) (count : Int) (newVal : Int) := by
  unfold neighborLookupNat neighborLookupInt
  have hLe : ((idx / stride) % count) * stride ≤ idx := cur_mul_stride_le idx stride count
  have hDiv : ((idx : Int) / (stride : Int)) % (count : Int) = (((idx / stride) % count : Nat) : Int) := rfl
  rw [hDiv]
  have hSub : ((idx - ((idx / stride) % count) * stride + newVal * stride : Nat) : Int) =
              (idx : Int) - ((((idx / stride) % count) * stride : Nat) : Int) + ((newVal * stride : Nat) : Int) := by
    omega
  have hMul1 : ((((idx / stride) % count) * stride : Nat) : Int) =
               (((idx / stride) % count : Nat) : Int) * (stride : Int) :=
    Int.ofNat_mul ((idx / stride) % count) stride
  have hMul2 : ((newVal * stride : Nat) : Int) = (newVal : Int) * (stride : Int) :=
    Int.ofNat_mul newVal stride
  rw [hSub, hMul1, hMul2, Int.sub_mul]
  omega

theorem neighborLookup_in_bounds
    (idx stride count highProd newVal : Nat)
    (hS : 0 < stride)
    (hIdx : idx < highProd * (count * stride))
    (hNew : newVal < count) :
    neighborLookupNat idx stride count newVal < highProd * (count * stride) := by
  rw [neighbor_canonical_form idx stride count newVal]
  have hRem : idx % stride < stride := Nat.mod_lt idx hS
  have hHigh : (idx / stride) / count < highProd := by
    rw [Nat.div_div_eq_div_mul]
    exact Nat.div_lt_of_lt_mul (by simpa [Nat.mul_comm, Nat.mul_left_comm, Nat.mul_assoc] using hIdx)
  have hCoeff : ((idx / stride) / count) * count + newVal + 1 ≤ highProd * count := by
    have h1 : ((idx / stride) / count) + 1 ≤ highProd := by omega
    have h2 : (((idx / stride) / count) + 1) * count ≤ highProd * count :=
      Nat.mul_le_mul_right count h1
    rw [Nat.add_mul, Nat.one_mul] at h2
    omega
  have hMul : ((((idx / stride) / count) * count + newVal) + 1) * stride ≤ (highProd * count) * stride :=
    Nat.mul_le_mul_right stride hCoeff
  rw [Nat.add_mul, Nat.one_mul, Nat.mul_assoc] at hMul
  omega

theorem neighborLookup_sets_target_digit
    (idx stride count newVal : Nat)
    (hS : 0 < stride) (hNew : newVal < count) :
    radixDigit (neighborLookupNat idx stride count newVal) stride count = newVal := by
  have hC : 0 < count := by omega
  rw [neighbor_canonical_form idx stride count newVal]
  unfold radixDigit
  have hRem : idx % stride < stride := Nat.mod_lt idx hS
  have hDiv :
      ((((idx / stride) / count) * count + newVal) * stride + idx % stride) / stride =
      ((idx / stride) / count) * count + newVal := by
    rw [Nat.add_comm, Nat.add_mul_div_right _ _ hS, Nat.div_eq_of_lt hRem, Nat.zero_add]
  rw [hDiv, Nat.add_comm, Nat.add_mul_mod_self_right, Nat.mod_eq_of_lt hNew]

theorem neighborLookup_preserves_lower_digit
    (idx stride count newVal subStride subCount mult : Nat)
    (hSubS : 0 < subStride)
    (hFactor : stride = mult * (subCount * subStride)) :
    radixDigit (neighborLookupNat idx stride count newVal) subStride subCount =
      radixDigit idx subStride subCount := by
  by_cases hSubC : subCount = 0
  · subst hSubC; simp [radixDigit] at hFactor ⊢; subst hFactor; simp [neighborLookupNat]
  · by_cases hM : mult = 0
    · subst hM; simp at hFactor; subst hFactor; simp [neighborLookupNat]
    · have hS : 0 < stride := by
        rw [hFactor]
        exact Nat.mul_pos (by omega) (Nat.mul_pos (by omega) hSubS)
      rw [neighbor_canonical_form idx stride count newVal]
      have hDec := idx_decompose_radix idx stride count
      unfold radixDigit
      let qOld := ((idx / stride) / count) * count + (idx / stride) % count
      let qNew := ((idx / stride) / count) * count + newVal
      have hOld : idx = (idx % stride) + (qOld * mult * subCount) * subStride := by
        have : ((idx / stride) / count) * (count * stride) + ((idx / stride) % count) * stride =
               qOld * stride := by
          dsimp [qOld]; rw [Nat.add_mul, Nat.mul_assoc]
        calc
          idx = qOld * stride + idx % stride := by omega
          _ = idx % stride + (qOld * mult * subCount) * subStride := by
            rw [hFactor, Nat.add_comm]; ac_rfl
      have hNewEq :
          qNew * stride + idx % stride = (idx % stride) + (qNew * mult * subCount) * subStride := by
        rw [hFactor, Nat.add_comm]; ac_rfl
      rw [hNewEq, Nat.add_mul_div_right _ _ hSubS, Nat.mul_comm (qNew * mult) subCount,
          Nat.add_mul_mod_self_left]
      conv => rhs; rw [hOld, Nat.add_mul_div_right _ _ hSubS,
                       Nat.mul_comm (qOld * mult) subCount, Nat.add_mul_mod_self_left]

theorem neighborLookup_preserves_higher_digit
    (idx stride count newVal hiStride hiCount mult : Nat)
    (hS : 0 < stride) (hNew : newVal < count)
    (hFactor : hiStride = mult * (count * stride)) :
    radixDigit (neighborLookupNat idx stride count newVal) hiStride hiCount =
      radixDigit idx hiStride hiCount := by
  have hC : 0 < count := by omega
  unfold radixDigit
  congr 1
  rw [neighbor_canonical_form idx stride count newVal, hFactor]
  have hRem : idx % stride < stride := Nat.mod_lt idx hS
  have hDivNew :
      ((((idx / stride) / count) * count + newVal) * stride + idx % stride) /
        (mult * (count * stride)) =
      ((idx / stride) / count) / mult := by
    have hStep1 :
        ((((idx / stride) / count) * count + newVal) * stride + idx % stride) / stride =
        ((idx / stride) / count) * count + newVal := by
      rw [Nat.add_comm, Nat.add_mul_div_right _ _ hS, Nat.div_eq_of_lt hRem, Nat.zero_add]
    have hStep2 :
        (((idx / stride) / count) * count + newVal) / count = (idx / stride) / count := by
      rw [Nat.add_comm, Nat.add_mul_div_right _ _ hC, Nat.div_eq_of_lt hNew, Nat.zero_add]
    have hComm : mult * (count * stride) = stride * count * mult := by ac_rfl
    rw [hComm, ← Nat.div_div_eq_div_mul, ← Nat.div_div_eq_div_mul, hStep1, hStep2]
  have hDivOld : idx / (mult * (count * stride)) = ((idx / stride) / count) / mult := by
    have hComm : mult * (count * stride) = stride * count * mult := by ac_rfl
    rw [hComm, ← Nat.div_div_eq_div_mul, ← Nat.div_div_eq_div_mul]
  rw [hDivNew, hDivOld]

theorem neighborLookup_idempotent_current
    (idx stride count : Nat) :
    neighborLookupNat idx stride count (radixDigit idx stride count) = idx := by
  unfold neighborLookupNat radixDigit
  have := cur_mul_stride_le idx stride count
  omega

/-
  `AnvilTrackedBoundsList.computeTileMask` over signed 32-bit two's-complement ints
  producing a 64-bit `8 x 8` screen-tile mask (128x128 px per tile over `[0, 1024)^2`,
  clamped at edges).
-/
def clampTileCoord (v : BitVec 32) : BitVec 64 :=
  if v.slt 0#32 then 0#64
  else if (7#32).slt v then 7#64
  else v.zeroExtend 64

def computeTileMask (left top right bottom : BitVec 32) : BitVec 64 :=
  if right.sle left || bottom.sle top then
    -1#64
  else
    let x0 := clampTileCoord (left.sshiftRight 7)
    let x1 := clampTileCoord ((right - 1#32).sshiftRight 7)
    let y0 := clampTileCoord (top.sshiftRight 7)
    let y1 := clampTileCoord ((bottom - 1#32).sshiftRight 7)
    let rowBits := ((1#64 <<< (x1 - x0 + 1#64)) - 1#64) <<< x0
    (if y0.ule 0#64 && (0#64).ule y1 then rowBits <<< 0#64 else 0#64) |||
    (if y0.ule 1#64 && (1#64).ule y1 then rowBits <<< 8#64 else 0#64) |||
    (if y0.ule 2#64 && (2#64).ule y1 then rowBits <<< 16#64 else 0#64) |||
    (if y0.ule 3#64 && (3#64).ule y1 then rowBits <<< 24#64 else 0#64) |||
    (if y0.ule 4#64 && (4#64).ule y1 then rowBits <<< 32#64 else 0#64) |||
    (if y0.ule 5#64 && (5#64).ule y1 then rowBits <<< 40#64 else 0#64) |||
    (if y0.ule 6#64 && (6#64).ule y1 then rowBits <<< 48#64 else 0#64) |||
    (if y0.ule 7#64 && (7#64).ule y1 then rowBits <<< 56#64 else 0#64)

theorem tileMask_degenerate_all_ones
    (left top right bottom : BitVec 32)
    (hDeg : (right.sle left || bottom.sle top) = true) :
    computeTileMask left top right bottom = -1#64 := by
  unfold computeTileMask
  simp [hDeg]

theorem tileMask_valid_nonempty_nonzero
    (left top right bottom : BitVec 32) :
    computeTileMask left top right bottom ≠ 0#64 := by
  unfold computeTileMask clampTileCoord
  bv_decide

/--
  64-bit 8x8 Tile Mask Intersection Soundness:
  Across ALL signed 32-bit coordinates (negative, clamped >1024, `INT_MIN`/`INT_MAX`,
  and degenerate), if `[l1, t1, r1, b1)` and `[l2, t2, r2, b2)` overlap on X and Y
  (`l1 < r2`, `l2 < r1`, `t1 < b2`, `t2 < b1`), their 64-bit tile masks ALWAYS share
  at least one set bit (`(mask1 &&& mask2) ≠ 0`). Zero false-negative culls can occur.
-/
theorem tileMask_intersection_sound
    (l1 t1 r1 b1 l2 t2 r2 b2 : BitVec 32)
    (hx1 : l1.slt r2 = true)
    (hx2 : l2.slt r1 = true)
    (hy1 : t1.slt b2 = true)
    (hy2 : t2.slt b1 = true) :
    (computeTileMask l1 t1 r1 b1 &&& computeTileMask l2 t2 r2 b2) ≠ 0#64 := by
  unfold computeTileMask clampTileCoord
  bv_decide

-- Minimal RFC-8259 JSON emitter for parity test vector generation.
private def jsonInt (n : Int) : String := toString n
private def jsonNat (n : Nat) : String := toString n
private def jsonBool (b : Bool) : String := if b then "true" else "false"
private def jsonArr (xs : List String) : String := "[" ++ String.intercalate "," xs ++ "]"
private def jsonObj (kvs : List (String × String)) : String :=
  "{" ++ String.intercalate "," (kvs.map fun (k, v) => "\"" ++ k ++ "\":" ++ v) ++ "}"

private def encodeSectionPosCase (x y z : Int) : String :=
  let bx := BitVec.ofInt 32 x
  let by_ := BitVec.ofInt 32 y
  let bz := BitVec.ofInt 32 z
  let packed := packSectionPos bx by_ bz
  let lo := packSectionPos bx 0#32 0#32
  let hi := packSectionPos bx (-1#32) (-1#32)
  jsonObj [
    ("x", jsonInt x),
    ("y", jsonInt y),
    ("z", jsonInt z),
    ("packed", jsonInt packed.toInt),
    ("intervalLow", jsonInt lo.toInt),
    ("intervalHigh", jsonInt hi.toInt),
    ("unpackX", jsonInt (unpackSectionX packed).toInt),
    ("unpackY", jsonInt (unpackSectionY packed).toInt),
    ("unpackZ", jsonInt (unpackSectionZ packed).toInt)
  ]

private def computeStrides : List Nat → List Nat
  | [] => []
  | _ :: rest =>
    let tailProd := rest.foldl (· * ·) 1
    tailProd :: computeStrides rest

private def encodeNeighborCase (counts : List Nat) (stateIdx propIdx newVal : Nat) : String :=
  let strides := computeStrides counts
  let stride := strides.getD propIdx 1
  let count := counts.getD propIdx 1
  let targetIdx := neighborLookupNat stateIdx stride count newVal
  jsonObj [
    ("counts", jsonArr (counts.map jsonNat)),
    ("strides", jsonArr (strides.map jsonNat)),
    ("stateIndex", jsonNat stateIdx),
    ("propIndex", jsonNat propIdx),
    ("newValueIndex", jsonNat newVal),
    ("expectedIndex", jsonNat targetIdx)
  ]

private def encodeTileMaskCase (l1 t1 r1 b1 l2 t2 r2 b2 : Int) : String :=
  let bl1 := BitVec.ofInt 32 l1
  let bt1 := BitVec.ofInt 32 t1
  let br1 := BitVec.ofInt 32 r1
  let bb1 := BitVec.ofInt 32 b1
  let bl2 := BitVec.ofInt 32 l2
  let bt2 := BitVec.ofInt 32 t2
  let br2 := BitVec.ofInt 32 r2
  let bb2 := BitVec.ofInt 32 b2
  let m1 := computeTileMask bl1 bt1 br1 bb1
  let m2 := computeTileMask bl2 bt2 br2 bb2
  let intersects := bl1.slt br2 && bl2.slt br1 && bt1.slt bb2 && bt2.slt bb1
  jsonObj [
    ("rect1", jsonArr [jsonInt l1, jsonInt t1, jsonInt r1, jsonInt b1]),
    ("rect2", jsonArr [jsonInt l2, jsonInt t2, jsonInt r2, jsonInt b2]),
    ("mask1", jsonInt m1.toInt),
    ("mask2", jsonInt m2.toInt),
    ("masksOverlap", jsonBool ((m1 &&& m2) != 0#64)),
    ("rectsIntersect", jsonBool intersects)
  ]

private def sectionPosCases : List String := [
  encodeSectionPosCase (-2097152) (-524288) (-2097152),
  encodeSectionPosCase (-2097152) 0 2097151,
  encodeSectionPosCase (-1) (-1) (-1),
  encodeSectionPosCase (-1) 0 0,
  encodeSectionPosCase 0 (-524288) (-2097152),
  encodeSectionPosCase 0 0 0,
  encodeSectionPosCase 0 524287 2097151,
  encodeSectionPosCase 1 0 0,
  encodeSectionPosCase 2097150 (-524288) (-2097152),
  encodeSectionPosCase 2097150 524287 2097151,
  encodeSectionPosCase 2097151 (-1) (-1)
]

private def neighborCases : List String := [
  encodeNeighborCase [3, 3, 3, 3, 16] 0 0 2,
  encodeNeighborCase [3, 3, 3, 3, 16] 0 4 15,
  encodeNeighborCase [3, 3, 3, 3, 16] 1295 0 0,
  encodeNeighborCase [3, 3, 3, 3, 16] 1295 2 1,
  encodeNeighborCase [3, 3, 3, 3, 16] 743 3 2,
  encodeNeighborCase [2, 6, 4, 2] 0 1 5,
  encodeNeighborCase [2, 6, 4, 2] 95 2 0,
  encodeNeighborCase [2, 6, 4, 2] 53 0 1
]

private def tileMaskCases : List String := [
  encodeTileMaskCase 0 0 128 128 127 127 256 256,
  encodeTileMaskCase 0 0 128 128 128 128 256 256,
  encodeTileMaskCase (-300) (-200) (-10) (-5) (-50) (-40) 20 30,
  encodeTileMaskCase 1100 900 1400 1200 1250 1050 1600 1500,
  encodeTileMaskCase 10 10 10 20 5 5 15 15,
  encodeTileMaskCase 0 0 1024 1024 512 512 513 513,
  encodeTileMaskCase (-2147483648) (-2147483648) 2147483647 2147483647 0 0 1 1,
  encodeTileMaskCase 0 0 64 64 700 700 800 800
]

end SpatialPacking

def main : IO Unit := do
  let payload := SpatialPacking.jsonObj [
    ("sectionPosCases", SpatialPacking.jsonArr SpatialPacking.sectionPosCases),
    ("neighborTableCases", SpatialPacking.jsonArr SpatialPacking.neighborCases),
    ("tileMaskCases", SpatialPacking.jsonArr SpatialPacking.tileMaskCases)
  ]
  IO.println payload
