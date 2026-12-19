#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

SKIP_GRADLE=0
CASES_OUT_DIR=""
while (( $# > 0 )); do
  case "$1" in
    --skip-gradle)
      SKIP_GRADLE=1
      shift
      ;;
    --cases-out)
      CASES_OUT_DIR="${2:?missing directory after --cases-out}"
      shift 2
      ;;
    *)
      echo "Unknown argument: $1 (supported: --skip-gradle, --cases-out <dir>)" >&2
      exit 2
      ;;
  esac
done

CACHE_DIR="${ANVIL_FORMAL_CACHE_DIR:-${HOME}/.cache/anvil-formal}"
LEAN_DIR="${CACHE_DIR}/lean-4.19.0"
LEAN_BIN="${ANVIL_LEAN_BIN:-${LEAN_DIR}/bin/lean}"
LEAN_ARCHIVE_URL="https://github.com/leanprover/lean4/releases/download/v4.19.0/lean-4.19.0-linux.tar.zst"
LEAN_ARCHIVE_SHA256="6fe3ce97a58f44e2b3567d455b994eacec5bfe9ae7774f2a573444480ba813fe"
LEAN_BIN_SHA256="92c3d35b5bfaa5e0fea413a775d504cf46cd95e1345df61c2274f76779e7e023"

TLA_JAR="${ANVIL_TLA2TOOLS_JAR:-${CACHE_DIR}/tla2tools-1.7.4.jar}"
TLA_URL="https://github.com/tlaplus/tlaplus/releases/download/v1.7.4/tla2tools.jar"
TLA_SHA256="936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88"

TMP_WORK="$(mktemp -d "${TMPDIR:-/tmp}/anvil-formal.XXXXXX")"
if [[ -n "${CASES_OUT_DIR}" ]]; then
  export ANVIL_FORMAL_CASES="${CASES_OUT_DIR}"
else
  export ANVIL_FORMAL_CASES="${TMP_WORK}/cases"
fi
mkdir -p "${ANVIL_FORMAL_CASES}" "${CACHE_DIR}"
trap 'rm -rf "${TMP_WORK}"' EXIT

echo "[1/5] Ensuring pinned Lean 4.19.0 and TLA+ v1.7.4 tools (SHA-256 verified)..."
if [[ ! -x "${LEAN_BIN}" ]]; then
  archive="${TMP_WORK}/lean-4.19.0-linux.tar.zst"
  curl -fsSL --retry 3 --max-time 180 -o "${archive}" "${LEAN_ARCHIVE_URL}"
  echo "${LEAN_ARCHIVE_SHA256}  ${archive}" | sha256sum -c -
  stage_dir="${TMP_WORK}/lean-unpack"
  mkdir -p "${stage_dir}"
  tar --zstd -xf "${archive}" -C "${stage_dir}"
  unpacked="$(find "${stage_dir}" -mindepth 1 -maxdepth 1 -type d | head -n 1)"
  rm -rf "${LEAN_DIR}.tmp"
  mv "${unpacked}" "${LEAN_DIR}.tmp"
  mv "${LEAN_DIR}.tmp" "${LEAN_DIR}"
fi
if [[ "${LEAN_BIN}" == "${LEAN_DIR}/bin/lean" ]]; then
  echo "${LEAN_BIN_SHA256}  ${LEAN_BIN}" | sha256sum -c - >/dev/null
fi

if [[ ! -f "${TLA_JAR}" ]]; then
  tmp_jar="${TMP_WORK}/tla2tools-1.7.4.jar"
  curl -fsSL --retry 3 --max-time 120 -o "${tmp_jar}" "${TLA_URL}"
  echo "${TLA_SHA256}  ${tmp_jar}" | sha256sum -c - >/dev/null
  mv "${tmp_jar}" "${TLA_JAR}"
else
  echo "${TLA_SHA256}  ${TLA_JAR}" | sha256sum -c - >/dev/null
fi

