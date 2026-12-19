import Std.Tactic.BVDecide

namespace Phase6Kernels

structure SectionCounts where
  nonEmpty : Nat
  fluid : Nat
  tickingBlock : Nat
  tickingFluid : Nat
  deriving Repr, DecidableEq

structure BlockProps where
  isNonEmpty : Bool
  isFluid : Bool
  isTickingBlock : Bool
  isTickingFluid : Bool
  deriving Repr, DecidableEq

def addProps (c : SectionCounts) (p : BlockProps) : SectionCounts :=
  { nonEmpty := c.nonEmpty + (if p.isNonEmpty then 1 else 0)
  , fluid := c.fluid + (if p.isFluid then 1 else 0)
  , tickingBlock := c.tickingBlock + (if p.isTickingBlock then 1 else 0)
  , tickingFluid := c.tickingFluid + (if p.isTickingFluid then 1 else 0) }

def subProps (c : SectionCounts) (p : BlockProps) : SectionCounts :=
  { nonEmpty := c.nonEmpty - (if p.isNonEmpty then 1 else 0)
  , fluid := c.fluid - (if p.isFluid then 1 else 0)
  , tickingBlock := c.tickingBlock - (if p.isTickingBlock then 1 else 0)
  , tickingFluid := c.tickingFluid - (if p.isTickingFluid then 1 else 0) }

def recountList : List BlockProps → SectionCounts
  | [] => ⟨0, 0, 0, 0⟩
  | p :: ps => addProps (recountList ps) p

def updateListAt : List BlockProps → Nat → BlockProps → List BlockProps
  | [], _, _ => []
  | _ :: ps, 0, p => p :: ps
  | x :: ps, n + 1, p => x :: updateListAt ps n p

def getListAt : List BlockProps → Nat → Option BlockProps
  | [], _ => none
  | x :: _, 0 => some x
  | _ :: ps, n + 1 => getListAt ps n

theorem getListAt_le_recount (ps : List BlockProps) (i : Nat) (prev : BlockProps)
    (hget : getListAt ps i = some prev) :
    (if prev.isNonEmpty then 1 else 0) ≤ (recountList ps).nonEmpty ∧
    (if prev.isFluid then 1 else 0) ≤ (recountList ps).fluid ∧
    (if prev.isTickingBlock then 1 else 0) ≤ (recountList ps).tickingBlock ∧
    (if prev.isTickingFluid then 1 else 0) ≤ (recountList ps).tickingFluid := by
  induction ps generalizing i with
  | nil => simp [getListAt] at hget
  | cons x xs ih =>
    cases i with
    | zero =>
      simp [getListAt] at hget
      subst hget
      simp [recountList, addProps]
    | succ n =>
      simp [getListAt] at hget
      have h := ih n hget
      simp [recountList, addProps]
      exact ⟨by omega, by omega, by omega, by omega⟩

theorem addProps_subProps_nonEmpty (c : SectionCounts) (p : BlockProps)
    (h : p.isNonEmpty = true → c.nonEmpty ≥ 1) :
    (addProps (subProps c p) p).nonEmpty = c.nonEmpty := by
  simp [addProps, subProps]
  cases hp : p.isNonEmpty <;> simp_all <;> omega

theorem recountList_updateListAt_eq (ps : List BlockProps) (i : Nat) (next prev : BlockProps)
    (hget : getListAt ps i = some prev) :
    recountList (updateListAt ps i next) =
      addProps (subProps (recountList ps) prev) next := by
  induction ps generalizing i with
  | nil => simp [getListAt] at hget
  | cons x xs ih =>
    cases i with
    | zero =>
      simp [getListAt] at hget
      subst hget
      cases hx : recountList xs
      simp [updateListAt, recountList, addProps, subProps, hx]
    | succ n =>
      simp [getListAt] at hget
      have hsub := ih n hget
      have hle := getListAt_le_recount xs n prev hget
      cases hr : recountList xs
      simp [hr] at hle
      simp [updateListAt, recountList, hsub, addProps, subProps, hr]
      exact ⟨by omega, by omega, by omega, by omega⟩

def aquiferIndex (sizeX sizeZ lx ly lz : Nat) : Nat :=
  (ly * sizeZ + lz) * sizeX + lx

