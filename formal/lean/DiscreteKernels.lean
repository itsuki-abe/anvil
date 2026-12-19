/-
  Formal proofs for Anvil's discrete arithmetic, network framing, GLSL std140
  reflection, and two-phase block-light lattice kernels:
    1. `div255` magic multiply identity (`quad_packer.zig`):
       `(((a * b) * 0x80808081) >>> 39) == (a * b) / 255` for all `a, b ∈ [0..255]`.
    2. `Varint21` framing round-trip & error classification (`varint21.zig`):
       exact 1/2/3-byte bijection on `[0..2097151]`, `ANVIL_NET_ERR_ZERO_FRAME`,
       `ANVIL_NET_ERR_VARINT_TOO_WIDE`, and `ANVIL_NET_FRAME_INCOMPLETE`.
    3. `std140` uniform offset monotonicity, alignment & interval disjointness
       (`glsl_preprocessor.zig`, `ANVIL_IRIS_BUILTINS_STD140_BYTES = 480`).
    4. Two-phase decrease-then-increase light lattice convergence
       (`block_light_bfs.zig`): unique fixed point on `[0..15]^N` under positive
       attenuation (`opacity >= 1`) and queue-pop-order-independent convergence,
       plus explicit counterexample for `ANVIL_LIGHT_FAULT_SKIP_DECREASE_REQUEUE`.
-/
import Std.Tactic.BVDecide

namespace DiscreteKernels

/-! ## 1. `div255` Magic Multiply Identity -/

def div255MagicNat (prod : Nat) : Nat :=
  (prod * 0x80808081) >>> 39

