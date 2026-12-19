#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

TMP_BIN="$(mktemp "${TMPDIR:-/tmp}/verify-c-abi.XXXXXX")"
TMP_UNSTRIPPED_DIR="$(mktemp -d "${TMPDIR:-/tmp}/anvil-unstripped-x64.XXXXXX")"
TMP_FORMAL_CASES="$(mktemp -d "${TMPDIR:-/tmp}/anvil-formal-cases.XXXXXX")"
trap 'rm -rf "${TMP_BIN}" "${TMP_UNSTRIPPED_DIR}" "${TMP_FORMAL_CASES}"' EXIT
export ANVIL_FORMAL_CASES="${TMP_FORMAL_CASES}"

echo "[1/7] Running Lean 4 proofs, fresh JSON vector generation, and TLA+ model checking..."
./scripts/verify-formal.sh --skip-gradle --cases-out "${TMP_FORMAL_CASES}"

echo "[2/7] Running pure Zig 0.16.0 unit, boundary, fault-injection, and benchmark checks..."
(
	cd native
	zig build test
	zig build -Dtarget=x86_64-linux-gnu -Doptimize=ReleaseFast -Dstrip=false --prefix "${TMP_UNSTRIPPED_DIR}"
	zig build -Doptimize=ReleaseFast
	zig build run-bench -Doptimize=ReleaseFast
	zig build cross -Doptimize=ReleaseFast
)

echo "[3/7] Verifying 6 cross-compiled native targets, zero-libc dynamic headers, and AVX2 symbol isolation..."
UNSTRIPPED_X64_SO="${TMP_UNSTRIPPED_DIR}/lib/libanvil.so" python3 - << 'PY'
import os
import re
import shutil
import struct
import subprocess
from pathlib import Path

targets = {
    "native/zig-out/natives/linux-x86_64/libanvil.so": (("ELF 64-bit",), ("x86-64",)),
    "native/zig-out/natives/linux-aarch64/libanvil.so": (("ELF 64-bit",), ("ARM aarch64", "aarch64")),
    "native/zig-out/natives/windows-x86_64/anvil.dll": (("PE32+",), ("x86-64",)),
    "native/zig-out/natives/windows-aarch64/anvil.dll": (("PE32+",), ("ARM64", "Aarch64", "aarch64")),
    "native/zig-out/natives/macos-x86_64/libanvil.dylib": (("Mach-O 64-bit",), ("x86_64",)),
    "native/zig-out/natives/macos-aarch64/libanvil.dylib": (("Mach-O 64-bit",), ("arm64", "aarch64")),
}

def check_elf64_zero_needed(path: Path) -> None:
    data = path.read_bytes()
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        raise AssertionError(f"{path}: expected 64-bit little-endian ELF")
    e_phoff, = struct.unpack_from("<Q", data, 32)
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 54)
    PT_DYNAMIC = 2
    DT_NULL = 0
    DT_NEEDED = 1
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type, _p_flags, p_offset, _p_vaddr, _p_paddr, p_filesz, _p_memsz, _p_align = struct.unpack_from("<IIQQQQQQ", data, off)
        if p_type == PT_DYNAMIC:
            for pos in range(p_offset, p_offset + p_filesz, 16):
                d_tag, d_val = struct.unpack_from("<qQ", data, pos)
                if d_tag == DT_NULL:
                    break
                if d_tag == DT_NEEDED:
                    raise AssertionError(f"{path}: unexpected DT_NEEDED entry (d_val={d_val}); link_libc must be false")

for rel_path, expected_tokens in targets.items():
    p = Path(rel_path)
    if not p.is_file() or p.stat().st_size == 0:
        raise AssertionError(f"missing or empty native binary: {rel_path}")
    desc = subprocess.check_output(["file", "-b", str(p)], text=True).strip()
    for token_group in expected_tokens:
        if not any(tok in desc for tok in token_group):
            raise AssertionError(f"{rel_path}: expected one of {token_group} in file output, got: {desc}")
    if rel_path.endswith(".so"):
        check_elf64_zero_needed(p)
    print(f"  OK {rel_path} ({p.stat().st_size} bytes): {desc}")