theorem aquiferIndex_lt (sizeX sizeY sizeZ lx ly lz : Nat)
    (hx : lx < sizeX) (hy : ly < sizeY) (hz : lz < sizeZ) :
    aquiferIndex sizeX sizeZ lx ly lz < sizeX * sizeY * sizeZ := by
  unfold aquiferIndex
  have h1 : ly * sizeZ + lz < sizeY * sizeZ := by
    have : ly * sizeZ + sizeZ ≤ sizeY * sizeZ := by
      have hsucc : ly + 1 ≤ sizeY := hy
      calc ly * sizeZ + sizeZ = (ly + 1) * sizeZ := by simp [Nat.add_mul]
        _ ≤ sizeY * sizeZ := Nat.mul_le_mul_right sizeZ hsucc
    omega
  have h2 : (ly * sizeZ + lz) * sizeX + lx < (sizeY * sizeZ) * sizeX := by
    have hsucc : ly * sizeZ + lz + 1 ≤ sizeY * sizeZ := h1
    have hmul : (ly * sizeZ + lz) * sizeX + sizeX ≤ (sizeY * sizeZ) * sizeX := by
      calc (ly * sizeZ + lz) * sizeX + sizeX = (ly * sizeZ + lz + 1) * sizeX := by simp [Nat.add_mul]
        _ ≤ (sizeY * sizeZ) * sizeX := Nat.mul_le_mul_right sizeX hsucc
    omega
  calc (ly * sizeZ + lz) * sizeX + lx < (sizeY * sizeZ) * sizeX := h2
    _ = sizeX * sizeY * sizeZ := by rw [Nat.mul_comm, Nat.mul_assoc]

theorem aquiferIndex_injective (sizeX sizeZ lx1 ly1 lz1 lx2 ly2 lz2 : Nat)
    (hx1 : lx1 < sizeX) (hx2 : lx2 < sizeX)
    (hz1 : lz1 < sizeZ) (hz2 : lz2 < sizeZ)
    (heq : aquiferIndex sizeX sizeZ lx1 ly1 lz1 = aquiferIndex sizeX sizeZ lx2 ly2 lz2) :
    lx1 = lx2 ∧ ly1 = ly2 ∧ lz1 = lz2 := by
  unfold aquiferIndex at heq
  have hposX : 0 < sizeX := Nat.lt_of_le_of_lt (Nat.zero_le _) hx1
  have heq' : sizeX * (ly1 * sizeZ + lz1) + lx1 = sizeX * (ly2 * sizeZ + lz2) + lx2 := by
    simpa [Nat.mul_comm] using heq
  have hdivX : (sizeX * (ly1 * sizeZ + lz1) + lx1) / sizeX = (sizeX * (ly2 * sizeZ + lz2) + lx2) / sizeX :=
    congrArg (· / sizeX) heq'
  have hmodX : (sizeX * (ly1 * sizeZ + lz1) + lx1) % sizeX = (sizeX * (ly2 * sizeZ + lz2) + lx2) % sizeX :=
    congrArg (· % sizeX) heq'
  rw [Nat.mul_add_div hposX, Nat.mul_add_div hposX, Nat.div_eq_of_lt hx1, Nat.div_eq_of_lt hx2] at hdivX
  simp at hdivX
  rw [Nat.mul_add_mod, Nat.mul_add_mod, Nat.mod_eq_of_lt hx1, Nat.mod_eq_of_lt hx2] at hmodX
  have hposZ : 0 < sizeZ := Nat.lt_of_le_of_lt (Nat.zero_le _) hz1
  have hdivX' : sizeZ * ly1 + lz1 = sizeZ * ly2 + lz2 := by
    simpa [Nat.mul_comm] using hdivX
  have hdivZ : (sizeZ * ly1 + lz1) / sizeZ = (sizeZ * ly2 + lz2) / sizeZ :=
    congrArg (· / sizeZ) hdivX'
  have hmodZ : (sizeZ * ly1 + lz1) % sizeZ = (sizeZ * ly2 + lz2) % sizeZ :=
    congrArg (· % sizeZ) hdivX'
  rw [Nat.mul_add_div hposZ, Nat.mul_add_div hposZ, Nat.div_eq_of_lt hz1, Nat.div_eq_of_lt hz2] at hdivZ
  simp at hdivZ
  rw [Nat.mul_add_mod, Nat.mul_add_mod, Nat.mod_eq_of_lt hz1, Nat.mod_eq_of_lt hz2] at hmodZ
  exact ⟨hmodX, hdivZ, hmodZ⟩

