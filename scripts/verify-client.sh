#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

XDG_RUNTIME_DIR="$(mktemp -d "${TMPDIR:-/tmp}/anvil-wayland.XXXXXX")"
STAGE_JSON_DIR="$(mktemp -d "${TMPDIR:-/tmp}/anvil-client-reports.XXXXXX")"
chmod 0700 "${XDG_RUNTIME_DIR}"
export XDG_RUNTIME_DIR
export WAYLAND_DISPLAY="wayland-anvil"
export SDL_VIDEO_DRIVER="wayland"
export SDL_AUDIODRIVER="dummy"

WESTON_PID=""
cleanup() {
	if [[ -n "${WESTON_PID}" ]] && kill -0 "${WESTON_PID}" 2>/dev/null; then
		kill "${WESTON_PID}" 2>/dev/null || true
		wait "${WESTON_PID}" 2>/dev/null || true
	fi
	rm -rf "${XDG_RUNTIME_DIR}" "${STAGE_JSON_DIR}"
}
trap cleanup EXIT

EXTRA_GRADLE_ARGS=()
HAS_HW_VULKAN=0
if command -v vulkaninfo >/dev/null 2>&1 && vulkaninfo --summary 2>/dev/null | grep -qE 'PHYSICAL_DEVICE_TYPE_(INTEGRATED|DISCRETE|VIRTUAL)_GPU'; then
	HAS_HW_VULKAN=1
fi

if [[ "${ANVIL_FORCE_SOFTWARE_GL:-0}" != "1" && "${HAS_HW_VULKAN}" == "1" && -r /dev/dri/renderD128 && -w /dev/dri/renderD128 ]]; then
	RENDER_MODE="hardware-drm"
	weston --backend=headless --renderer=gl --width=1280 --height=720 --socket="${WAYLAND_DISPLAY}" --idle-time=0 --no-config >/dev/null 2>&1 &
	WESTON_PID=$!
else
	RENDER_MODE="software-mesa"
	export LIBGL_ALWAYS_SOFTWARE=1
	if [[ -n "${VK_DRIVER_FILES:-}" ]]; then
		LVP_ONLY="$(tr ':' '\n' <<< "${VK_DRIVER_FILES}" | grep 'lvp_icd' | paste -sd ':' - || true)"
		if [[ -n "${LVP_ONLY}" ]]; then
			export VK_DRIVER_FILES="${LVP_ONLY}"
		fi
	fi
	EXTRA_GRADLE_ARGS+=("-Drenderpearl.vulkan.allowcpudevice=true")
	weston --backend=headless --width=1280 --height=720 --socket="${WAYLAND_DISPLAY}" --idle-time=0 --no-config >/dev/null 2>&1 &
	WESTON_PID=$!
fi

for _ in $(seq 1 50); do
	if [[ -S "${XDG_RUNTIME_DIR}/${WAYLAND_DISPLAY}" ]]; then
		break
	fi
	if ! kill -0 "${WESTON_PID}" 2>/dev/null; then
		echo "weston exited prematurely in mode ${RENDER_MODE}" >&2
		exit 1
	fi
	sleep 0.1
done

if [[ ! -S "${XDG_RUNTIME_DIR}/${WAYLAND_DISPLAY}" ]]; then
	echo "timed out waiting for weston socket ${XDG_RUNTIME_DIR}/${WAYLAND_DISPLAY}" >&2
	exit 1
fi

read -r -a BACKENDS <<< "${ANVIL_CLIENT_BACKENDS:-vulkan opengl}"
read -r -a LOADERS <<< "${ANVIL_CLIENT_LOADERS:-fabric neoforge}"
rm -rf fabric/runs/clientGameTest/anvil-bench-client-*.json neoforge/runs/clientGameTest/anvil-bench-client-*.json

for loader in "${LOADERS[@]}"; do
	for backend in "${BACKENDS[@]}"; do
		if [[ "${loader}" == "fabric" ]]; then
			echo "[client-verify] Running :fabric:runClientGameTest (mode=${RENDER_MODE}, backend=${backend})..."
			./gradlew :fabric:runClientGameTest --rerun \
				"-Danvil.client.graphicsBackend=${backend}" \
				"${EXTRA_GRADLE_ARGS[@]}"
			shopt -s nullglob
			for rpt in fabric/runs/clientGameTest/anvil-bench-client-*-fabric-"${backend}".json; do
				cp -f "${rpt}" "${STAGE_JSON_DIR}/"
			done
			shopt -u nullglob
		elif [[ "${loader}" == "neoforge" ]]; then
			echo "[client-verify] Running :neoforge:runClientGameTest (mode=${RENDER_MODE}, backend=${backend})..."
			./gradlew :neoforge:runClientGameTest --rerun \
				"-Danvil.client.graphicsBackend=${backend}" \
				"${EXTRA_GRADLE_ARGS[@]}"
			shopt -s nullglob
			for rpt in neoforge/runs/clientGameTest/anvil-bench-client-*-neoforge-"${backend}".json; do
				cp -f "${rpt}" "${STAGE_JSON_DIR}/"
			done
			shopt -u nullglob
		else
			echo "Unknown client loader: ${loader}" >&2
			exit 1
		fi
	done
done