objdump_bin = shutil.which("objdump")
if objdump_bin is not None:
    stripped_so = Path("native/zig-out/natives/linux-x86_64/libanvil.so")
    unstripped_so = Path(os.environ["UNSTRIPPED_X64_SO"])
    stripped_dis = subprocess.run([objdump_bin, "-d", str(stripped_so)], capture_output=True, text=True)
    unstripped_dis = subprocess.run([objdump_bin, "-d", str(unstripped_so)], capture_output=True, text=True)
    if stripped_dis.returncode == 0 and unstripped_dis.returncode == 0:
        stripped_ymm = sum(1 for ln in stripped_dis.stdout.splitlines() if "%ymm" in ln)
        stripped_zmm = sum(1 for ln in stripped_dis.stdout.splitlines() if "%zmm" in ln)
        if stripped_zmm != 0:
            raise AssertionError(f"{stripped_so}: unexpected %zmm AVX-512 instructions ({stripped_zmm})")
        if stripped_ymm == 0:
            raise AssertionError(f"{stripped_so}: expected >0 %ymm AVX2 instructions, got 0")

        current_sym = "<none>"
        leaked = {}
        isolated_ymm = 0
        sym_re = re.compile(r"^[0-9a-f]+\s+<([^>]+)>:")
        for line in unstripped_dis.stdout.splitlines():
            m = sym_re.match(line)
            if m:
                current_sym = m.group(1)
                continue
            if "%zmm" in line:
                raise AssertionError(f"{unstripped_so}: unexpected %zmm instruction in {current_sym}: {line}")
            if "%ymm" in line:
                if current_sym.startswith("avx2_"):
                    isolated_ymm += 1
                else:
                    leaked[current_sym] = leaked.get(current_sym, 0) + 1
        if leaked:
            raise AssertionError(f"AVX/AVX2 %ymm instructions leaked outside avx2_* modules: {leaked}")
        if isolated_ymm == 0:
            raise AssertionError(f"{unstripped_so}: expected >0 isolated %ymm instructions in avx2_* modules")
        print(
            f"  OK AVX2 %ymm isolation verified: {stripped_ymm} stripped / {isolated_ymm} unstripped ReleaseFast "
            f"%ymm instructions strictly inside avx2_*, 0 %zmm"
        )
PY

echo "[4/7] Verifying C-ABI struct layout and symbol linkage via zig cc..."
HOST_LIB_DIR="${ROOT_DIR}/native/zig-out/lib"
zig cc scripts/verify-c-abi.c \
	-Inative/include \
	-L"${HOST_LIB_DIR}" \
	-lanvil \
	-Wl,-rpath,"${HOST_LIB_DIR}" \
	-o "${TMP_BIN}"
"${TMP_BIN}"

echo "[5/7] Running Gradle JUnit 6 FFM tests, headless Fabric + NeoForge 26.4 GameTestServers, and JAR builds..."
rm -rf fabric/runs/gametest/anvil-bench-*.json fabric/runs/gametest/world neoforge/runs/gametest/anvil-bench-*.json neoforge/runs/gametest/world
./gradlew :common:test --rerun :fabric:runGameTest :neoforge:runGameTestServer :fabric:build :neoforge:build

echo "[6/7] Verifying dual-loader Mixin bytecode targets, benchmark JSON reports, JAR class hygiene, and 6-target native SHA-256 digests..."
python3 scripts/verify-mixin-targets.py --self-test
python3 - << 'PY'
import hashlib
import json
import os
import shutil
import subprocess
import zipfile
from pathlib import Path

expected_natives = [
    "natives/linux-x86_64/libanvil.so",
    "natives/linux-aarch64/libanvil.so",
    "natives/windows-x86_64/anvil.dll",
    "natives/windows-aarch64/anvil.dll",
    "natives/macos-x86_64/libanvil.dylib",
    "natives/macos-aarch64/libanvil.dylib",
]

native_digests = {}
for rel in expected_natives:
    src = Path("native/zig-out") / rel
    native_digests[rel] = hashlib.sha256(src.read_bytes()).hexdigest()

def validate_base_report(path: Path) -> dict:
    if not path.is_file():
        raise AssertionError(f"missing benchmark report: {path}")
    report = json.loads(path.read_text())
    if report.get("error_count") != 0:
        raise AssertionError(f"{path}: non-zero error_count: {report}")
    if report.get("checksum_matched") is not True:
        raise AssertionError(f"{path}: checksum_matched is not true: {report}")
    if report.get("measured_pairs", 0) < 7:
        raise AssertionError(f"{path}: measured_pairs < 7: {report}")
    if report.get("work_counters", {}).get("queries_executed", 0) <= 0:
        raise AssertionError(f"{path}: zero queries_executed: {report}")
    if report.get("server_tick_ms", {}).get("queries_per_tick", 0) <= 0:
        raise AssertionError(f"{path}: zero server_tick queries_per_tick: {report}")
    return report