def div255MagicBv (prod : BitVec 64) : BitVec 64 :=
  (prod * 0x80808081#64) >>> 39

theorem div255_magic_prod_exact (prod : Nat) (hBound : prod ≤ 65025) :
    div255MagicNat prod = prod / 255 := by
  unfold div255MagicNat
  rw [Nat.shiftRight_eq_div_pow]
  have hPow : (2 : Nat) ^ 39 = 549755813888 := by decide
  rw [hPow]
  let q := prod / 255
  let r := prod % 255
  have hDecomp : 255 * q + r = prod := Nat.div_add_mod prod 255
  have hRemLt : r < 255 := Nat.mod_lt prod (by decide)
  have hQuotLe : q ≤ 255 := by omega
  have hRem2 : 127 * q + 2155905153 * r < 549755813888 := by omega
  have hLin : prod * 2155905153 = (127 * q + 2155905153 * r) + q * 549755813888 := by omega
  rw [hLin, Nat.add_mul_div_right _ _ (by decide : 0 < 549755813888), Nat.div_eq_of_lt hRem2, Nat.zero_add]

theorem div255_magic_exact (a b : Nat) (ha : a ≤ 255) (hb : b ≤ 255) :
    div255MagicNat (a * b) = (a * b) / 255 := by
  apply div255_magic_prod_exact
  have : a * b ≤ 255 * 255 := Nat.mul_le_mul ha hb
  omega

theorem div255_magic_bv64_exact (a b : BitVec 64)
    (ha : a.ule 255#64 = true) (hb : b.ule 255#64 = true) :
    div255MagicBv (a * b) = (a * b) / 255#64 := by
  have haN : a.toNat ≤ 255 := by
    simpa [BitVec.ule_iff_toNat_le] using ha
  have hbN : b.toNat ≤ 255 := by
    simpa [BitVec.ule_iff_toNat_le] using hb
  have hProdLt : a.toNat * b.toNat ≤ 65025 := by
    have := Nat.mul_le_mul haN hbN; omega
  apply BitVec.eq_of_toNat_eq
  have hMulNat : (a * b).toNat = a.toNat * b.toNat := by
    rw [BitVec.toNat_mul, Nat.mod_eq_of_lt (by omega)]
  have hConstNat : (0x80808081#64).toNat = 0x80808081 := rfl
  have hLhs : (div255MagicBv (a * b)).toNat = div255MagicNat (a.toNat * b.toNat) := by
    unfold div255MagicBv div255MagicNat
    rw [BitVec.toNat_ushiftRight, BitVec.toNat_mul, hMulNat, hConstNat]
    have hNoOverflow : (a.toNat * b.toNat) * 0x80808081 < 2 ^ 64 := by
      have : (2 : Nat) ^ 64 = 18446744073709551616 := by decide
      omega
    rw [Nat.mod_eq_of_lt hNoOverflow]
  have hRhs : ((a * b) / 255#64).toNat = (a.toNat * b.toNat) / 255 := by
    rw [BitVec.toNat_udiv, hMulNat]
    rfl
  rw [hLhs, hRhs]
  exact div255_magic_exact a.toNat b.toNat haN hbN

/-! ## 2. `Varint21` Framing Round-Trip & Error Classification -/

def MAX_VARINT21 : BitVec 32 := 2097151#32

inductive VarintEncoded where
  | b1 (x0 : BitVec 8)
  | b2 (x0 x1 : BitVec 8)
  | b3 (x0 x1 x2 : BitVec 8)
  deriving DecidableEq, Repr

def VarintEncoded.byteLen : VarintEncoded → BitVec 32
  | .b1 _ => 1#32
  | .b2 _ _ => 2#32
  | .b3 _ _ _ => 3#32

def VarintEncoded.toList : VarintEncoded → List (BitVec 8)
  | .b1 x0 => [x0]
  | .b2 x0 x1 => [x0, x1]
  | .b3 x0 x1 x2 => [x0, x1, x2]

def writeVarint21 (v : BitVec 32) : Option VarintEncoded :=
  if v.ult 128#32 then
    some (.b1 (v.truncate 8))
  else if v.ult 16384#32 then
    some (.b2 (((v &&& 0x7F#32) ||| 0x80#32).truncate 8) ((v >>> 7).truncate 8))
  else if v.ule MAX_VARINT21 then
    some (.b3
      (((v &&& 0x7F#32) ||| 0x80#32).truncate 8)
      ((((v >>> 7) &&& 0x7F#32) ||| 0x80#32).truncate 8)
      ((v >>> 14).truncate 8))
  else
    none

inductive FrameDecodeOutcome where
  | ok (headerBytes payloadLen : BitVec 32)
  | incomplete
  | varintTooWide (consumed : BitVec 32)
  | zeroFrame (headerBytes : BitVec 32)
  deriving DecidableEq, Repr

def FrameDecodeOutcome.pack : FrameDecodeOutcome → BitVec 96
  | .ok hdr len      => (1#96 <<< 64) ||| ((hdr.zeroExtend 96) <<< 32) ||| (len.zeroExtend 96)
  | .incomplete      => (10#96 <<< 64)
  | .varintTooWide c => (11#96 <<< 64) ||| ((c.zeroExtend 96) <<< 32)
  | .zeroFrame hdr   => (12#96 <<< 64) ||| ((hdr.zeroExtend 96) <<< 32)

private def unpackOutcome (w : BitVec 96) : FrameDecodeOutcome :=
  let tag := (w >>> 64).truncate 8
  let hi := (w >>> 32).truncate 32
  let lo := w.truncate 32
  if tag == 10#8 then .incomplete
  else if tag == 11#8 then .varintTooWide hi
  else if tag == 12#8 then .zeroFrame hi
  else .ok hi lo

private theorem pack_ok_fields (hdr len : BitVec 32) :
    let w := (1#96 <<< 64) ||| ((hdr.zeroExtend 96) <<< 32) ||| (len.zeroExtend 96)
    (w >>> 64).truncate 8 = 1#8 ∧ (w >>> 32).truncate 32 = hdr ∧ w.truncate 32 = len := by
  dsimp only; bv_decide

private theorem pack_tagged_fields (tag : BitVec 96) (hi : BitVec 32) :
    let w := (tag <<< 64) ||| ((hi.zeroExtend 96) <<< 32)
    (w >>> 64).truncate 8 = tag.truncate 8 ∧ (w >>> 32).truncate 32 = hi := by
  dsimp only; bv_decide

private theorem unpack_pack_outcome (a : FrameDecodeOutcome) :
    unpackOutcome a.pack = a := by
  cases a with
  | ok hdr len =>
    obtain ⟨hTag, hHi, hLo⟩ := pack_ok_fields hdr len
    unfold unpackOutcome FrameDecodeOutcome.pack; dsimp only
    rw [hTag, hHi, hLo]; rfl
  | incomplete =>
    decide
  | varintTooWide c =>
    obtain ⟨hTag, hHi⟩ := pack_tagged_fields 11#96 c
    unfold unpackOutcome FrameDecodeOutcome.pack; dsimp only
    rw [hTag, hHi]; rfl
  | zeroFrame hdr =>
    obtain ⟨hTag, hHi⟩ := pack_tagged_fields 12#96 hdr
    unfold unpackOutcome FrameDecodeOutcome.pack; dsimp only
    rw [hTag, hHi]; rfl

private theorem outcome_eq_of_pack_eq {a b : FrameDecodeOutcome}
    (h : a.pack = b.pack) : a = b := by
  have := congrArg unpackOutcome h
  simpa only [unpack_pack_outcome] using this

def tryDecodeFrame3
    (peekLen : BitVec 32) (b0 b1 b2 : BitVec 8) (totalReadable : BitVec 32) : FrameDecodeOutcome :=
  if totalReadable == 0#32 || peekLen == 0#32 then
    .incomplete
  else
    let p0 : BitVec 32 := (b0 &&& 0x7F#8).zeroExtend 32
    if (b0 &&& 0x80#8) == 0#8 then
      if p0 == 0#32 then .zeroFrame 1#32
      else if (totalReadable - 1#32).ult p0 then .incomplete
      else .ok 1#32 p0
    else if totalReadable.ult 2#32 || peekLen.ult 2#32 then
      .incomplete
    else
      let p1 : BitVec 32 := p0 ||| (((b1 &&& 0x7F#8).zeroExtend 32) <<< 7)
      if (b1 &&& 0x80#8) == 0#8 then
        if p1 == 0#32 then .zeroFrame 2#32
        else if (totalReadable - 2#32).ult p1 then .incomplete
        else .ok 2#32 p1
      else if totalReadable.ult 3#32 || peekLen.ult 3#32 then
        .incomplete
      else if (b2 &&& 0x80#8) != 0#8 then
        .varintTooWide 3#32
      else
        let p2 : BitVec 32 := p1 ||| (((b2 &&& 0x7F#8).zeroExtend 32) <<< 14)
        if p2 == 0#32 then .zeroFrame 3#32
        else if (totalReadable - 3#32).ult p2 then .incomplete
        else .ok 3#32 p2

private def tryDecodePacked
    (peekLen : BitVec 32) (b0 b1 b2 : BitVec 8) (totalReadable : BitVec 32) : BitVec 96 :=
  if totalReadable == 0#32 || peekLen == 0#32 then
    10#96 <<< 64
  else
    let p0 : BitVec 32 := (b0 &&& 0x7F#8).zeroExtend 32
    if (b0 &&& 0x80#8) == 0#8 then
      if p0 == 0#32 then (12#96 <<< 64) ||| ((1#96) <<< 32)
      else if (totalReadable - 1#32).ult p0 then 10#96 <<< 64
      else (1#96 <<< 64) ||| ((1#96) <<< 32) ||| (p0.zeroExtend 96)
    else if totalReadable.ult 2#32 || peekLen.ult 2#32 then
      10#96 <<< 64
    else
      let p1 : BitVec 32 := p0 ||| (((b1 &&& 0x7F#8).zeroExtend 32) <<< 7)
      if (b1 &&& 0x80#8) == 0#8 then
        if p1 == 0#32 then (12#96 <<< 64) ||| ((2#96) <<< 32)
        else if (totalReadable - 2#32).ult p1 then 10#96 <<< 64
        else (1#96 <<< 64) ||| ((2#96) <<< 32) ||| (p1.zeroExtend 96)
      else if totalReadable.ult 3#32 || peekLen.ult 3#32 then
        10#96 <<< 64
      else if (b2 &&& 0x80#8) != 0#8 then
        (11#96 <<< 64) ||| ((3#96) <<< 32)
      else
        let p2 : BitVec 32 := p1 ||| (((b2 &&& 0x7F#8).zeroExtend 32) <<< 14)
        if p2 == 0#32 then (12#96 <<< 64) ||| ((3#96) <<< 32)
        else if (totalReadable - 3#32).ult p2 then 10#96 <<< 64
        else (1#96 <<< 64) ||| ((3#96) <<< 32) ||| (p2.zeroExtend 96)

private theorem pack_ite (c : Prop) [Decidable c] (a b : FrameDecodeOutcome) :
    (if c then a else b).pack = if c then a.pack else b.pack := by
  split <;> rfl

private theorem tryDecodeFrame3_pack_eq
    (peekLen : BitVec 32) (b0 b1 b2 : BitVec 8) (totalReadable : BitVec 32) :
    (tryDecodeFrame3 peekLen b0 b1 b2 totalReadable).pack =
      tryDecodePacked peekLen b0 b1 b2 totalReadable := by
  unfold tryDecodeFrame3 tryDecodePacked
  dsimp only
  simp only [pack_ite]; rfl

def decodeEncoded (enc : VarintEncoded) (totalReadable : BitVec 32) : FrameDecodeOutcome :=
  match enc with
  | .b1 x0 => tryDecodeFrame3 1#32 x0 0#8 0#8 totalReadable
  | .b2 x0 x1 => tryDecodeFrame3 2#32 x0 x1 0#8 totalReadable
  | .b3 x0 x1 x2 => tryDecodeFrame3 3#32 x0 x1 x2 totalReadable

theorem varint21_above_max_rejected (v : BitVec 32)
    (hWide : MAX_VARINT21.ult v = true) :
    writeVarint21 v = none := by
  unfold MAX_VARINT21 at hWide
  have hAll : v.ult 128#32 = false ∧ v.ult 16384#32 = false ∧ v.ule 2097151#32 = false := by bv_decide
  unfold writeVarint21 MAX_VARINT21
  simp only [hAll.1, hAll.2.1, hAll.2.2, Bool.false_eq_true, ↓reduceIte]

theorem varint21_roundtrip_positive
    (v extra : BitVec 32)
    (hPos : (1#32).ule v = true)
    (hMax : v.ule MAX_VARINT21 = true)
    (hNoWrap : extra.ule (0xFFFFFFFF#32 - 3#32 - v) = true) :
    ∃ enc,
      writeVarint21 v = some enc ∧
      decodeEncoded enc (enc.byteLen + v + extra) = .ok enc.byteLen v := by
  unfold MAX_VARINT21 at hMax
  by_cases h1 : v.ult 128#32 = true
  · refine ⟨.b1 (v.truncate 8), by unfold writeVarint21; simp only [h1, ↓reduceIte], ?_⟩
    apply outcome_eq_of_pack_eq
    dsimp only [decodeEncoded, VarintEncoded.byteLen]
    rw [tryDecodeFrame3_pack_eq]
    unfold tryDecodePacked FrameDecodeOutcome.pack
    bv_decide
  · have h1F : v.ult 128#32 = false := Bool.eq_false_iff.mpr h1
    by_cases h2 : v.ult 16384#32 = true
    · refine ⟨.b2 (((v &&& 0x7F#32) ||| 0x80#32).truncate 8) ((v >>> 7).truncate 8),
        by unfold writeVarint21; simp only [h1F, h2, Bool.false_eq_true, ↓reduceIte], ?_⟩
      apply outcome_eq_of_pack_eq
      dsimp only [decodeEncoded, VarintEncoded.byteLen]
      rw [tryDecodeFrame3_pack_eq]
      unfold tryDecodePacked FrameDecodeOutcome.pack
      bv_decide
    · have h2F : v.ult 16384#32 = false := Bool.eq_false_iff.mpr h2
      refine ⟨.b3
        (((v &&& 0x7F#32) ||| 0x80#32).truncate 8)
        ((((v >>> 7) &&& 0x7F#32) ||| 0x80#32).truncate 8)
        ((v >>> 14).truncate 8),
        by unfold writeVarint21 MAX_VARINT21; simp only [h1F, h2F, hMax, Bool.false_eq_true, ↓reduceIte], ?_⟩
      apply outcome_eq_of_pack_eq
      dsimp only [decodeEncoded, VarintEncoded.byteLen]
      rw [tryDecodeFrame3_pack_eq]
      unfold tryDecodePacked FrameDecodeOutcome.pack
      bv_decide

private def packVarintEncoded : Option VarintEncoded → BitVec 32
  | none => 0#32
  | some (.b1 x0) => (1#32 <<< 24) ||| x0.zeroExtend 32
  | some (.b2 x0 x1) => (2#32 <<< 24) ||| ((x1.zeroExtend 32) <<< 8) ||| x0.zeroExtend 32
  | some (.b3 x0 x1 x2) =>
    (3#32 <<< 24) ||| ((x2.zeroExtend 32) <<< 16) ||| ((x1.zeroExtend 32) <<< 8) ||| x0.zeroExtend 32

private def writeVarint21Packed (v : BitVec 32) : BitVec 32 :=
  if v.ult 128#32 then
    (1#32 <<< 24) ||| ((v.truncate 8).zeroExtend 32)
  else if v.ult 16384#32 then
    (2#32 <<< 24) ||| ((((v >>> 7).truncate 8).zeroExtend 32) <<< 8) |||
      ((((v &&& 0x7F#32) ||| 0x80#32).truncate 8).zeroExtend 32)
  else if v.ule 2097151#32 then
    (3#32 <<< 24) |||
      ((((v >>> 14).truncate 8).zeroExtend 32) <<< 16) |||
      ((((((v >>> 7) &&& 0x7F#32) ||| 0x80#32).truncate 8).zeroExtend 32) <<< 8) |||
      ((((v &&& 0x7F#32) ||| 0x80#32).truncate 8).zeroExtend 32)
  else
    0#32

private theorem packVarint_ite (c : Prop) [Decidable c] (a b : Option VarintEncoded) :
    packVarintEncoded (if c then a else b) = if c then packVarintEncoded a else packVarintEncoded b := by
  split <;> rfl

private theorem packVarintEncoded_eq (v : BitVec 32) :
    packVarintEncoded (writeVarint21 v) = writeVarint21Packed v := by
  unfold writeVarint21 writeVarint21Packed MAX_VARINT21
  simp only [packVarint_ite]; rfl

theorem varint21_encode_bijection (v1 v2 : BitVec 32)
    (h1 : v1.ule MAX_VARINT21 = true)
    (h2 : v2.ule MAX_VARINT21 = true)
    (hEq : writeVarint21 v1 = writeVarint21 v2) :
    v1 = v2 := by
  have hPacked : writeVarint21Packed v1 = writeVarint21Packed v2 := by
    rw [← packVarintEncoded_eq v1, ← packVarintEncoded_eq v2, hEq]
  unfold MAX_VARINT21 at h1 h2
  unfold writeVarint21Packed at hPacked
  bv_decide

private theorem zero_frames_packed (readable : BitVec 32) :
    ((1#32).ule readable = true →
      tryDecodePacked 1#32 0x00#8 0x00#8 0x00#8 readable = (FrameDecodeOutcome.zeroFrame 1#32).pack) ∧
    ((2#32).ule readable = true →
      tryDecodePacked 2#32 0x80#8 0x00#8 0x00#8 readable = (FrameDecodeOutcome.zeroFrame 2#32).pack) ∧
    ((3#32).ule readable = true →
      tryDecodePacked 3#32 0x80#8 0x80#8 0x00#8 readable = (FrameDecodeOutcome.zeroFrame 3#32).pack) := by
  unfold tryDecodePacked FrameDecodeOutcome.pack
  bv_decide

theorem varint21_zero_frame_rejected (readable : BitVec 32) :
    ((1#32).ule readable = true →
      tryDecodeFrame3 1#32 0x00#8 0x00#8 0x00#8 readable = .zeroFrame 1#32) ∧
    ((2#32).ule readable = true →
      tryDecodeFrame3 2#32 0x80#8 0x00#8 0x00#8 readable = .zeroFrame 2#32) ∧
    ((3#32).ule readable = true →
      tryDecodeFrame3 3#32 0x80#8 0x80#8 0x00#8 readable = .zeroFrame 3#32) := by
  have hz := zero_frames_packed readable
  refine ⟨fun h1 => outcome_eq_of_pack_eq (by rw [tryDecodeFrame3_pack_eq]; exact hz.1 h1),
          fun h2 => outcome_eq_of_pack_eq (by rw [tryDecodeFrame3_pack_eq]; exact hz.2.1 h2),
          fun h3 => outcome_eq_of_pack_eq (by rw [tryDecodeFrame3_pack_eq]; exact hz.2.2 h3)⟩

theorem varint21_four_byte_too_wide_rejected
    (b0 b1 b2 : BitVec 8) (readable : BitVec 32)
    (hRead : (3#32).ule readable = true)
    (hb0 : (b0 &&& 0x80#8) != 0#8)
    (hb1 : (b1 &&& 0x80#8) != 0#8)
    (hb2 : (b2 &&& 0x80#8) != 0#8) :
    tryDecodeFrame3 3#32 b0 b1 b2 readable = .varintTooWide 3#32 := by
  apply outcome_eq_of_pack_eq
  rw [tryDecodeFrame3_pack_eq]
  unfold tryDecodePacked FrameDecodeOutcome.pack
  bv_decide

theorem varint21_incomplete_when_short
    (v readable : BitVec 32)
    (hPos : (1#32).ule v = true)
    (hMax : v.ule MAX_VARINT21 = true) :
    ∀ enc, writeVarint21 v = some enc →
      readable.ult (enc.byteLen + v) = true →
      decodeEncoded enc readable = .incomplete := by
  unfold MAX_VARINT21 at hMax
  intro enc hEnc hShort
  by_cases h1 : v.ult 128#32 = true
  · unfold writeVarint21 at hEnc; simp only [h1, ↓reduceIte, Option.some.injEq] at hEnc; subst hEnc
    unfold VarintEncoded.byteLen at hShort
    apply outcome_eq_of_pack_eq
    dsimp only [decodeEncoded]
    rw [tryDecodeFrame3_pack_eq]
    unfold tryDecodePacked FrameDecodeOutcome.pack
    bv_decide
  · have h1F : v.ult 128#32 = false := Bool.eq_false_iff.mpr h1
    by_cases h2 : v.ult 16384#32 = true
    · unfold writeVarint21 at hEnc
      simp only [h1F, h2, Bool.false_eq_true, ↓reduceIte, Option.some.injEq] at hEnc; subst hEnc
      unfold VarintEncoded.byteLen at hShort
      apply outcome_eq_of_pack_eq
      dsimp only [decodeEncoded]
      rw [tryDecodeFrame3_pack_eq]
      unfold tryDecodePacked FrameDecodeOutcome.pack
      bv_decide
    · have h2F : v.ult 16384#32 = false := Bool.eq_false_iff.mpr h2
      unfold writeVarint21 MAX_VARINT21 at hEnc
      simp only [h1F, h2F, hMax, Bool.false_eq_true, ↓reduceIte, Option.some.injEq] at hEnc; subst hEnc
      unfold VarintEncoded.byteLen at hShort
      apply outcome_eq_of_pack_eq
      dsimp only [decodeEncoded]
      rw [tryDecodeFrame3_pack_eq]
      unfold tryDecodePacked FrameDecodeOutcome.pack
      bv_decide

/-! ## 3. `std140` Uniform Offset Monotonicity, Alignment & Disjointness -/

def IRIS_BUILTINS_STD140_BYTES : Nat := 480

inductive GlslType where
  | float | vec2 | vec3 | vec4
  | int | ivec2 | ivec3 | ivec4
  | uint | uvec2 | uvec3 | uvec4
  | bool | bvec2 | bvec3 | bvec4
  | mat2 | mat3 | mat4
  deriving DecidableEq, Repr

def GlslType.typeId : GlslType → Nat
  | .float => 1 | .vec2 => 2 | .vec3 => 3 | .vec4 => 4
  | .int => 5   | .ivec2 => 6 | .ivec3 => 7 | .ivec4 => 8
  | .uint => 9  | .uvec2 => 10 | .uvec3 => 11 | .uvec4 => 12
  | .bool => 13 | .bvec2 => 14 | .bvec3 => 15 | .bvec4 => 16
  | .mat2 => 17 | .mat3 => 18 | .mat4 => 19

def GlslType.glslKeyword : GlslType → String
  | .float => "float" | .vec2 => "vec2" | .vec3 => "vec3" | .vec4 => "vec4"
  | .int => "int"     | .ivec2 => "ivec2" | .ivec3 => "ivec3" | .ivec4 => "ivec4"
  | .uint => "uint"   | .uvec2 => "uvec2" | .uvec3 => "uvec3" | .uvec4 => "uvec4"
  | .bool => "bool"   | .bvec2 => "bvec2" | .bvec3 => "bvec3" | .bvec4 => "bvec4"
  | .mat2 => "mat2"   | .mat3 => "mat3"   | .mat4 => "mat4"

def GlslType.baseAlign : GlslType → Nat
  | .float | .int | .uint | .bool => 4
  | .vec2 | .ivec2 | .uvec2 | .bvec2 => 8
  | .vec3 | .ivec3 | .uvec3 | .bvec3 => 16
  | .vec4 | .ivec4 | .uvec4 | .bvec4 => 16
  | .mat2 | .mat3 | .mat4 => 16

def GlslType.elemSize : GlslType → Nat
  | .float | .int | .uint | .bool => 4
  | .vec2 | .ivec2 | .uvec2 | .bvec2 => 8
  | .vec3 | .ivec3 | .uvec3 | .bvec3 => 12
  | .vec4 | .ivec4 | .uvec4 | .bvec4 => 16
  | .mat2 => 32
  | .mat3 => 48
  | .mat4 => 64

def GlslType.isMatrix : GlslType → Bool
  | .mat2 | .mat3 | .mat4 => true
  | _ => false

def GlslType.matrixCols : GlslType → Nat
  | .mat2 => 2
  | .mat3 => 3
  | .mat4 => 4
  | _ => 0

structure UniformDecl where
  name : String
  ty : GlslType
  isArray : Bool
  arrayCount : Nat
  deriving DecidableEq, Repr

structure AllocatedUniform where
  decl : UniformDecl
  offset : Nat
  size : Nat
  deriving DecidableEq, Repr

def alignUp (v a : Nat) : Nat :=
  ((v + a - 1) / a) * a

def UniformDecl.requiredAlign (u : UniformDecl) : Nat :=
  if u.isArray then max u.ty.baseAlign 16
  else if u.ty.isMatrix then 16
  else u.ty.baseAlign

def std140Step (cursor : Nat) (u : UniformDecl) : AllocatedUniform × Nat :=
  if u.isArray then
    let arrAlign := max u.ty.baseAlign 16
    let elemStride := alignUp u.ty.elemSize 16
    let off := alignUp cursor arrAlign
    let sz := elemStride * u.arrayCount
    (⟨u, off, sz⟩, alignUp (off + sz) 16)
  else if u.ty.isMatrix then
    let off := alignUp cursor 16
    let sz := u.ty.matrixCols * 16
    (⟨u, off, sz⟩, off + sz)
  else
    let off := alignUp cursor u.ty.baseAlign
    let sz := u.ty.elemSize
    (⟨u, off, sz⟩, off + sz)

def std140LayoutFrom (cursor : Nat) : List UniformDecl → List AllocatedUniform × Nat
  | [] => ([], cursor)
  | u :: rest =>
    let (alloc, nextCursor) := std140Step cursor u
    let (tail, finalCursor) := std140LayoutFrom nextCursor rest
    (alloc :: tail, finalCursor)

private theorem alignUp_ge (v a : Nat) (ha : a = 4 ∨ a = 8 ∨ a = 16) :
    v ≤ alignUp v a ∧ (alignUp v a) % a = 0 := by
  unfold alignUp
  rcases ha with rfl | rfl | rfl <;> omega

private theorem elemSize_pos (t : GlslType) : 0 < t.elemSize := by
  cases t <;> decide

private theorem matrixCols_pos {t : GlslType} (h : t.isMatrix = true) : 0 < t.matrixCols := by
  cases t <;> first | contradiction | decide

theorem std140Step_aligned_and_monotone
    (cursor : Nat) (u : UniformDecl)
    (hValid : u.isArray = false ∨ 0 < u.arrayCount) :
    let (alloc, next) := std140Step cursor u
    cursor ≤ alloc.offset ∧
    0 < alloc.size ∧
    alloc.offset + alloc.size ≤ next ∧
    alloc.offset % u.requiredAlign = 0 ∧
    (IRIS_BUILTINS_STD140_BYTES + alloc.offset) % u.requiredAlign = 0 := by
  unfold IRIS_BUILTINS_STD140_BYTES
  cases hArr : u.isArray with
  | true =>
    have hCnt : 0 < u.arrayCount := by
      rcases hValid with hF | hP
      · simp [hArr] at hF
      · exact hP
    have hMax16 : max u.ty.baseAlign 16 = 16 := by cases u.ty <;> decide
    have hOff := alignUp_ge cursor 16 (Or.inr (Or.inr rfl))
    have hStridePos : 0 < alignUp u.ty.elemSize 16 := by
      have h1 := elemSize_pos u.ty
      have h2 := (alignUp_ge u.ty.elemSize 16 (Or.inr (Or.inr rfl))).1
      omega
    have hSzPos : 0 < alignUp u.ty.elemSize 16 * u.arrayCount := Nat.mul_pos hStridePos hCnt
    have hNext := alignUp_ge (alignUp cursor 16 + alignUp u.ty.elemSize 16 * u.arrayCount) 16
      (Or.inr (Or.inr rfl))
    simp only [std140Step, UniformDecl.requiredAlign, hArr, ↓reduceIte, hMax16]
    refine ⟨hOff.1, hSzPos, hNext.1, hOff.2, ?_⟩
    omega
  | false =>
    cases hMat : u.ty.isMatrix with
    | true =>
      have hOff := alignUp_ge cursor 16 (Or.inr (Or.inr rfl))
      have hCols := matrixCols_pos hMat
      simp only [std140Step, UniformDecl.requiredAlign, hArr, hMat, Bool.false_eq_true, ↓reduceIte]
      refine ⟨hOff.1, by omega, by omega, hOff.2, by omega⟩
    | false =>
      have hBase : u.ty.baseAlign = 4 ∨ u.ty.baseAlign = 8 ∨ u.ty.baseAlign = 16 := by
        cases u.ty <;> decide
      have hOff := alignUp_ge cursor u.ty.baseAlign hBase
      have hSz := elemSize_pos u.ty
      simp only [std140Step, UniformDecl.requiredAlign, hArr, hMat, Bool.false_eq_true, ↓reduceIte]
      refine ⟨hOff.1, hSz, by omega, hOff.2, ?_⟩
      rcases hBase with h4 | h8 | h16
      · rw [h4] at hOff ⊢; omega
      · rw [h8] at hOff ⊢; omega
      · rw [h16] at hOff ⊢; omega

inductive NonOverlappingFrom : Nat → List AllocatedUniform → Prop where
  | nil (cursor : Nat) : NonOverlappingFrom cursor []
  | cons {cursor : Nat} (a : AllocatedUniform) (rest : List AllocatedUniform) :
      cursor ≤ a.offset →
      0 < a.size →
      a.offset % a.decl.requiredAlign = 0 →
      NonOverlappingFrom (a.offset + a.size) rest →
      NonOverlappingFrom cursor (a :: rest)

private theorem nonOverlapping_mono {c1 c2 : Nat} (h : c1 ≤ c2) {xs : List AllocatedUniform}
    (hNo : NonOverlappingFrom c2 xs) : NonOverlappingFrom c1 xs := by
  cases hNo with
  | nil => exact .nil c1
  | cons a rest hOff hSz hAl hTail =>
    exact .cons a rest (by omega) hSz hAl hTail

theorem std140Layout_non_overlapping_and_aligned
    (cursor : Nat) (decls : List UniformDecl)
    (hValid : ∀ u ∈ decls, u.isArray = false ∨ 0 < u.arrayCount) :
    NonOverlappingFrom cursor (std140LayoutFrom cursor decls).1 := by
  induction decls generalizing cursor with
  | nil => exact .nil cursor
  | cons u rest ih =>
    unfold std140LayoutFrom
    have hDeclEq : (std140Step cursor u).1.decl = u := by
      unfold std140Step
      split
      · rfl
      · split <;> rfl
    have hStep := std140Step_aligned_and_monotone cursor u (hValid u List.mem_cons_self)
    rcases hEq : std140Step cursor u with ⟨alloc, nextCursor⟩
    rw [hEq] at hStep hDeclEq
    dsimp only at hStep hDeclEq ⊢
    have hAlign : alloc.offset % alloc.decl.requiredAlign = 0 := by
      rw [hDeclEq]; exact hStep.2.2.2.1
    have hTail := ih nextCursor (fun w hw => hValid w (List.mem_cons_of_mem u hw))
    exact .cons alloc (std140LayoutFrom nextCursor rest).1
      hStep.1 hStep.2.1 hAlign
      (nonOverlapping_mono hStep.2.2.1 hTail)

theorem std140Layout_after_iris_builtins_disjoint_from_header
    (decls : List UniformDecl)
    (hValid : ∀ u ∈ decls, u.isArray = false ∨ 0 < u.arrayCount) :
    NonOverlappingFrom IRIS_BUILTINS_STD140_BYTES
      (std140LayoutFrom IRIS_BUILTINS_STD140_BYTES decls).1 :=
  std140Layout_non_overlapping_and_aligned IRIS_BUILTINS_STD140_BYTES decls hValid

/-! ## 4. Two-Phase Decrease-Then-Increase Light Lattice Convergence -/

structure LightGraph (n : Nat) where
  emit : Fin n → Nat
  att : Fin n → Nat
  adj : Fin n → Fin n → Bool

def LightState (n : Nat) := Fin n → Nat

def LeState {n : Nat} (L1 L2 : LightState n) : Prop :=
  ∀ u : Fin n, L1 u ≤ L2 u

def allNodes : (n : Nat) → List (Fin n)
  | 0 => []
  | m + 1 => ⟨0, Nat.zero_lt_succ m⟩ :: (allNodes m).map Fin.succ

private theorem mem_allNodes : {n : Nat} → (u : Fin n) → u ∈ allNodes n
  | 0, u => Fin.elim0 u
  | _ + 1, ⟨0, _⟩ => List.mem_cons_self
  | _ + 1, ⟨k + 1, hk⟩ =>
    List.mem_cons_of_mem _ (List.mem_map.mpr ⟨⟨k, Nat.lt_of_succ_lt_succ hk⟩, mem_allNodes _, rfl⟩)

def maxOverList {n : Nat} (g : LightGraph n) (L : LightState n) (u : Fin n) : List (Fin n) → Nat
  | [] => 0
  | v :: vs =>
    let rest := maxOverList g L u vs
    if g.adj v u then max (L v - g.att u) rest else rest

def lightOp {n : Nat} (g : LightGraph n) (L : LightState n) (u : Fin n) : Nat :=
  max (g.emit u) (maxOverList g L u (allNodes n))

private theorem maxOverList_le_of_le {n : Nat} (g : LightGraph n) {L1 L2 : LightState n}
    (hLe : LeState L1 L2) (u : Fin n) (vs : List (Fin n)) :
    maxOverList g L1 u vs ≤ maxOverList g L2 u vs := by
  induction vs with
  | nil => simp [maxOverList]
  | cons v rest ih =>
    unfold maxOverList
    cases g.adj v u
    · simp only [Bool.false_eq_true, ↓reduceIte]; exact ih
    · simp only [↓reduceIte]
      have hv : L1 v ≤ L2 v := hLe v
      omega

theorem lightOp_monotone {n : Nat} (g : LightGraph n) {L1 L2 : LightState n}
    (hLe : LeState L1 L2) :
    LeState (lightOp g L1) (lightOp g L2) := by
  intro u
  unfold lightOp
  have := maxOverList_le_of_le g hLe u (allNodes n)
  omega

private theorem maxOverList_ge_mem {n : Nat} (g : LightGraph n) (L : LightState n)
    (u v : Fin n) (vs : List (Fin n)) (hMem : v ∈ vs) (hAdj : g.adj v u = true) :
    L v - g.att u ≤ maxOverList g L u vs := by
  induction vs with
  | nil => cases hMem
  | cons w rest ih =>
    unfold maxOverList
    simp only [List.mem_cons] at hMem
    rcases hMem with rfl | hTail
    · simp only [hAdj, ↓reduceIte]; omega
    · have hSub := ih hTail
      cases g.adj w u <;> simp only [Bool.false_eq_true, ↓reduceIte] <;> omega

private theorem maxOverList_witness {n : Nat} (g : LightGraph n) (L : LightState n)
    (u : Fin n) (vs : List (Fin n)) (hPos : 0 < maxOverList g L u vs) :
    ∃ v, v ∈ vs ∧ g.adj v u = true ∧ maxOverList g L u vs = L v - g.att u := by
  induction vs with
  | nil => simp [maxOverList] at hPos
  | cons v rest ih =>
    unfold maxOverList at hPos ⊢
    cases hAdj : g.adj v u with
    | false =>
      simp only [hAdj, Bool.false_eq_true, ↓reduceIte] at hPos ⊢
      obtain ⟨w, hwMem, hwAdj, hwEq⟩ := ih hPos
      exact ⟨w, List.mem_cons_of_mem v hwMem, hwAdj, hwEq⟩
    | true =>
      simp only [hAdj, ↓reduceIte] at hPos ⊢
      by_cases hCmp : maxOverList g L u rest ≤ L v - g.att u
      · refine ⟨v, List.mem_cons_self, hAdj, ?_⟩
        omega
      · have hRestPos : 0 < maxOverList g L u rest := by omega
        obtain ⟨w, hwMem, hwAdj, hwEq⟩ := ih hRestPos
        refine ⟨w, List.mem_cons_of_mem v hwMem, hwAdj, ?_⟩
        omega

theorem sub_fixpoint_le_super_fixpoint
    {n : Nat} (g : LightGraph n) (L_sub L_sup : LightState n)
    (hAtt : ∀ u, 1 ≤ g.att u)
    (hBnd : ∀ u, L_sub u ≤ 15)
    (hSub : ∀ u, L_sub u ≤ lightOp g L_sub u)
    (hSup : ∀ u, lightOp g L_sup u ≤ L_sup u) :
    LeState L_sub L_sup := by
  have hDown : ∀ d : Nat, ∀ u : Fin n, 15 - d ≤ L_sub u → L_sub u ≤ L_sup u := by
    intro d
    induction d with
    | zero =>
      intro u hu
      have hu15 : L_sub u = 15 := by have := hBnd u; omega
      have hStep := hSub u
      unfold lightOp at hStep
      by_cases hEm : 15 ≤ g.emit u
      · have hSupU := hSup u
        unfold lightOp at hSupU
        omega
      · have hMax15 : 15 ≤ maxOverList g L_sub u (allNodes n) := by omega
        obtain ⟨v, _, _, hvEq⟩ := maxOverList_witness g L_sub u (allNodes n) (by omega)
        have hvBnd := hBnd v
        have hAttU := hAtt u
        omega
    | succ d ih =>
      intro u hu
      by_cases hHi : 15 - d ≤ L_sub u
      · exact ih u hHi
      · by_cases hZero : L_sub u = 0
        · omega
        · have hStep := hSub u
          unfold lightOp at hStep
          have hSupU := hSup u
          unfold lightOp at hSupU
          by_cases hEm : L_sub u ≤ g.emit u
          · omega
          · have hMaxGe : L_sub u ≤ maxOverList g L_sub u (allNodes n) := by omega
            obtain ⟨v, _, hvAdj, hvEq⟩ :=
              maxOverList_witness g L_sub u (allNodes n) (by omega)
            have hAttU := hAtt u
            have hvGe : 15 - d ≤ L_sub v := by omega
            have hvLeSup : L_sub v ≤ L_sup v := ih v hvGe
            have hvIn : L_sup v - g.att u ≤ maxOverList g L_sup u (allNodes n) :=
              maxOverList_ge_mem g L_sup u v (allNodes n) (mem_allNodes v) hvAdj
            omega
  intro u
  exact hDown 15 u (by omega)

theorem light_lattice_unique_fixpoint
    {n : Nat} (g : LightGraph n) (L1 L2 : LightState n)
    (hAtt : ∀ u, 1 ≤ g.att u)
    (hBnd1 : ∀ u, L1 u ≤ 15)
    (hBnd2 : ∀ u, L2 u ≤ 15)
    (hFix1 : ∀ u, L1 u = lightOp g L1 u)
    (hFix2 : ∀ u, L2 u = lightOp g L2 u) :
    ∀ u, L1 u = L2 u := by
  have h12 := sub_fixpoint_le_super_fixpoint g L1 L2 hAtt hBnd1
    (fun u => by have := hFix1 u; omega) (fun u => by have := hFix2 u; omega)
  have h21 := sub_fixpoint_le_super_fixpoint g L2 L1 hAtt hBnd2
    (fun u => by have := hFix2 u; omega) (fun u => by have := hFix1 u; omega)
  intro u
  have := h12 u
  have := h21 u
  omega

def relaxNode {n : Nat} (g : LightGraph n) (L : LightState n) (u : Fin n) : LightState n :=
  fun w => if w == u then max (L u) (lightOp g L u) else L w

def runIncreaseQueueOrder {n : Nat} (g : LightGraph n) (L : LightState n) : List (Fin n) → LightState n
  | [] => L
  | u :: rest => runIncreaseQueueOrder g (relaxNode g L u) rest

private theorem relaxNode_preserves_below_fixpoint
    {n : Nat} (g : LightGraph n) {L L_star : LightState n} (u : Fin n)
    (hFix : ∀ w, lightOp g L_star w ≤ L_star w)
    (hLe : LeState L L_star) :
    LeState (relaxNode g L u) L_star := by
  intro w
  unfold relaxNode
  by_cases hEq : (w == u) = true
  · have hwu : w = u := eq_of_beq hEq
    subst hwu
    simp only [beq_self_eq_true, ↓reduceIte]
    have hMono := lightOp_monotone g hLe w
    have hStar := hFix w
    have hLw := hLe w
    omega
  · have hEqF : (w == u) = false := Bool.eq_false_iff.mpr hEq
    simp only [hEqF, Bool.false_eq_true, ↓reduceIte]
    exact hLe w

theorem runIncreaseQueueOrder_preserves_below_fixpoint
    {n : Nat} (g : LightGraph n) (L_dec L_star : LightState n)
    (schedule : List (Fin n))
    (hFix : ∀ w, lightOp g L_star w ≤ L_star w)
    (hDecBelow : LeState L_dec L_star) :
    LeState (runIncreaseQueueOrder g L_dec schedule) L_star := by
  induction schedule generalizing L_dec with
  | nil => exact hDecBelow
  | cons u rest ih =>
    unfold runIncreaseQueueOrder
    exact ih (relaxNode g L_dec u) (relaxNode_preserves_below_fixpoint g u hFix hDecBelow)

theorem two_phase_light_convergence_independent_of_queue_order
    {n : Nat} (g : LightGraph n) (L_dec L_star : LightState n)
    (schedule1 schedule2 : List (Fin n))
    (hAtt : ∀ u, 1 ≤ g.att u)
    (hStarBnd : ∀ u, L_star u ≤ 15)
    (hStarFix : ∀ u, L_star u = lightOp g L_star u)
    (hDecBelow : LeState L_dec L_star)
    (hDrained1 : ∀ u, lightOp g (runIncreaseQueueOrder g L_dec schedule1) u ≤
                      (runIncreaseQueueOrder g L_dec schedule1) u)
    (hDrained2 : ∀ u, lightOp g (runIncreaseQueueOrder g L_dec schedule2) u ≤
                      (runIncreaseQueueOrder g L_dec schedule2) u) :
    (∀ u, runIncreaseQueueOrder g L_dec schedule1 u = L_star u) ∧
    (∀ u, runIncreaseQueueOrder g L_dec schedule2 u = L_star u) ∧
    (∀ u, runIncreaseQueueOrder g L_dec schedule1 u =
          runIncreaseQueueOrder g L_dec schedule2 u) := by
  have hFixLe : ∀ w, lightOp g L_star w ≤ L_star w := fun w => by have := hStarFix w; omega
  have hFixGe : ∀ w, L_star w ≤ lightOp g L_star w := fun w => by have := hStarFix w; omega
  have hUp1 : LeState (runIncreaseQueueOrder g L_dec schedule1) L_star :=
    runIncreaseQueueOrder_preserves_below_fixpoint g L_dec L_star schedule1 hFixLe hDecBelow
  have hLow1 : LeState L_star (runIncreaseQueueOrder g L_dec schedule1) :=
    sub_fixpoint_le_super_fixpoint g L_star (runIncreaseQueueOrder g L_dec schedule1)
      hAtt hStarBnd hFixGe hDrained1
  have hUp2 : LeState (runIncreaseQueueOrder g L_dec schedule2) L_star :=
    runIncreaseQueueOrder_preserves_below_fixpoint g L_dec L_star schedule2 hFixLe hDecBelow
  have hLow2 : LeState L_star (runIncreaseQueueOrder g L_dec schedule2) :=
    sub_fixpoint_le_super_fixpoint g L_star (runIncreaseQueueOrder g L_dec schedule2)
      hAtt hStarBnd hFixGe hDrained2
  have hEq1 : ∀ u, runIncreaseQueueOrder g L_dec schedule1 u = L_star u :=
    fun u => by have := hUp1 u; have := hLow1 u; omega
  have hEq2 : ∀ u, runIncreaseQueueOrder g L_dec schedule2 u = L_star u :=
    fun u => by have := hUp2 u; have := hLow2 u; omega
  exact ⟨hEq1, hEq2, fun u => by rw [hEq1 u, hEq2 u]⟩

def threeNodeLine : LightGraph 3 where
  emit := fun i => if i.val == 2 then 12 else 0
  att := fun _ => 1
  adj := fun a b => (a.val + 1 == b.val) || (b.val + 1 == a.val)

theorem skip_decrease_requeue_leaves_dark_pocket :
    let L_without_requeue : LightState 3 := fun i => if i.val == 2 then 12 else 0
    let L_with_requeue :=
      runIncreaseQueueOrder threeNodeLine L_without_requeue
        [⟨2, by decide⟩, ⟨1, by decide⟩, ⟨0, by decide⟩]
    L_without_requeue ⟨1, by decide⟩ = 0 ∧
    L_with_requeue ⟨1, by decide⟩ = 11 ∧
    L_with_requeue ⟨0, by decide⟩ = 10 ∧
    (∀ u : Fin 3, L_with_requeue u = lightOp threeNodeLine L_with_requeue u) := by
  decide

/-! ## JSON Test Vector Generation -/

private def jsonNat (n : Nat) : String := toString n
private def jsonStr (s : String) : String := "\"" ++ s ++ "\""
private def jsonArr (xs : List String) : String := "[" ++ String.intercalate "," xs ++ "]"
private def jsonObj (kvs : List (String × String)) : String :=
  "{" ++ String.intercalate "," (kvs.map fun (k, v) => "\"" ++ k ++ "\":" ++ v) ++ "}"

private def div255SampleInputs : List (Nat × Nat) := [
  (0, 0), (0, 255), (255, 0), (1, 1), (1, 254), (1, 255),
  (127, 127), (128, 128), (128, 255), (200, 180), (254, 254),
  (254, 255), (255, 254), (255, 255), (73, 199), (17, 241)
]

private def encodeDiv255Case (a b : Nat) : String :=
  jsonObj [
    ("channel", jsonNat a),
    ("brightness", jsonNat b),
    ("scaled", jsonNat (div255MagicNat (a * b)))
  ]

private def varintRoundtripValues : List Nat := [
  1, 2, 63, 127, 128, 129, 255, 16383, 16384, 16385, 65535, 1048576, 2097150, 2097151
]

private def encodeVarintRoundtripCase (v : Nat) : String :=
  let bv := BitVec.ofNat 32 v
  match writeVarint21 bv with
  | none => "{}"
  | some enc =>
    let bytes := enc.toList.map fun b => jsonNat b.toNat
    jsonObj [
      ("payloadLen", jsonNat v),
      ("headerBytes", jsonNat enc.byteLen.toNat),
      ("encoded", jsonArr bytes)
    ]

private def encodeVarintErrorCase
    (label : String) (peek : List Nat) (readable expectedStatus : Nat) : String :=
  jsonObj [
    ("label", jsonStr label),
    ("peek", jsonArr (peek.map jsonNat)),
    ("readable", jsonNat readable),
    ("expectedStatus", jsonNat expectedStatus)
  ]

private def varintErrorCases : List String := [
  encodeVarintErrorCase "empty_readable" [] 0 10,
  encodeVarintErrorCase "incomplete_2byte_hdr" [0x81] 1 10,
  encodeVarintErrorCase "incomplete_3byte_hdr" [0x81, 0x81] 2 10,
  encodeVarintErrorCase "incomplete_payload_1b" [0x05] 5 10,
  encodeVarintErrorCase "incomplete_payload_2b" [0x80, 0x01] 129 10,
  encodeVarintErrorCase "zero_frame_1b" [0x00] 1 12,
  encodeVarintErrorCase "zero_frame_overlong_2b" [0x80, 0x00] 2 12,
  encodeVarintErrorCase "zero_frame_overlong_3b" [0x80, 0x80, 0x00] 3 12,
  encodeVarintErrorCase "too_wide_4byte" [0x80, 0x80, 0x80] 4 11,
  encodeVarintErrorCase "too_wide_all_ff" [0xFF, 0xFF, 0xFF] 10 11
]

private def std140TestDecls : List UniformDecl := [
  ⟨"uVec3A", .vec3, false, 1⟩,
  ⟨"uFloatB", .float, false, 1⟩,
  ⟨"uVec2C", .vec2, false, 1⟩,
  ⟨"uFloatD", .float, false, 1⟩,
  ⟨"uMat3E", .mat3, false, 1⟩,
  ⟨"uFloatArrF", .float, true, 3⟩,
  ⟨"uIvec3G", .ivec3, false, 1⟩,
  ⟨"uBoolH", .bool, false, 1⟩,
  ⟨"uMat4I", .mat4, false, 1⟩,
  ⟨"uVec2ArrJ", .vec2, true, 2⟩
]

private def encodeStd140Program (decls : List UniformDecl) : String :=
  let (allocs, endCursor) := std140LayoutFrom 0 decls
  let packTotal := if decls.isEmpty then 0 else alignUp endCursor 16
  jsonObj [
    ("irisBuiltinsBytes", jsonNat IRIS_BUILTINS_STD140_BYTES),
    ("packUboTotalBytes", jsonNat packTotal),
    ("uniforms", jsonArr (allocs.map fun a =>
      jsonObj [
        ("name", jsonStr a.decl.name),
        ("glslType", jsonStr a.decl.ty.glslKeyword),
        ("glslTypeId", jsonNat a.decl.ty.typeId),
        ("isArray", if a.decl.isArray then "true" else "false"),
        ("arrayCount", jsonNat a.decl.arrayCount),
        ("std140Offset", jsonNat a.offset),
        ("ringOffsetAfterBuiltins", jsonNat (IRIS_BUILTINS_STD140_BYTES + a.offset)),
        ("std140Size", jsonNat a.size)
      ]))
  ]

/-! ## 5. Phase 5 Redstone 16-Bucket Wire Network & Sky-Light Column Lattice -/

def redstoneWireGraph {n : Nat} (ext : Fin n → Nat) (outEdge : Fin n → Fin n → Bool) : LightGraph n where
  emit := ext
  att := fun _ => 1
  adj := outEdge

theorem redstone_wire_unique_fixpoint
    {n : Nat} (ext : Fin n → Nat) (outEdge : Fin n → Fin n → Bool)
    (P1 P2 : LightState n)
    (hBnd1 : ∀ u, P1 u ≤ 15)
    (hBnd2 : ∀ u, P2 u ≤ 15)
    (hFix1 : ∀ u, P1 u = lightOp (redstoneWireGraph ext outEdge) P1 u)
    (hFix2 : ∀ u, P2 u = lightOp (redstoneWireGraph ext outEdge) P2 u) :
    ∀ u, P1 u = P2 u :=
  light_lattice_unique_fixpoint (redstoneWireGraph ext outEdge) P1 P2
    (fun _ => Nat.le_refl 1) hBnd1 hBnd2 hFix1 hFix2

def iterLightOp {n : Nat} (g : LightGraph n) : Nat → LightState n → LightState n
  | 0, L => L
  | k + 1, L => iterLightOp g k (lightOp g L)

private theorem maxOverList_le_15 {n : Nat} (g : LightGraph n) (L : LightState n)
    (hBnd : ∀ u, L u ≤ 15) (u : Fin n) (vs : List (Fin n)) :
    maxOverList g L u vs ≤ 15 := by
  induction vs with
  | nil => simp [maxOverList]
  | cons v rest ih =>
    unfold maxOverList
    cases g.adj v u
    · simp only [Bool.false_eq_true, ↓reduceIte]; exact ih
    · simp only [↓reduceIte]
      have hv := hBnd v
      omega

theorem iterLightOp_bounded_15 {n : Nat} (g : LightGraph n)
    (hEmit : ∀ u, g.emit u ≤ 15) (steps : Nat) :
    ∀ u, iterLightOp g steps g.emit u ≤ 15 := by
  have hStep : ∀ L : LightState n, (∀ u, L u ≤ 15) → ∀ u, lightOp g L u ≤ 15 := by
    intro L hL u
    unfold lightOp
    have hE := hEmit u
    have hM := maxOverList_le_15 g L hL u (allNodes n)
    omega
  have hGen : ∀ k : Nat, ∀ L : LightState n, (∀ u, L u ≤ 15) → ∀ u, iterLightOp g k L u ≤ 15 := by
    intro k
    induction k with
    | zero => intro L hL u; exact hL u
    | succ k ih => intro L hL u; exact ih (lightOp g L) (hStep L hL) u
  exact hGen steps g.emit hEmit

def skyColumnEmit (lowestSourceY y : Int) : Nat :=
  if lowestSourceY ≤ y then 15 else 0

theorem sky_column_occlusion_monotone
    {n : Nat} (gOpen gClosed : LightGraph n) (LOpen LClosed : LightState n)
    (hAtt : ∀ u, 1 ≤ gClosed.att u)
    (hEmitLe : ∀ u, gClosed.emit u ≤ gOpen.emit u)
    (hAttGe : ∀ u, gOpen.att u ≤ gClosed.att u)
    (hAdjEq : ∀ v u, gClosed.adj v u = gOpen.adj v u)
    (hBndClosed : ∀ u, LClosed u ≤ 15)
    (hFixOpen : ∀ u, LOpen u = lightOp gOpen LOpen u)
    (hFixClosed : ∀ u, LClosed u = lightOp gClosed LClosed u) :
    LeState LClosed LOpen := by
  have hOpenSuperOnClosed : ∀ u, lightOp gClosed LOpen u ≤ LOpen u := by
    intro u
    have hOpenEq := hFixOpen u
    unfold lightOp at hOpenEq ⊢
    have hEm := hEmitLe u
    have hMaxLe : ∀ vs : List (Fin n), maxOverList gClosed LOpen u vs ≤ maxOverList gOpen LOpen u vs := by
      intro vs
      induction vs with
      | nil => simp [maxOverList]
      | cons v rest ih =>
        unfold maxOverList
        rw [hAdjEq v u]
        cases gOpen.adj v u
        · simp only [Bool.false_eq_true, ↓reduceIte]; exact ih
        · simp only [↓reduceIte]
          have hA := hAttGe u
          omega
    have hAll := hMaxLe (allNodes n)
    omega
  exact sub_fixpoint_le_super_fixpoint gClosed LClosed LOpen hAtt hBndClosed
    (fun u => by have := hFixClosed u; omega) hOpenSuperOnClosed

private structure WireSpec (n : Nat) where
  label : String
  currentPower : Fin n → Nat
  extPower : Fin n → Nat
  neighbors : Fin n → List (Fin n)

private def evalLightFixpointFast {n : Nat} (g : LightGraph n) (steps : Nat) : LightState n :=
  let nodes := allNodes n
  let emitArr : Array Nat := (nodes.map g.emit).toArray
  let attArr : Array Nat := (nodes.map g.att).toArray
  let inNbrs : Array (List Nat) := (nodes.map fun u =>
    (nodes.filter fun v => g.adj v u).map Fin.val).toArray
  let indices := List.range n
  let rec loop : Nat → Array Nat → Array Nat
    | 0, cur => cur
    | k + 1, cur =>
      let nextList := indices.map fun ui =>
        let em := emitArr.getD ui 0
        let attU := attArr.getD ui 1
        let bestNbr := (inNbrs.getD ui []).foldl (fun acc vi => max acc (cur.getD vi 0 - attU)) 0
        max em bestNbr
      let nextArr := nextList.toArray
      if nextArr == cur then cur else loop k nextArr
  let finalArr := loop steps emitArr
  fun u => finalArr.getD u.val 0

private def solveWireSpec {n : Nat} (spec : WireSpec n) : LightState n :=
  let outEdge : Fin n → Fin n → Bool := fun u v => spec.neighbors u |>.any (fun w => w == v)
  let g := redstoneWireGraph spec.extPower outEdge
  evalLightFixpointFast g 16

private def encodeWireSpec {n : Nat} (spec : WireSpec n) : String :=
  let solved := solveWireSpec spec
  let nodes := allNodes n
  let changed := nodes.filter fun u => solved u != spec.currentPower u
  jsonObj [
    ("label", jsonStr spec.label),
    ("nodeCount", jsonNat n),
    ("nodes", jsonArr (nodes.map fun u =>
      jsonObj [
        ("currentPower", jsonNat (spec.currentPower u)),
        ("extPower", jsonNat (spec.extPower u)),
        ("neighbors", jsonArr ((spec.neighbors u).map fun v => jsonNat v.val))
      ])),
    ("expectedPowers", jsonArr (nodes.map fun u => jsonNat (solved u))),
    ("expectedChangedIndices", jsonArr (changed.map fun u => jsonNat u.val))
  ]

private def chain18Spec : WireSpec 18 where
  label := "chain_18"
  currentPower := fun i => if i.val == 0 then 15 else 0
  extPower := fun i => if i.val == 0 then 15 else 0
  neighbors := fun i =>
    let prev := if h : 0 < i.val then [⟨i.val - 1, by omega⟩] else []
    let next := if h : i.val + 1 < 18 then [⟨i.val + 1, h⟩] else []
    prev ++ next

private def diodeDiamond6Spec : WireSpec 6 where
  label := "diode_diamond_6"
  currentPower := fun i =>
    match i.val with
    | 0 => 0 | 1 => 13 | 2 => 5 | 3 => 11 | 4 => 10 | _ => 8
  extPower := fun i =>
    match i.val with
    | 0 => 14 | 3 => 11 | _ => 0
  neighbors := fun i =>
    match i.val with
    | 0 => [⟨1, by decide⟩]
    | 1 => [⟨2, by decide⟩, ⟨4, by decide⟩]
    | 2 => [⟨1, by decide⟩, ⟨3, by decide⟩]
    | 3 => [⟨2, by decide⟩, ⟨5, by decide⟩]
    | 4 => [⟨1, by decide⟩, ⟨5, by decide⟩]
    | _ => [⟨4, by decide⟩]

private def skyChamberCoord (u : Fin 25) : Nat × Nat :=
  (6 + u.val % 5, 14 + u.val / 5)

private def skyChamberAdj (a b : Fin 25) : Bool :=
  let (ax, ay) := skyChamberCoord a
  let (bx, by_) := skyChamberCoord b
  let dx := if ax ≥ bx then ax - bx else bx - ax
  let dy := if ay ≥ by_ then ay - by_ else by_ - ay
  dx + dy == 1

private def skyChamberBaseOpacity (u : Fin 25) : Nat :=
  let (x, y) := skyChamberCoord u
  if x == 7 && y == 16 then 15
  else if x == 9 && y == 15 then 3
  else 1

private def skyChamberOpenGraph : LightGraph 25 where
  emit := fun u =>
    let (x, y) := skyChamberCoord u
    if x == 8 && y ≥ 14 then 15 else 0
  att := skyChamberBaseOpacity
  adj := skyChamberAdj

private def skyChamberClosedGraph : LightGraph 25 where
  emit := fun u =>
    let (x, y) := skyChamberCoord u
    if x == 8 && y ≥ 18 then 15 else 0
  att := fun u =>
    let (x, y) := skyChamberCoord u
    if x == 8 && y == 17 then 15 else skyChamberBaseOpacity u
  adj := skyChamberAdj

private def encodeSkyChamberSuite : String :=
  let openSolved := evalLightFixpointFast skyChamberOpenGraph 25
  let closedSolved := evalLightFixpointFast skyChamberClosedGraph 25
  let nodes := allNodes 25
  jsonObj [
    ("z", jsonNat 8),
    ("shaftX", jsonNat 8),
    ("openLowestSourceY", jsonNat 14),
    ("closedRoofY", jsonNat 17),
    ("closedLowestSourceY", jsonNat 18),
    ("maxNeighborLowestY", jsonNat 19),
    ("cells", jsonArr (nodes.map fun u =>
      let (x, y) := skyChamberCoord u
      jsonObj [
        ("x", jsonNat x),
        ("y", jsonNat y),
        ("openOpacity", jsonNat (skyChamberOpenGraph.att u)),
        ("closedOpacity", jsonNat (skyChamberClosedGraph.att u)),
        ("expectedOpenLevel", jsonNat (openSolved u)),
        ("expectedClosedLevel", jsonNat (closedSolved u))
      ]))
  ]

end DiscreteKernels

def main : IO Unit := do
  let payload := DiscreteKernels.jsonObj [
    ("div255Cases", DiscreteKernels.jsonArr
      (DiscreteKernels.div255SampleInputs.map fun (a, b) => DiscreteKernels.encodeDiv255Case a b)),
    ("varint21RoundtripCases", DiscreteKernels.jsonArr
      (DiscreteKernels.varintRoundtripValues.map DiscreteKernels.encodeVarintRoundtripCase)),
    ("varint21ErrorCases", DiscreteKernels.jsonArr DiscreteKernels.varintErrorCases),
    ("std140Program", DiscreteKernels.encodeStd140Program DiscreteKernels.std140TestDecls),
    ("redstoneWireCases", DiscreteKernels.jsonArr [
      DiscreteKernels.encodeWireSpec DiscreteKernels.chain18Spec,
      DiscreteKernels.encodeWireSpec DiscreteKernels.diodeDiamond6Spec
    ]),
    ("skyLightChamber", DiscreteKernels.encodeSkyChamberSuite)
  ]
  IO.println payload