JAVA_BIN="${JAVA_HOME:+${JAVA_HOME}/bin/java}"
JAVA_BIN="${JAVA_BIN:-java}"

echo "[2/5] Checking zero sorry/axiom across Lean specs, zero Java test comments, and formal/guard.sh..."
python3 - << 'PY'
import re
from pathlib import Path

java_test = Path("common/src/test/java/dev/itsuki/anvil/FormalSpecsParityTest.java")
jtxt = java_test.read_text(encoding="utf-8")
if "//" in jtxt or "/*" in jtxt or "*/" in jtxt:
    raise SystemExit(f"Forbidden source comment token found in {java_test}")

def strip_lean_comments(src: str) -> str:
    out = []
    i = 0
    n = len(src)
    depth = 0
    in_str = False
    while i < n:
        ch = src[i]
        two = src[i:i+2]
        if depth == 0 and in_str:
            if ch == "\\" and i + 1 < n:
                i += 2
                continue
            if ch == '"':
                in_str = False
            i += 1
            continue
        if depth == 0 and ch == '"':
            in_str = True
            out.append(" ")
            i += 1
            continue
        if depth == 0 and two == "--":
            while i < n and src[i] != "\n":
                i += 1
            continue
        if two == "/-":
            depth += 1
            out.append(" ")
            i += 2
            continue
        if depth > 0 and two == "-/":
            depth -= 1
            out.append(" ")
            i += 2
            continue
        if depth == 0:
            out.append(ch)
        i += 1
    return "".join(out)

lean_files = sorted(Path("formal/lean").glob("*.lean"))
if len(lean_files) < 3:
    raise SystemExit(f"Expected at least 3 Lean modules in formal/lean/, found {lean_files}")

total_theorems = 0
for lf in lean_files:
    clean = strip_lean_comments(lf.read_text(encoding="utf-8"))
    for forbidden in ("sorry", "axiom", "admit"):
        if re.search(rf"\b{forbidden}\b", clean):
            raise SystemExit(f"Forbidden `{forbidden}` token in {lf}")
    thm_count = len(re.findall(r"^\s*(?:private\s+)?(?:theorem|lemma)\s+[A-Za-z0-9_']+", clean, flags=re.M))
    if thm_count == 0:
        raise SystemExit(f"No theorems found in {lf}")
    total_theorems += thm_count
    print(f"  OK {lf}: {thm_count} machine-checked theorems/lemmas, 0 sorry, 0 axiom")
print(f"  OK Total Lean 4 theorems/lemmas verified: {total_theorems}")
PY

./formal/guard.sh --self-test
echo "  OK formal/guard.sh self-test passed"

echo "[3/5] Running Lean 4 (-DwarningAsError=true) proofs and emitting fresh JSON test vectors..."
run_lean() {
  local spec=$1
  local base
  base="$(basename "${spec}" .lean)"
  local out_json="${ANVIL_FORMAL_CASES}/${base}.json"
  local err_log="${TMP_WORK}/${base}.lean.err"
  if ! "${LEAN_BIN}" -DwarningAsError=true --run "${spec}" > "${out_json}" 2> "${err_log}"; then
    cat "${out_json}" >&2 || true
    cat "${err_log}" >&2 || true
    return 1
  fi
  if [[ -s "${err_log}" ]]; then
    cat "${err_log}" >&2
    return 1
  fi
  python3 -m json.tool "${out_json}" > /dev/null
}

lean_start_ns="$(date +%s%N)"
pids=()
run_lean formal/lean/BucketCulling.lean &
pids+=("$!")
run_lean formal/lean/SpatialPacking.lean &
pids+=("$!")
run_lean formal/lean/DiscreteKernels.lean &
pids+=("$!")
run_lean formal/lean/Phase6Kernels.lean &
pids+=("$!")
for pid in "${pids[@]}"; do
  wait "${pid}"