structure Top4 where
  i1 : Int
  i2 : Int
  i3 : Int
  i4 : Int
  d1 : Int
  d2 : Int
  d3 : Int
  d4 : Int
  deriving Repr, DecidableEq

def Top4.Sorted (t : Top4) : Prop :=
  t.d1 ≤ t.d2 ∧ t.d2 ≤ t.d3 ∧ t.d3 ≤ t.d4

def insertTop4 (t : Top4) (idx dist : Int) : Top4 :=
  if t.d1 ≥ dist then
    ⟨idx, t.i1, t.i2, t.i3, dist, t.d1, t.d2, t.d3⟩
  else if t.d2 ≥ dist then
    ⟨t.i1, idx, t.i2, t.i3, t.d1, dist, t.d2, t.d3⟩
  else if t.d3 ≥ dist then
    ⟨t.i1, t.i2, idx, t.i3, t.d1, t.d2, dist, t.d3⟩
  else if t.d4 ≥ dist then
    ⟨t.i1, t.i2, t.i3, idx, t.d1, t.d2, t.d3, dist⟩
  else
    t

theorem insertTop4_preserves_sorted (t : Top4) (idx dist : Int) (hs : t.Sorted) :
    (insertTop4 t idx dist).Sorted := by
  unfold insertTop4 Top4.Sorted at *
  split
  · dsimp; omega
  · split
    · dsimp; omega
    · split
      · dsimp; omega
      · split
        · dsimp; omega
        · exact hs

def foldTop4 (xs : List (Int × Int)) : Top4 :=
  xs.foldl (fun acc p => insertTop4 acc p.1 p.2)
    ⟨0, 0, 0, 0, 2147483647, 2147483647, 2147483647, 2147483647⟩

theorem foldTop4_sorted (xs : List (Int × Int)) : (foldTop4 xs).Sorted := by
  unfold foldTop4
  have hinit : (⟨0, 0, 0, 0, 2147483647, 2147483647, 2147483647, 2147483647⟩ : Top4).Sorted := by
    simp [Top4.Sorted]
  suffices h : ∀ (acc : Top4) (ys : List (Int × Int)), acc.Sorted →
      (ys.foldl (fun a p => insertTop4 a p.1 p.2) acc).Sorted by
    exact h _ xs hinit
  intro acc ys
  induction ys generalizing acc with
  | nil => intro ha; exact ha
  | cons p ps ih =>
    intro ha
    exact ih (insertTop4 acc p.1 p.2) (insertTop4_preserves_sorted acc p.1 p.2 ha)