def validate_slice_report(path: Path) -> dict:
    if not path.is_file():
        raise AssertionError(f"missing slice benchmark report: {path}")
    report = json.loads(path.read_text())
    if report.get("error_count") != 0:
        raise AssertionError(f"{path}: non-zero error_count: {report}")
    if report.get("checksum_matched") is not True:
        raise AssertionError(f"{path}: checksum_matched is not true: {report}")
    if report.get("measured_pairs", 0) < 7:
        raise AssertionError(f"{path}: measured_pairs < 7: {report}")
    work_counters = report.get("work_counters")
    if isinstance(work_counters, dict):
        if not any(isinstance(v, (int, float)) and v > 0 for v in work_counters.values()):
            raise AssertionError(f"{path}: expected at least one non-zero counter in work_counters: {report}")
    return report

Path("bench/results").mkdir(parents=True, exist_ok=True)
update_base = os.environ.get("ANVIL_UPDATE_BASE_BENCH") == "1"
update_slice = os.environ.get("ANVIL_UPDATE_SLICE_BENCH") == "1"

for bench_path, tracked_dest in [
    (Path("fabric/runs/gametest/anvil-bench-fabric.json"), Path("bench/results/fabric-26.4.json")),
    (Path("neoforge/runs/gametest/anvil-bench-neoforge.json"), Path("bench/results/neoforge-26.4.json")),
]:
    report = validate_base_report(bench_path)
    if update_base:
        shutil.copyfile(bench_path, tracked_dest)
    else:
        validate_base_report(tracked_dest)
    mode_tag = "updated" if update_base else "preserved-tracked"
    print(
        f"  OK {bench_path} ({mode_tag} {tracked_dest}): query_speedup={report['speedup_ratio']}x "
        f"(Java {report['fallback_java_ms']['median']} ms -> Zig {report['active_native_ms']['median']} ms), "
        f"server_tick={report['server_tick_ms']['fallback_java_median']} ms -> "
        f"{report['server_tick_ms']['active_native_median']} ms"
    )

slices = ("worldgen", "lightredstone", "asset", "network", "spatialv2")
loaders = ("fabric", "neoforge")
for slice_name in slices:
    for loader in loaders:
        run_slice = Path(f"{loader}/runs/gametest/anvil-bench-{slice_name}-{loader}.json")
        tracked_slice = Path(f"bench/results/{slice_name}-{loader}-26.4.json")
        if run_slice.is_file():
            s_report = validate_slice_report(run_slice)
            if update_slice:
                shutil.copyfile(run_slice, tracked_slice)
            slice_tag = "copied-to-tracked" if update_slice else "verified-fresh"
            print(
                f"  OK {run_slice} ({slice_tag}): "
                f"pairs={s_report.get('measured_pairs')} speedup={s_report.get('speedup_ratio', 'n/a')}"
            )
        if tracked_slice.is_file():
            validate_slice_report(tracked_slice)
            if not run_slice.is_file():
                raise AssertionError(
                    f"tracked slice report {tracked_slice} exists without fresh GameTest output {run_slice}"
                )

for loader, pattern in [
    ("fabric", "fabric/build/libs/anvil-fabric-*.jar"),
    ("neoforge", "neoforge/build/libs/anvil-neoforge-*.jar"),
]:
    jars = [
        p for p in sorted(Path(".").glob(pattern))
        if not p.name.endswith("-sources.jar") and not p.name.endswith("-dev.jar")
    ]
    if len(jars) != 1:
        raise AssertionError(f"expected exactly 1 distributable {loader} JAR matching {pattern}, found: {jars}")
    jar_path = jars[0]
    jar_tf_entries = subprocess.check_output(["jar", "tf", str(jar_path)], text=True).splitlines()
    forbidden = [e for e in jar_tf_entries if "/harness/" in e or "/gametest/" in e]
    if forbidden:
        raise AssertionError(f"{jar_path}: leaked test or benchmark harness classes into production JAR: {forbidden}")
    with zipfile.ZipFile(jar_path, "r") as zf:
        names = set(zf.namelist())
        for rel in expected_natives:
            if rel not in names:
                raise AssertionError(f"{jar_path}: missing bundled native {rel}")
            digest = hashlib.sha256(zf.read(rel)).hexdigest()
            if digest != native_digests[rel]:
                raise AssertionError(f"{jar_path}: SHA-256 mismatch for {rel}")
    print(f"  OK {jar_path} ({jar_path.stat().st_size} bytes): 0 harness/gametest classes, all 6 natives verified by SHA-256")
PY

if [[ "$(uname -s)" == "Linux" ]]; then
	echo "[7/7] Running headless Wayland client GameTests across Vulkan and OpenGL backends..."
	./scripts/verify-client.sh
else
	echo "[7/7] Skipping Linux headless Wayland client GameTests on $(uname -s)..."
fi

echo "ALL ANVIL VERIFICATION GATES PASSED."