done
lean_end_ns="$(date +%s%N)"
lean_ms=$(( (lean_end_ns - lean_start_ns) / 1000000 ))
for name in BucketCulling SpatialPacking DiscreteKernels Phase6Kernels; do
  bytes="$(wc -c < "${ANVIL_FORMAL_CASES}/${name}.json")"
  echo "  OK formal/lean/${name}.lean -> ${name}.json (${bytes} bytes)"
done
echo "  OK All 4 Lean 4 specs verified in ${lean_ms} ms"
if (( lean_ms >= 10000 )); then
  echo "Lean verification exceeded 10,000 ms budget (${lean_ms} ms)" >&2
  exit 1
fi

echo "[4/5] Running exhaustive TLC model checking on 4 TLA+ concurrency specs + mutation negative controls..."
run_tlc() {
  local name=$1
  local tla="formal/tla/${name}.tla"
  local cfg="formal/tla/${name}.cfg"
  local log="${TMP_WORK}/${name}.tlc.log"
  local meta="${TMP_WORK}/meta-${name}"
  local t0 t1 elapsed_ms distinct
  t0="$(date +%s%N)"
  if ! "${JAVA_BIN}" -XX:+UseParallelGC -Xmx512m -cp "${TLA_JAR}" tlc2.TLC \
      -workers auto -deadlock -metadir "${meta}" -config "${cfg}" "${tla}" > "${log}" 2>&1; then
    cat "${log}" >&2
    return 1
  fi
  t1="$(date +%s%N)"
  elapsed_ms=$(( (t1 - t0) / 1000000 ))
  distinct="$(python3 - "${log}" << 'PY'
import re, sys
from pathlib import Path
txt = Path(sys.argv[1]).read_text()
if "Model checking completed. No error has been found." not in txt:
    raise SystemExit("Missing TLC clean completion banner")
m = re.search(r"([0-9,]+)\s+states generated,\s+([0-9,]+)\s+distinct states found", txt)
if not m:
    raise SystemExit("Could not parse TLC distinct state count")
distinct = int(m.group(2).replace(",", ""))
if distinct <= 1000:
    raise SystemExit(f"Expected >1,000 distinct states, got {distinct}")
print(distinct)
PY
)"
  echo "  OK ${tla}: ${distinct} distinct states verified in ${elapsed_ms} ms (0 errors)"
  if (( elapsed_ms >= 20000 )); then
    echo "TLC model ${name} exceeded 20,000 ms budget (${elapsed_ms} ms)" >&2
    return 1
  fi
}

run_tlc MdiDrawCacheEpochs
run_tlc SectionGraphCapture
run_tlc WorldArenaLifecycle
run_tlc ConfigAndCacheEpochs