mkdir -p fabric/runs/clientGameTest neoforge/runs/clientGameTest
shopt -s nullglob
for staged in "${STAGE_JSON_DIR}"/*-fabric-*.json; do
	cp -f "${staged}" fabric/runs/clientGameTest/
done
for staged in "${STAGE_JSON_DIR}"/*-neoforge-*.json; do
	cp -f "${staged}" neoforge/runs/clientGameTest/
done
shopt -u nullglob

RENDER_MODE_ENV="${RENDER_MODE}" BACKENDS_ENV="${BACKENDS[*]}" LOADERS_ENV="${LOADERS[*]}" python3 - << 'PY'
import json
import os
import shutil
from pathlib import Path

render_mode = os.environ["RENDER_MODE_ENV"]
backends = os.environ["BACKENDS_ENV"].split()
loaders = os.environ["LOADERS_ENV"].split()
update_slice = os.environ.get("ANVIL_UPDATE_SLICE_BENCH") == "1"
force_sw = os.environ.get("ANVIL_FORCE_SOFTWARE_GL") == "1"

Path("bench/results").mkdir(parents=True, exist_ok=True)

for loader in loaders:
    if loader == "fabric":
        run_dir = Path("fabric/runs/clientGameTest")
        for backend in backends:
            spine_path = run_dir / f"anvil-bench-client-spine-fabric-{backend}.json"
            if not spine_path.is_file():
                raise AssertionError(f"missing spine client report for backend={backend}: {spine_path}")

            reports = sorted(run_dir.glob(f"anvil-bench-client-*-fabric-{backend}.json"))
            if not reports:
                raise AssertionError(f"no client reports emitted for backend={backend}")

            for rpt_path in reports:
                report = json.loads(rpt_path.read_text())
                if report.get("error_count") != 0:
                    raise AssertionError(f"{rpt_path}: non-zero error_count: {report}")
                if report.get("checksum_matched") is not True:
                    raise AssertionError(f"{rpt_path}: checksum_matched is not True: {report}")
                if report.get("screenshot_mse") != 0.0:
                    raise AssertionError(f"{rpt_path}: expected screenshot_mse == 0.0, got {report.get('screenshot_mse')}")
                if report.get("fault_controls_passed", 0) < 1:
                    raise AssertionError(f"{rpt_path}: expected fault_controls_passed >= 1, got {report}")
                if report.get("measured_pairs", 0) < 7:
                    raise AssertionError(f"{rpt_path}: expected measured_pairs >= 7, got {report}")
                counters = report.get("work_counters")
                if not isinstance(counters, dict) or not any(isinstance(v, (int, float)) and v > 0 for v in counters.values()):
                    raise AssertionError(f"{rpt_path}: expected positive work_counters: {report}")

                slice_name = report.get("slice", "")
                if slice_name == "spine":
                    if counters.get("active_client_modules") != 10:
                        raise AssertionError(f"{rpt_path}: expected 10 active_client_modules, got {counters}")
                    if force_sw and "llvmpipe" not in report.get("device_name", "").lower():
                        raise AssertionError(
                            f"{rpt_path}: ANVIL_FORCE_SOFTWARE_GL=1 expected llvmpipe device, got {report.get('device_name')}"
                        )
                elif slice_name:
                    tracked_dest = Path(f"bench/results/client-{slice_name}-fabric-{backend}-26.4.json")
                    if update_slice:
                        shutil.copyfile(rpt_path, tracked_dest)

                print(
                    f"  OK {rpt_path} (mode={render_mode}, backend={report.get('active_backend')}, "
                    f"device={report.get('device_name')}, mse={report.get('screenshot_mse')}, "
                    f"faults={report.get('fault_controls_passed')}, pairs={report.get('measured_pairs')}, "
                    f"speedup={report.get('speedup_ratio')}x)"
                )
    elif loader == "neoforge":
        run_dir = Path("neoforge/runs/clientGameTest")
        for backend in backends:
            smoke_path = run_dir / f"anvil-bench-client-smoke-neoforge-{backend}.json"
            if not smoke_path.is_file():
                raise AssertionError(f"missing NeoForge client smoke report for backend={backend}: {smoke_path}")
            report = json.loads(smoke_path.read_text())
            if report.get("error_count") != 0:
                raise AssertionError(f"{smoke_path}: non-zero error_count: {report}")
            if report.get("mixin_audit_passed") is not True:
                raise AssertionError(f"{smoke_path}: mixin_audit_passed is not True: {report}")
            if report.get("video_screen_opened") is not True or report.get("shader_screen_opened") is not True:
                raise AssertionError(f"{smoke_path}: Anvil settings screens did not open: {report}")
            counters = report.get("work_counters", {})
            if counters.get("active_client_modules") != 10:
                raise AssertionError(f"{smoke_path}: expected 10 active_client_modules, got {counters}")
            if counters.get("rendered_sections", 0) <= 0:
                raise AssertionError(f"{smoke_path}: expected >0 rendered_sections, got {counters}")
            if counters.get("terrain_meshed_sections", 0) <= 0 or counters.get("terrain_quads_emitted", 0) <= 0:
                raise AssertionError(f"{smoke_path}: expected positive native terrain mesher counters, got {counters}")
            if force_sw and "llvmpipe" not in report.get("device_name", "").lower():
                raise AssertionError(
                    f"{smoke_path}: ANVIL_FORCE_SOFTWARE_GL=1 expected llvmpipe device, got {report.get('device_name')}"
                )
            print(
                f"  OK {smoke_path} (mode={render_mode}, backend={report.get('active_backend')}, "
                f"device={report.get('device_name')}, active_modules={counters.get('active_client_modules')}, "
                f"rendered_sections={counters.get('rendered_sections')}, "
                f"meshed_sections={counters.get('terrain_meshed_sections')}, "
                f"quads={counters.get('terrain_quads_emitted')})"
            )
PY