def packBlockPos (x y z : BitVec 32) : BitVec 64 :=
  let xl := (x.signExtend 64 &&& 0x3FFFFFF#64) <<< 38
  let zl := (z.signExtend 64 &&& 0x3FFFFFF#64) <<< 12
  let yl := y.signExtend 64 &&& 0xFFF#64
  xl ||| zl ||| yl

def unpackBlockPosX (p : BitVec 64) : BitVec 32 :=
  (p.sshiftRight 38).truncate 32

def unpackBlockPosY (p : BitVec 64) : BitVec 32 :=
  ((p <<< 52).sshiftRight 52).truncate 32

def unpackBlockPosZ (p : BitVec 64) : BitVec 32 :=
  ((p <<< 26).sshiftRight 38).truncate 32

theorem pack_unpack_blockpos_x (x y z : BitVec 32)
    (hx_lo : BitVec.sle (-33554432#32) x = true)
    (hx_hi : BitVec.sle x 33554431#32 = true) :
    unpackBlockPosX (packBlockPos x y z) = x := by
  unfold unpackBlockPosX packBlockPos
  bv_decide

theorem pack_unpack_blockpos_y (x y z : BitVec 32)
    (hy_lo : BitVec.sle (-2048#32) y = true)
    (hy_hi : BitVec.sle y 2047#32 = true) :
    unpackBlockPosY (packBlockPos x y z) = y := by
  unfold unpackBlockPosY packBlockPos
  bv_decide

theorem pack_unpack_blockpos_z (x y z : BitVec 32)
    (hz_lo : BitVec.sle (-33554432#32) z = true)
    (hz_hi : BitVec.sle z 33554431#32 = true) :
    unpackBlockPosZ (packBlockPos x y z) = z := by
  unfold unpackBlockPosZ packBlockPos
  bv_decide

def gridX (x : Int) : Int := (x - 5) / 16
def gridY (y : Int) : Int := Int.fdiv (y + 1) 12
def gridZ (z : Int) : Int := (z - 5) / 16

def buildSampleCache : Array (Int × Int × Int) := Id.run do
  let minGX : Int := -2
  let minGY : Int := -6
  let minGZ : Int := -2
  let sx : Int := 4
  let sy : Int := 5
  let sz : Int := 4
  let mut arr : Array (Int × Int × Int) := #[]
  for gy in [0:sy.toNat] do
    for gz in [0:sz.toNat] do
      for gx in [0:sx.toNat] do
        let wx : Int := minGX + gx
        let wy : Int := minGY + gy
        let wz : Int := minGZ + gz
        let px := wx * 16 + ((gx * 3 + 1) % 10)
        let py := wy * 12 + ((gy * 5 + 2) % 9)
        let pz := wz * 16 + ((gz * 7 + 3) % 10)
        arr := arr.push (px, py, pz)
  return arr

def packPosInt (x y z : Int) : Int :=
  let xb := BitVec.ofInt 32 x
  let yb := BitVec.ofInt 32 y
  let zb := BitVec.ofInt 32 z
  (packBlockPos xb yb zb).toInt

def evalQuery (cache : Array (Int × Int × Int)) (x y z : Int) : Top4 := Id.run do
  let minGX : Int := -2
  let minGY : Int := -6
  let minGZ : Int := -2
  let sx : Int := 4
  let sz : Int := 4
  let bx := Int.fdiv (x - 5) 16
  let by_ := Int.fdiv (y + 1) 12
  let bz := Int.fdiv (z - 5) 16
  let mut t : Top4 := ⟨0, 0, 0, 0, 2147483647, 2147483647, 2147483647, 2147483647⟩
  for ox in [0:2] do
    for oy in [0:3] do
      for oz in [0:2] do
        let gx := bx + ox
        let gy := by_ + (oy - 1)
        let gz := bz + oz
        let idx := ((gy - minGY) * sz + (gz - minGZ)) * sx + (gx - minGX)
        let (px, py, pz) := cache[idx.toNat]!
        let dx := px - x
        let dy := py - y
        let dz := pz - z
        let dist := dx * dx + dy * dy + dz * dz
        t := insertTop4 t idx dist
  return t

def intListToJson (xs : List String) : String :=
  "[" ++ String.intercalate "," xs ++ "]"

def main : IO Unit := do
  let cache := buildSampleCache
  let packedJson := intListToJson <| cache.toList.map fun (px, py, pz) =>
    toString (packPosInt px py pz)
  let queries : List (Int × Int × Int) := [
    (-3, -42, 7),
    (0, -40, 0),
    (5, -38, -5),
    (-10, -48, 12),
    (11, -30, 8),
    (-1, -45, -1)
  ]
  let queryJson := intListToJson <| queries.map fun (qx, qy, qz) =>
    let t := evalQuery cache qx qy qz
    s!"\{\"x\":{qx},\"y\":{qy},\"z\":{qz},\"idx1\":{t.i1},\"idx2\":{t.i2},\"idx3\":{t.i3},\"idx4\":{t.i4},\"dist1\":{t.d1},\"dist2\":{t.d2},\"dist3\":{t.d3},\"dist4\":{t.d4}}"
  let posSamples : List (Int × Int × Int) := [
    (0, 0, 0),
    (-1, -1, -1),
    (-30000000, -2048, 30000000),
    (30000000, 2047, -30000000),
    (123456, -64, -654321)
  ]
  let posJson := intListToJson <| posSamples.map fun (px, py, pz) =>
    s!"\{\"x\":{px},\"y\":{py},\"z\":{pz},\"packed\":{packPosInt px py pz}}"
  IO.println s!"\{\"minGridX\":-2,\"minGridY\":-6,\"minGridZ\":-2,\"gridSizeX\":4,\"gridSizeY\":5,\"gridSizeZ\":4,\"cache\":{packedJson},\"queries\":{queryJson},\"blockPos\":{posJson}}"

end Phase6Kernels

def main : IO Unit := Phase6Kernels.main