mutate() {
  local mut_name=$1
  local src_tla=$2
  local expected_inv=$3
  local mut_dir="${TMP_WORK}/mut-${mut_name}"
  mkdir -p "${mut_dir}"
  python3 - "${mut_name}" "${src_tla}" "${mut_dir}" << 'PY'
import sys
from pathlib import Path

mut_name = sys.argv[1]
src = Path(sys.argv[2])
dst_dir = Path(sys.argv[3])
txt = src.read_text(encoding="utf-8")

mutations = {
    "free_alloc_no_epoch_bump": (
        "  /\\ sliceCache' = [sliceCache EXCEPT ![s] = NoSlice]\n  /\\ BumpMeshEpoch",
        "  /\\ sliceCache' = [sliceCache EXCEPT ![s] = NoSlice]\n  /\\ UNCHANGED meshEpoch",
    ),
    "free_alloc_no_slice_invalidate": (
        "  /\\ sliceCache' = [sliceCache EXCEPT ![s] = NoSlice]\n  /\\ BumpMeshEpoch",
        "  /\\ UNCHANGED sliceCache\n  /\\ BumpMeshEpoch",
    ),
    "install_stale_viewarea_gen": (
        "  /\\ LET snapMatches == pendingSnapshot.present /\\ pendingSnapshot.gen = viewAreaGen\n"
        "         needSync == graphDirty \\/ (~graphCacheValid /\\ ~snapMatches)\n"
        "         nextGen == viewAreaGen",
        "  /\\ LET snapMatches == pendingSnapshot.present\n"
        "         needSync == graphDirty \\/ (~graphCacheValid /\\ ~snapMatches)\n"
        "         nextGen == IF needSync THEN viewAreaGen ELSE IF snapMatches THEN pendingSnapshot.gen ELSE installedGen",
    ),
    "skip_cache_invalidate_on_mutate": (
        "  /\\ slotDataEpoch' = [slotDataEpoch EXCEPT ![s] = slotDataEpoch[s] + 1]\n"
        "  /\\ cacheValid' = [cacheValid EXCEPT ![s] = FALSE]",
        "  /\\ slotDataEpoch' = [slotDataEpoch EXCEPT ![s] = slotDataEpoch[s] + 1]\n"
        "  /\\ UNCHANGED cacheValid",
    ),
    "skip_mutation_epoch_recheck": (
        "               stillValid == IF mutationEpoch /= top.snapEpoch\n"
        "                             THEN (entityAlive[e] /\\ entityInBox[e])\n"
        "                             ELSE TRUE",
        "               stillValid == TRUE",
    ),
}

if mut_name not in mutations:
    raise SystemExit(f"Unknown mutation {mut_name}")
needle, replacement = mutations[mut_name]
if needle not in txt:
    raise SystemExit(f"Expected mutation site for {mut_name} not found in {src}")
(dst_dir / src.name).write_text(txt.replace(needle, replacement, 1), encoding="utf-8")
cfg = src.with_suffix(".cfg")
(dst_dir / cfg.name).write_text(cfg.read_text(encoding="utf-8"), encoding="utf-8")
PY
  local mut_log="${mut_dir}/tlc.log"
  if "${JAVA_BIN}" -XX:+UseParallelGC -Xmx512m -cp "${TLA_JAR}" tlc2.TLC \
      -workers auto -deadlock -metadir "${mut_dir}/meta" \
      -config "${mut_dir}/$(basename "${src_tla%.tla}.cfg")" \
      "${mut_dir}/$(basename "${src_tla}")" > "${mut_log}" 2>&1; then
    echo "Negative control mutation ${mut_name} unexpectedly survived!" >&2
    exit 1
  fi
  if ! grep -Fq "Error: Invariant ${expected_inv} is violated." "${mut_log}"; then
    cat "${mut_log}" >&2
    echo "Negative control ${mut_name} failed for wrong reason (expected ${expected_inv})!" >&2
    exit 1
  fi
  echo "  OK negative control (${mut_name}): TLC caught Invariant ${expected_inv} violation"
}

mutate free_alloc_no_epoch_bump formal/tla/MdiDrawCacheEpochs.tla NoFreedSliceRendered
mutate free_alloc_no_slice_invalidate formal/tla/MdiDrawCacheEpochs.tla NoFreedSliceRendered
mutate install_stale_viewarea_gen formal/tla/SectionGraphCapture.tla NoStaleGenerationInstalled
mutate skip_mutation_epoch_recheck formal/tla/WorldArenaLifecycle.tla NoRemovedOrOutOfBoundsEntityDelivered
mutate skip_cache_invalidate_on_mutate formal/tla/ConfigAndCacheEpochs.tla NoStaleContainerSkipAfterMutation

if (( SKIP_GRADLE == 1 )); then
  echo "[5/5] Skipping Gradle differential parity test (--skip-gradle)."
else
  echo "[5/5] Running Gradle JUnit 6 differential parity test (FormalSpecsParityTest) against Lean JSON vectors..."
  ./gradlew --no-daemon --max-workers=3 :common:test --rerun --tests dev.itsuki.anvil.FormalSpecsParityTest
  echo "  OK FormalSpecsParityTest passed against live Java + Zig libanvil FFM"
fi

echo "ALL ANVIL FORMAL VERIFICATION GATES PASSED."
