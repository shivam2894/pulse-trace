#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — Phase 13D-3 Native Linux OBI Benchmark
# Reproduces the Phase 12D go_app -> node_app workload on a native Linux host
# using otel/ebpf-instrument:v1.0.0 and ephemeral local containers only.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ITERATIONS="${BENCH_ITERATIONS:-3}"
REQUEST_COUNT="${BENCH_REQUEST_COUNT:-30000}"
CONCURRENCY="${BENCH_CONCURRENCY:-10}"
OBI_PROFILE="${BENCH_OBI_PROFILE:-standard-excl-proxies}"
WARMUP_REQUESTS="${BENCH_WARMUP_REQUESTS:-30}"
SAMPLE_INTERVAL_SEC="${BENCH_SAMPLE_INTERVAL_SEC:-0.25}"
MIN_SAMPLES_PER_ITERATION="${BENCH_MIN_SAMPLES:-5}"
MIN_DURATION_SEC="${BENCH_MIN_DURATION_SEC:-2.0}"
COOLDOWN_SEC="${BENCH_COOLDOWN_SEC:-12}"
ENABLE_PERF="${BENCH_ENABLE_PERF:-true}"
ENABLE_OBI_PPROF="${BENCH_ENABLE_OBI_PPROF:-false}"
OUT_DIR="${BENCH_OUT_DIR:-/tmp/phase-13d-obi-benchmark}"

OBI_IMAGE="otel/ebpf-instrument:v1.0.0@sha256:a68d70e934260f72540f157ccf4fb4adfa38f11de060d7d905696dad6a3fca02"
OTELCOL_IMAGE="otel/opentelemetry-collector-contrib:0.167.0@sha256:f563e1c93442c64c14b6922c9ec92ef611b74af509987e17014e685d64f2b8d0"
NODE_IMAGE="node:20-alpine"
GO_IMAGE="golang:1.23-alpine"

mkdir -p "${OUT_DIR}/otelcol-out"
chmod 777 "${OUT_DIR}/otelcol-out"

STATUS="BLOCKED"
STATUS_REASON="Benchmark did not complete."

cleanup() {
  local rc=$?
  if docker ps -a --format '{{.Names}}' 2>/dev/null | grep -qx 'pt-bench-obi'; then
    docker inspect --format 'status={{.State.Status}} exit={{.State.ExitCode}}' pt-bench-obi > "${OUT_DIR}/cleanup_obi_status.txt" 2>&1 || true
    docker logs pt-bench-obi > "${OUT_DIR}/cleanup_obi.log" 2>&1 || true
  fi
  docker logs pt-bench-otelcol > "${OUT_DIR}/otelcol-delivery.log" 2>&1 || true
  docker logs pt-bench-go > "${OUT_DIR}/workload-go.log" 2>&1 || true
  docker logs pt-bench-node > "${OUT_DIR}/workload-node.log" 2>&1 || true
  docker rm -f pt-bench-obi pt-bench-otelcol pt-bench-go pt-bench-node 2>/dev/null || true
  docker network rm pt-bench-net 2>/dev/null || true

  if [[ ! -f "${OUT_DIR}/assessment.json" ]]; then
    python3 - "${OUT_DIR}" "${STATUS}" "${STATUS_REASON}" "${rc}" <<'PY'
import json, os, sys
out_dir, status, reason, rc = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4])
if status not in ("PASS", "BLOCKED", "FAIL"):
    status = "BLOCKED"
if rc != 0 and reason == "Benchmark did not complete.":
    reason = f"Aborted unexpectedly with exit code {rc}."
with open(os.path.join(out_dir, "assessment.json"), "w") as fp:
    json.dump({"status": status, "reason": reason}, fp, indent=2)
with open(os.path.join(out_dir, "summary.md"), "w") as fp:
    fp.write(f"# Phase 13D-3 Native Linux OBI Benchmark Summary\n\n- **Status:** {status}\n- **Reason:** {reason}\n")
PY
  fi
}
trap cleanup EXIT

run_bpftool_json() {
  local subcmd="$1"
  local out_json="$2"
  local err_log="$3"
  local raw=""
  local rc=0

  if [[ "$(id -u)" -eq 0 ]]; then
    raw="$(bpftool "${subcmd}" show -j 2>"${err_log}")" || rc=$?
  elif command -v sudo >/dev/null 2>&1 && sudo -n true 2>/dev/null; then
    raw="$(sudo -n bpftool "${subcmd}" show -j 2>"${err_log}")" || rc=$?
  else
    raw="$(bpftool "${subcmd}" show -j 2>"${err_log}")" || rc=$?
  fi

  if [[ ${rc} -ne 0 ]] || [[ -z "${raw}" ]]; then
    echo "bpftool ${subcmd} show -j failed (rc=${rc})" >> "${err_log}"
    return 1
  fi
  if ! printf '%s' "${raw}" | python3 -c "import json,sys; d=json.load(sys.stdin); assert isinstance(d, list)" 2>>"${err_log}"; then
    echo "bpftool ${subcmd} show -j returned invalid JSON" >> "${err_log}"
    return 1
  fi
  printf '%s' "${raw}" > "${out_json}"
  return 0
}

write_preflight() {
  local kernel_rel arch os_name btf_bytes bpffs_type bpffs_mount
  kernel_rel="$(uname -r)"
  arch="$(uname -m)"
  os_name="$(uname -s)"
  btf_bytes="$(stat -c %s /sys/kernel/btf/vmlinux 2>/dev/null || echo 0)"
  bpffs_type="$(stat -f -c %T /sys/fs/bpf 2>/dev/null || echo missing)"
  bpffs_mount="$(grep -E '\s/sys/fs/bpf\s' /proc/mounts 2>/dev/null || true)"

  {
    echo "=== Runner & Kernel Preflight ==="
    echo "timestamp_utc=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    echo "uname_a=$(uname -a)"
    echo "os=${os_name}"
    echo "arch=${arch}"
    echo "kernel_release=${kernel_rel}"
    echo "btf_vmlinux_bytes=${btf_bytes}"
    echo "bpffs_type=${bpffs_type}"
    echo "bpffs_mount=${bpffs_mount}"
    echo "cgroup_fs=$(stat -fc %T /sys/fs/cgroup 2>/dev/null || echo unknown)"
    echo "nproc=$(nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo unknown)"
    echo "bpftool_path=$(command -v bpftool || echo missing)"
    echo "--- /etc/os-release ---"
    cat /etc/os-release 2>/dev/null || true
    echo "--- lscpu ---"
    lscpu 2>/dev/null | head -n 25 || true
    echo "--- free -m ---"
    free -m 2>/dev/null || true
    echo "--- docker version & info ---"
    docker version 2>/dev/null || true
    docker info --format 'OSType={{.OSType}} Kernel={{.KernelVersion}} Arch={{.Architecture}} CgroupDriver={{.CgroupDriver}} CgroupVersion={{.CgroupVersion}}' 2>/dev/null || true
    echo "--- capsh --print ---"
    capsh --print 2>/dev/null || true
  } > "${OUT_DIR}/preflight.txt"

  if [[ "${os_name}" != "Linux" ]] || [[ "${arch}" != "x86_64" ]]; then
    STATUS="BLOCKED"
    STATUS_REASON="Host is ${os_name}/${arch}; native Linux x86_64 required."
    return 1
  fi
  if echo "${kernel_rel}" | grep -qi "linuxkit"; then
    STATUS="BLOCKED"
    STATUS_REASON="Detected macOS Docker Desktop LinuxKit VM (${kernel_rel}); native Linux required."
    return 1
  fi

  local major minor
  major="$(echo "${kernel_rel}" | cut -d. -f1)"
  minor="$(echo "${kernel_rel}" | cut -d. -f2 | sed 's/[^0-9].*//')"
  if (( major < 5 || (major == 5 && minor < 15) )); then
    STATUS="BLOCKED"
    STATUS_REASON="Kernel ${kernel_rel} is below minimum 5.15."
    return 1
  fi
  if [[ ! -r /sys/kernel/btf/vmlinux ]] || (( btf_bytes <= 0 )); then
    STATUS="BLOCKED"
    STATUS_REASON="/sys/kernel/btf/vmlinux missing or empty."
    return 1
  fi
  if [[ -z "${bpffs_mount}" ]] || ! echo "${bpffs_type}" | grep -qi "bpf"; then
    STATUS="BLOCKED"
    STATUS_REASON="/sys/fs/bpf is not mounted as bpf filesystem (type=${bpffs_type})."
    return 1
  fi
  if ! command -v bpftool >/dev/null 2>&1; then
    STATUS="BLOCKED"
    STATUS_REASON="bpftool is unavailable; cannot verify real eBPF program attachment."
    return 1
  fi
  return 0
}

start_workloads() {
  docker network create pt-bench-net >/dev/null

  cat <<'EOF' > "${OUT_DIR}/otelcol-bench.yaml"
receivers:
  otlp:
    protocols:
      grpc:
        endpoint: 0.0.0.0:4317
exporters:
  file:
    path: /otelcol-out/telemetry.json
  debug:
    verbosity: basic
service:
  pipelines:
    traces:
      receivers: [otlp]
      exporters: [file, debug]
    metrics:
      receivers: [otlp]
      exporters: [file, debug]
EOF

  docker pull "${OTELCOL_IMAGE}" >/dev/null
  docker pull "${NODE_IMAGE}" >/dev/null
  docker pull "${GO_IMAGE}" >/dev/null

  docker run -d --name pt-bench-otelcol --network pt-bench-net \
    -p 127.0.0.1:14317:4317 \
    -v "${OUT_DIR}/otelcol-bench.yaml:/etc/otelcol/config.yaml:ro" \
    -v "${OUT_DIR}/otelcol-out:/otelcol-out" \
    "${OTELCOL_IMAGE}" --config=/etc/otelcol/config.yaml >/dev/null

  cat <<'EOF' > "${OUT_DIR}/node_app.js"
const http = require('http');
const server = http.createServer((req, res) => {
  if (req.url === '/health') {
    res.writeHead(200, {'Content-Type': 'application/json'});
    return res.end('{"status":"ok"}');
  }
  let acc = 0;
  for (let i = 0; i < 1500; i++) acc += (i * 3) % 7;
  res.writeHead(200, {'Content-Type': 'application/json'});
  res.end(JSON.stringify({ service: 'node_app', acc }));
});
server.listen(3001, '0.0.0.0', () => console.log('node_app listening on 3001'));
EOF

  docker run -d --name pt-bench-node --network pt-bench-net \
    -e OTEL_SERVICE_NAME=node_app \
    -v "${OUT_DIR}/node_app.js:/app/server.js:ro" \
    "${NODE_IMAGE}" node /app/server.js >/dev/null

  cat <<'EOF' > "${OUT_DIR}/go_app.go"
package main

import (
	"fmt"
	"io"
	"net/http"
	"os"
	"time"
)

func main() {
	target := os.Getenv("NODE_URL")
	if target == "" {
		target = "http://pt-bench-node:3001/work"
	}
	transport := &http.Transport{
		MaxIdleConns:        100,
		MaxIdleConnsPerHost: 100,
		IdleConnTimeout:     90 * time.Second,
	}
	client := &http.Client{
		Transport: transport,
		Timeout:   5 * time.Second,
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/health", func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte("ok"))
	})
	mux.HandleFunc("/api/work", func(w http.ResponseWriter, r *http.Request) {
		resp, err := client.Get(target)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadGateway)
			return
		}
		defer resp.Body.Close()
		body, _ := io.ReadAll(resp.Body)
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(resp.StatusCode)
		_, _ = fmt.Fprintf(w, `{"upstream":"go_app","downstream":%s}`, string(body))
	})
	fmt.Println("go_app listening on 8081")
	_ = http.ListenAndServe(":8081", mux)
}
EOF

  docker run -d --name pt-bench-go --network pt-bench-net -p 127.0.0.1:18081:8081 \
    -e NODE_URL=http://pt-bench-node:3001/work \
    -e OTEL_SERVICE_NAME=go_app \
    -v "${OUT_DIR}/go_app.go:/app/main.go:ro" \
    "${GO_IMAGE}" sh -c 'cd /app && go build -o /tmp/go_app main.go && exec /tmp/go_app' >/dev/null

  for _ in $(seq 1 45); do
    if curl -fsS http://127.0.0.1:18081/api/work >/dev/null 2>&1; then
      break
    fi
    sleep 1
  done
  curl -fsS http://127.0.0.1:18081/api/work >/dev/null

  {
    echo "go_image=$(docker inspect --format '{{.Config.Image}} {{.Image}}' pt-bench-go)"
    echo "go_digest=$(docker inspect --format '{{.RepoDigests}}' "${GO_IMAGE}")"
    echo "node_image=$(docker inspect --format '{{.Config.Image}} {{.Image}}' pt-bench-node)"
    echo "node_digest=$(docker inspect --format '{{.RepoDigests}}' "${NODE_IMAGE}")"
    echo "otelcol_image=$(docker inspect --format '{{.Config.Image}} {{.Image}}' pt-bench-otelcol)"
    echo "otelcol_digest=$(docker inspect --format '{{.RepoDigests}}' "${OTELCOL_IMAGE}")"
  } > "${OUT_DIR}/workload-images.txt"
}

restart_app_workloads() {
  docker rm -f pt-bench-go pt-bench-node >/dev/null 2>&1 || true
  if (( COOLDOWN_SEC > 0 )); then
    sleep "${COOLDOWN_SEC}"
  fi

  docker run -d --name pt-bench-node --network pt-bench-net \
    -e OTEL_SERVICE_NAME=node_app \
    -v "${OUT_DIR}/node_app.js:/app/server.js:ro" \
    "${NODE_IMAGE}" node /app/server.js >/dev/null

  docker run -d --name pt-bench-go --network pt-bench-net -p 127.0.0.1:18081:8081 \
    -e NODE_URL=http://pt-bench-node:3001/work \
    -e OTEL_SERVICE_NAME=go_app \
    -v "${OUT_DIR}/go_app.go:/app/main.go:ro" \
    "${GO_IMAGE}" sh -c 'cd /app && go build -o /tmp/go_app main.go && exec /tmp/go_app' >/dev/null

  for _ in $(seq 1 45); do
    if curl -fsS http://127.0.0.1:18081/api/work >/dev/null 2>&1; then
      break
    fi
    sleep 1
  done
  curl -fsS http://127.0.0.1:18081/api/work >/dev/null
}

verify_obi_caps_and_attachment() {
  local iter="$1"
  local obi_pid
  obi_pid="$(docker inspect --format '{{.State.Pid}}' pt-bench-obi)"
  if [[ -z "${obi_pid}" ]] || (( obi_pid <= 0 )); then
    STATUS="BLOCKED"
    STATUS_REASON="Unable to resolve host PID for pt-bench-obi in iteration ${iter}."
    return 1
  fi

  local cap_status_file="${OUT_DIR}/iter-${iter}_obi-proc-status.txt"
  local cap_json="${OUT_DIR}/iter-${iter}_capabilities-check.json"
  cat "/proc/${obi_pid}/status" > "${cap_status_file}" 2>/dev/null || true

  if ! PYTHONPATH="${SCRIPT_DIR}" python3 - "${cap_status_file}" "${cap_json}" <<'PY'
import json, sys, benchmark_lib
txt = open(sys.argv[1]).read() if __import__("os").path.exists(sys.argv[1]) else ""
res = benchmark_lib.decode_caps_from_status_text(txt)
with open(sys.argv[2], "w") as fp:
    json.dump(res, fp, indent=2)
if not res["ok"]:
    sys.exit(1)
PY
  then
    STATUS="BLOCKED"
    STATUS_REASON="Effective capabilities missing in OBI container (iteration ${iter}); see iter-${iter}_capabilities-check.json."
    return 1
  fi

  local bpftool_err="${OUT_DIR}/iter-${iter}_bpftool_errors.log"
  local progs_after="${OUT_DIR}/iter-${iter}_bpftool_progs_after.json"
  local links_after="${OUT_DIR}/iter-${iter}_bpftool_links_after.json"
  local perf_after="${OUT_DIR}/iter-${iter}_bpftool_perf_after.json"
  local net_after="${OUT_DIR}/iter-${iter}_bpftool_net_after.json"
  local attach_json="${OUT_DIR}/iter-${iter}_ebpf_attachment.json"

  if ! run_bpftool_json prog "${progs_after}" "${bpftool_err}" \
    || ! run_bpftool_json link "${links_after}" "${bpftool_err}" \
    || ! run_bpftool_json perf "${perf_after}" "${bpftool_err}" \
    || ! run_bpftool_json net "${net_after}" "${bpftool_err}"; then
    PYTHONPATH="${SCRIPT_DIR}" python3 - "${attach_json}" "${bpftool_err}" <<'PY'
import json, sys, benchmark_lib
res = benchmark_lib.correlate_ebpf_attachment(None, None, None, None, None, None, None, None, cmd_ok=False, cmd_error=open(sys.argv[2]).read().strip())
with open(sys.argv[1], "w") as fp:
    json.dump(res, fp, indent=2)
PY
    STATUS="BLOCKED"
    STATUS_REASON="bpftool post-start inspection failed in iteration ${iter}; see iter-${iter}_bpftool_errors.log."
    return 1
  fi

  if ! PYTHONPATH="${SCRIPT_DIR}" python3 - \
      "${OUT_DIR}/iter-${iter}_bpftool_progs_before.json" "${progs_after}" \
      "${OUT_DIR}/iter-${iter}_bpftool_links_before.json" "${links_after}" \
      "${OUT_DIR}/iter-${iter}_bpftool_perf_before.json" "${perf_after}" \
      "${OUT_DIR}/iter-${iter}_bpftool_net_before.json" "${net_after}" \
      "${attach_json}" "${obi_pid}" <<'PY'
import json, subprocess, sys, benchmark_lib
obi_root_pid = int(sys.argv[10])
obi_pids = {obi_root_pid}
try:
    children = subprocess.check_output(["pgrep", "-P", str(obi_root_pid)], text=True, timeout=2).strip().splitlines()
    for c in children:
        if c.strip().isdigit():
            obi_pids.add(int(c.strip()))
except Exception:
    pass
res = benchmark_lib.correlate_ebpf_attachment(
    json.load(open(sys.argv[1])), json.load(open(sys.argv[2])),
    json.load(open(sys.argv[3])), json.load(open(sys.argv[4])),
    json.load(open(sys.argv[5])), json.load(open(sys.argv[6])),
    json.load(open(sys.argv[7])), json.load(open(sys.argv[8])),
    obi_pids=obi_pids,
    cmd_ok=True,
)
with open(sys.argv[9], "w") as fp:
    json.dump(res, fp, indent=2)
if res["classification"] != "ATTACHED_AND_ATTRIBUTED":
    sys.exit(1)
PY
  then
    STATUS="BLOCKED"
    STATUS_REASON="Process-attributed eBPF verification did not reach ATTACHED_AND_ATTRIBUTED in iteration ${iter}; see iter-${iter}_ebpf_attachment.json."
    return 1
  fi
  return 0
}

start_obi() {
  local iter="$1"
  local diag_pprof="${2:-false}"
  docker pull "${OBI_IMAGE}" >/dev/null
  docker inspect --format 'Image={{.RepoTags}} Digest={{.RepoDigests}}' "${OBI_IMAGE}" > "${OUT_DIR}/obi-image.txt"

  local endpoint="http://pt-bench-otelcol:4317"
  local net_args=(--network pt-bench-net)
  if [[ "${OBI_PROFILE}" == "host-network" ]]; then
    endpoint="http://127.0.0.1:14317"
    net_args=(--network host)
  fi

  local open_ports="1-65535"
  local discovery_extra=""
  local ebpf_extra=""
  local traces_extra=""
  local metrics_interval="2s"
  local pprof_extra=""
  local pprof_port_args=()

  case "${OBI_PROFILE}" in
    tuned-wakeup-500)
      ebpf_extra=$'  wakeup_len: 500\n  batch_length: 100'
      ;;
    scoped-ports)
      open_ports="8081,3001"
      ;;
    upstream-tuned)
      open_ports="8081,3001"
      ebpf_extra=$'  wakeup_len: 500\n  batch_length: 100\n  stats_wakeup_data_bytes: 16384\n  high_request_volume: true'
      traces_extra=$'  sampler:\n    name: parentbased_traceidratio\n    arg: "0.05"'
      metrics_interval="15s"
      ;;
    skip-go-tracers)
      open_ports="8081,3001"
      discovery_extra=$'  skip_go_specific_tracers: true'
      ;;
    combined-d-e)
      open_ports="8081,3001"
      discovery_extra=$'  skip_go_specific_tracers: true'
      ebpf_extra=$'  wakeup_len: 500\n  batch_length: 100\n  stats_wakeup_data_bytes: 16384\n  high_request_volume: true'
      traces_extra=$'  sampler:\n    name: parentbased_traceidratio\n    arg: "0.05"'
      metrics_interval="2s"
      ;;
  esac

  if [[ "${diag_pprof}" == "true" ]]; then
    pprof_extra=$'\nprofile_port: 6060'
    if [[ "${OBI_PROFILE}" != "host-network" ]]; then
      pprof_port_args=(-p 127.0.0.1:16060:6060)
    fi
  fi

  cat <<EOF > "${OUT_DIR}/obi-bench-config.yaml"
discovery:
  exclude_otel_instrumented_services: true
${discovery_extra}
  exclude_instrument:
    - exe_path: "{*/otelcol,*/otelcol-contrib,*/envoy,*/pyroscope,*/dockerd,*/docker-proxy,*/containerd}"
  instrument:
    - open_ports: "${open_ports}"

ebpf:
  track_request_headers: false
${ebpf_extra}

otel_traces_export:
  endpoint: ${endpoint}
  protocol: grpc
${traces_extra}

otel_metrics_export:
  endpoint: ${endpoint}
  protocol: grpc
  interval: ${metrics_interval}
${pprof_extra}
EOF

  if ! docker run --rm "${net_args[@]}" alpine:3.20 sh -c \
      "nc -z -w 3 $(echo "${endpoint}" | sed -E 's|https?://([^:/]+):([0-9]+)|\1 \2|')"; then
    STATUS="BLOCKED"
    STATUS_REASON="Collector endpoint ${endpoint} unreachable under profile ${OBI_PROFILE}."
    return 1
  fi

  local bpftool_err="${OUT_DIR}/iter-${iter}_bpftool_errors.log"
  : > "${bpftool_err}"
  if ! run_bpftool_json prog "${OUT_DIR}/iter-${iter}_bpftool_progs_before.json" "${bpftool_err}" \
    || ! run_bpftool_json link "${OUT_DIR}/iter-${iter}_bpftool_links_before.json" "${bpftool_err}" \
    || ! run_bpftool_json perf "${OUT_DIR}/iter-${iter}_bpftool_perf_before.json" "${bpftool_err}" \
    || ! run_bpftool_json net "${OUT_DIR}/iter-${iter}_bpftool_net_before.json" "${bpftool_err}"; then
    STATUS="BLOCKED"
    STATUS_REASON="bpftool pre-start inspection failed in iteration ${iter}; see iter-${iter}_bpftool_errors.log."
    return 1
  fi

  docker run -d --name pt-bench-obi \
    --pid=host \
    --privileged=false \
    --read-only \
    --cap-drop=ALL \
    --cap-add=BPF \
    --cap-add=PERFMON \
    --cap-add=SYS_PTRACE \
    --cap-add=SYS_ADMIN \
    --cap-add=DAC_READ_SEARCH \
    --cap-add=DAC_OVERRIDE \
    --cap-add=NET_RAW \
    --cap-add=CHECKPOINT_RESTORE \
    "${net_args[@]}" \
    "${pprof_port_args[@]}" \
    -v "${OUT_DIR}/obi-bench-config.yaml:/etc/obi/config.yaml:ro" \
    -v /sys/kernel/btf/vmlinux:/sys/kernel/btf/vmlinux:ro \
    -v /sys/fs/bpf:/sys/fs/bpf \
    -v /sys/kernel/debug:/sys/kernel/debug \
    --tmpfs /tmp \
    -e OTEL_EBPF_EXCLUDE_OTEL_INSTRUMENTED_SERVICES=true \
    -e OTEL_METRIC_EXPORT_INTERVAL=2000 \
    -e OTEL_RESOURCE_ATTRIBUTES=deployment.environment.name=benchmark \
    "${OBI_IMAGE}" -config /etc/obi/config.yaml >/dev/null

  sleep 6
  docker logs pt-bench-obi > "${OUT_DIR}/iter-${iter}_obi_startup.log" 2>&1 || true

  if ! docker ps --filter "name=pt-bench-obi" --filter "status=running" -q | grep -q .; then
    docker inspect --format 'status={{.State.Status}} exit={{.State.ExitCode}}' pt-bench-obi > "${OUT_DIR}/iter-${iter}_obi_status.txt" 2>&1 || true
    STATUS="BLOCKED"
    STATUS_REASON="OBI container exited prematurely in iteration ${iter}."
    return 1
  fi

  verify_obi_caps_and_attachment "${iter}"
}

stop_obi() {
  local iter="$1"
  if docker ps -a --format '{{.Names}}' 2>/dev/null | grep -qx 'pt-bench-obi'; then
    docker inspect --format 'status={{.State.Status}} exit={{.State.ExitCode}}' pt-bench-obi > "${OUT_DIR}/iter-${iter}_obi_status.txt" 2>&1 || true
    docker logs pt-bench-obi > "${OUT_DIR}/iter-${iter}_obi.log" 2>&1 || true
    docker rm -f pt-bench-obi >/dev/null 2>&1 || true
  fi
}

run_load_iteration() {
  local mode="$1"
  local iter="$2"
  local reqs="$3"
  local conc="$4"
  local raw_file="${OUT_DIR}/${mode}_iter_${iter}.json"

  PYTHONPATH="${SCRIPT_DIR}" python3 - "$reqs" "$conc" "$raw_file" "$mode" "$iter" "${SAMPLE_INTERVAL_SEC}" "${MIN_SAMPLES_PER_ITERATION}" "${MIN_DURATION_SEC}" <<'PY'
import concurrent.futures
import json
import math
import statistics
import subprocess
import sys
import time
import benchmark_lib

reqs = int(sys.argv[1])
conc = int(sys.argv[2])
out_path = sys.argv[3]
mode = sys.argv[4]
iter_num = int(sys.argv[5])
sample_interval = float(sys.argv[6])
min_samples = int(sys.argv[7])
min_duration = float(sys.argv[8])
expected_containers = ["pt-bench-go", "pt-bench-node"] + (["pt-bench-obi"] if mode == "obi" else [])

container_specs = {}
for name in expected_containers:
    cid = subprocess.check_output(["docker", "inspect", "--format", "{{.Id}}", name], text=True, timeout=3.0).strip()
    pid = int(subprocess.check_output(["docker", "inspect", "--format", "{{.State.Pid}}", name], text=True, timeout=3.0).strip())
    container_specs[name] = {"cid": cid, "pid": pid}

sampler = benchmark_lib.CgroupV2Sampler(container_specs)

def read_container_tcp_diag(name):
    try:
        out = subprocess.check_output(
            ["docker", "exec", name, "sh", "-c", "cat /proc/net/tcp 2>/dev/null || true"],
            text=True, timeout=3.0,
        )
        return benchmark_lib.parse_proc_net_tcp(out) if out.strip() else {"available": False}
    except Exception as exc:
        return {"available": False, "error": str(exc)}

def read_proc_cpu():
    with open("/proc/stat") as fp:
        fields = [int(x) for x in fp.readline().split()[1:]]
    idle = fields[3] + (fields[4] if len(fields) > 4 else 0)
    return sum(fields), idle

def read_cgroup_throttled():
    total_nr, total_usec = 0, 0
    for name, cg_dir in sampler.cgroup_dirs.items():
        try:
            st = benchmark_lib.read_cgroup_cpu_stat(f"{cg_dir}/cpu.stat")
            total_nr += st.get("nr_throttled", 0)
            total_usec += st.get("throttled_usec", 0)
        except Exception:
            continue
    return total_nr, total_usec

client = benchmark_lib.PooledHttpWorkerClient("127.0.0.1", 18081, timeout_sec=5.0)

def hit(_):
    t0 = time.perf_counter()
    ok, err_cat, err_msg = client.get("/api/work")
    return (time.perf_counter() - t0) * 1000.0, ok, err_cat, err_msg

def run_workload():
    lats = []
    oks = 0
    fails = 0
    breakdown = benchmark_lib.empty_failure_breakdown()
    failure_samples = []
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=conc) as ex:
            futures = [ex.submit(hit, i) for i in range(reqs)]
            for f in concurrent.futures.as_completed(futures):
                lat, ok, err_cat, err_msg = f.result()
                lats.append(lat)
                if ok:
                    oks += 1
                else:
                    fails += 1
                    cat = err_cat or "unexpected_exception"
                    breakdown[cat] = breakdown.get(cat, 0) + 1
                    if err_msg and len(failure_samples) < 20:
                        failure_samples.append({"category": cat, "detail": err_msg})
    finally:
        client.close_all()
    return lats, oks, fails, breakdown, failure_samples

load_before = open("/proc/loadavg").read().strip()
tcp_before = {"host": benchmark_lib.read_linux_tcp_diagnostics(), "go_container": read_container_tcp_diag("pt-bench-go")}
tot0, idle0 = read_proc_cpu()
th_nr0, th_us0 = read_cgroup_throttled()

win = benchmark_lib.run_sampling_window(
    work_fn=run_workload,
    sample_fn=sampler.sample,
    expected_containers=expected_containers,
    sample_interval=sample_interval,
    join_timeout=5.0,
)
latencies, ok_count, fail_count, failure_breakdown, failure_samples = win["work_result"]
elapsed = win["elapsed_sec"]
window_start_ts = win["window_start_ts"]
window_end_ts = win["window_end_ts"]
samples = win["samples"]
sampling_errors = win["sampling_errors"]
sampler_stopped_cleanly = win["sampler_stopped_cleanly"]
reuse_stats = client.stats()

tot1, idle1 = read_proc_cpu()
th_nr1, th_us1 = read_cgroup_throttled()
load_after = open("/proc/loadavg").read().strip()
tcp_after = {"host": benchmark_lib.read_linux_tcp_diagnostics(), "go_container": read_container_tcp_diag("pt-bench-go")}
host_cpu_pct = round(100.0 * (1.0 - (idle1 - idle0) / max(1, (tot1 - tot0))), 2)

latencies.sort()
def pct(p):
    if not latencies:
        return 0.0
    k = max(0, min(len(latencies) - 1, math.ceil(p / 100.0 * len(latencies)) - 1))
    return round(latencies[k], 3)

val_res = benchmark_lib.validate_iteration_samples(
    samples=samples,
    mode=mode,
    elapsed_sec=round(elapsed, 3),
    window_start_ts=window_start_ts,
    window_end_ts=window_end_ts,
    sample_interval_sec=sample_interval,
    min_samples=min_samples,
    min_duration_sec=min_duration,
    sampling_errors=sampling_errors,
    sampler_stopped_cleanly=sampler_stopped_cleanly,
    fail_count=fail_count,
    total_requests=reqs,
    successful_requests=ok_count,
    expected_requests=reqs,
)

valid_samples = val_res["valid_samples"]
def series(container_key, metric):
    return [s["containers"][container_key][metric] for s in valid_samples]

if val_res["valid_sample_count"] > 0:
    go_cpu = series("pt-bench-go", "cpu_pct")
    node_cpu = series("pt-bench-node", "cpu_pct")
    app_cpu = [g + n for g, n in zip(go_cpu, node_cpu)]
    obi_cpu = series("pt-bench-obi", "cpu_pct") if mode == "obi" else [0.0] * len(valid_samples)
    total_cpu = [a + o for a, o in zip(app_cpu, obi_cpu)]

    go_mem = series("pt-bench-go", "mem_usage_mib")
    node_mem = series("pt-bench-node", "mem_usage_mib")
    app_mem = [g + n for g, n in zip(go_mem, node_mem)]
    obi_mem = series("pt-bench-obi", "mem_usage_mib") if mode == "obi" else [0.0] * len(valid_samples)

    go_avg_cpu = round(statistics.mean(go_cpu), 3)
    node_avg_cpu = round(statistics.mean(node_cpu), 3)
    app_avg_cpu = round(statistics.mean(app_cpu), 3)
    app_peak_cpu = round(max(app_cpu), 3)
    obi_avg_cpu = round(statistics.mean(obi_cpu), 3)
    obi_peak_cpu = round(max(obi_cpu), 3)
    total_avg_cpu = round(statistics.mean(total_cpu), 3)
    total_peak_cpu = round(max(total_cpu), 3)
    app_avg_mem = round(statistics.mean(app_mem), 2)
    app_peak_mem = round(max(app_mem), 2)
    obi_avg_mem = round(statistics.mean(obi_mem), 2)
    obi_peak_mem = round(max(obi_mem), 2)
else:
    go_avg_cpu = node_avg_cpu = app_avg_cpu = app_peak_cpu = None
    obi_avg_cpu = obi_peak_cpu = total_avg_cpu = total_peak_cpu = None
    app_avg_mem = app_peak_mem = obi_avg_mem = obi_peak_mem = None

result = {
    "mode": mode,
    "iteration": iter_num,
    "measurement_valid": val_res["measurement_valid"],
    "invalid_reasons": val_res["invalid_reasons"],
    "cpu_source": "cgroup_v2_usage_usec",
    "memory_metric": "cgroup_v2_memory_current",
    "memory_unit": "MiB",
    "total_requests": reqs,
    "successful_requests": ok_count,
    "failed_requests": fail_count,
    "failure_breakdown": failure_breakdown,
    "failure_samples": failure_samples,
    "connection_reuse_stats": reuse_stats,
    "elapsed_sec": round(elapsed, 3),
    "throughput_rps": round(reqs / elapsed, 2) if elapsed > 0 else 0.0,
    "p50_ms": pct(50),
    "p95_ms": pct(95),
    "p99_ms": pct(99),
    "sample_count": val_res["valid_sample_count"],
    "missing_samples_count": val_res["missing_samples_count"],
    "out_of_window_samples_count": val_res["out_of_window_samples_count"],
    "timestamp_span_sec": val_res["timestamp_span_sec"],
    "window_start_ts": round(window_start_ts, 3),
    "window_end_ts": round(window_end_ts, 3),
    "min_required_samples": min_samples,
    "sample_interval_sec": sample_interval,
    "sample_timestamps": val_res["sample_timestamps"],
    "sample_intervals_sec": val_res["sample_intervals_sec"],
    "sampling_errors": sampling_errors,
    "go_avg_cpu_pct": go_avg_cpu,
    "node_avg_cpu_pct": node_avg_cpu,
    "app_avg_cpu_pct": app_avg_cpu,
    "app_peak_cpu_pct": app_peak_cpu,
    "obi_avg_cpu_pct": obi_avg_cpu,
    "obi_peak_cpu_pct": obi_peak_cpu,
    "total_avg_cpu_pct": total_avg_cpu,
    "total_peak_cpu_pct": total_peak_cpu,
    "app_avg_mem_mib": app_avg_mem,
    "app_peak_mem_mib": app_peak_mem,
    "obi_avg_mem_mib": obi_avg_mem,
    "obi_peak_mem_mib": obi_peak_mem,
    "host_cpu_pct": host_cpu_pct,
    "cgroup_nr_throttled_delta": th_nr1 - th_nr0,
    "cgroup_throttled_usec_delta": th_us1 - th_us0,
    "load_before": load_before,
    "load_after": load_after,
    "tcp_before": tcp_before,
    "tcp_after": tcp_after,
    "samples": samples,
}
with open(out_path, "w") as fp:
    json.dump(result, fp, indent=2)
print(json.dumps({k: v for k, v in result.items() if k not in ("samples", "sample_timestamps", "sample_intervals_sec", "tcp_before", "tcp_after")}))
PY
}

run_optional_perf_profiling() {
  local prof_status="${OUT_DIR}/profiling-status.json"
  if [[ "${ENABLE_PERF}" != "true" ]]; then
    python3 -c "import json; json.dump({'available': False, 'perf_stat_ok': False, 'perf_record_ok': False, 'skip_reason': 'Disabled via BENCH_ENABLE_PERF'}, open('${prof_status}', 'w'), indent=2)"
    return 0
  fi
  if ! command -v perf >/dev/null 2>&1; then
    python3 -c "import json; json.dump({'available': False, 'perf_stat_ok': False, 'perf_record_ok': False, 'skip_reason': 'perf binary not installed on runner'}, open('${prof_status}', 'w'), indent=2)"
    return 0
  fi

  local paranoid
  paranoid="$(cat /proc/sys/kernel/perf_event_paranoid 2>/dev/null || echo unknown)"
  local go_pid obi_pid=""
  go_pid="$(docker inspect --format '{{.State.Pid}}' pt-bench-go 2>/dev/null || echo 0)"
  if ! start_obi "prof"; then
    python3 -c "import json; json.dump({'available': True, 'perf_event_paranoid': '${paranoid}', 'perf_stat_ok': False, 'perf_record_ok': False, 'skip_reason': 'Failed to start OBI for diagnostic profiling'}, open('${prof_status}', 'w'), indent=2)"
    return 0
  fi
  obi_pid="$(docker inspect --format '{{.State.Pid}}' pt-bench-obi 2>/dev/null || echo 0)"
  local target_pids="${go_pid}"
  if [[ -n "${obi_pid}" ]] && (( obi_pid > 0 )); then
    target_pids="${go_pid},${obi_pid}"
  fi

  # Bounded 5s diagnostic burst separate from strict benchmark iterations
  python3 - <<'PY' &
import time, urllib.request
t_end = time.time() + 5.0
while time.time() < t_end:
    try:
        urllib.request.urlopen("http://127.0.0.1:18081/api/work", timeout=2).read()
    except Exception:
        pass
PY
  local load_pid=$!

  local stat_ok="false" rec_ok="false" skip_reason=""
  if perf stat -e task-clock,cycles,instructions,context-switches,cpu-migrations,page-faults -p "${target_pids}" -- sleep 4 > "${OUT_DIR}/perf-stat.txt" 2>&1; then
    stat_ok="true"
  else
    skip_reason="perf stat failed (perf_event_paranoid=${paranoid}); see perf-stat.txt"
  fi
  if perf record -F 99 -g -p "${target_pids}" -o "${OUT_DIR}/perf.data" -- sleep 3 > "${OUT_DIR}/perf-record.log" 2>&1; then
    rec_ok="true"
    perf report --stdio -i "${OUT_DIR}/perf.data" --percent-limit 1.0 2>/dev/null | head -n 120 > "${OUT_DIR}/perf-report.txt" || true
  else
    skip_reason="${skip_reason:+${skip_reason}; }perf record failed (perf_event_paranoid=${paranoid}); see perf-record.log"
  fi
  wait "${load_pid}" 2>/dev/null || true
  stop_obi "prof"

  python3 - "${prof_status}" "${paranoid}" "${target_pids}" "${stat_ok}" "${rec_ok}" "${skip_reason}" <<'PY'
import json, sys
out_p, paranoid, target_pids, stat_ok, rec_ok, skip_reason = sys.argv[1:7]
json.dump({
    "available": True,
    "perf_event_paranoid": paranoid,
    "target_pids": target_pids,
    "perf_stat_ok": (stat_ok == "true"),
    "perf_record_ok": (rec_ok == "true"),
    "skip_reason": skip_reason or None,
}, open(out_p, "w"), indent=2)
PY
}

echo "=== [1/5] Runner Preflight ==="
if ! write_preflight; then
  echo "PREFLIGHT_BLOCKED: ${STATUS_REASON}"
  cat "${OUT_DIR}/preflight.txt"
  exit 2
fi

echo "=== [2/5] Starting Workloads (go_app -> node_app) ==="
start_workloads

echo "=== [3/5] Balanced Paired Baseline & OBI Benchmark (${ITERATIONS} pairs) ==="
EXECUTION_ORDER=()
for i in $(seq 1 "${ITERATIONS}"); do
  if (( i % 2 == 1 )); then
    echo "--- Pair ${i}/${ITERATIONS}: Baseline then OBI ---"
    for _ in $(seq 1 "${WARMUP_REQUESTS}"); do curl -fsS http://127.0.0.1:18081/api/work >/dev/null; done
    run_load_iteration "baseline" "${i}" "${REQUEST_COUNT}" "${CONCURRENCY}"
    EXECUTION_ORDER+=("baseline_${i}")

    restart_app_workloads
    if ! start_obi "${i}"; then
      echo "OBI_BLOCKED: ${STATUS_REASON}"
      exit 2
    fi
    for _ in $(seq 1 "${WARMUP_REQUESTS}"); do curl -fsS http://127.0.0.1:18081/api/work >/dev/null; done
    run_load_iteration "obi" "${i}" "${REQUEST_COUNT}" "${CONCURRENCY}"
    EXECUTION_ORDER+=("obi_${i}")
    stop_obi "${i}"
  else
    echo "--- Pair ${i}/${ITERATIONS}: OBI then Baseline ---"
    restart_app_workloads
    if ! start_obi "${i}"; then
      echo "OBI_BLOCKED: ${STATUS_REASON}"
      exit 2
    fi
    for _ in $(seq 1 "${WARMUP_REQUESTS}"); do curl -fsS http://127.0.0.1:18081/api/work >/dev/null; done
    run_load_iteration "obi" "${i}" "${REQUEST_COUNT}" "${CONCURRENCY}"
    EXECUTION_ORDER+=("obi_${i}")
    stop_obi "${i}"

    restart_app_workloads
    for _ in $(seq 1 "${WARMUP_REQUESTS}"); do curl -fsS http://127.0.0.1:18081/api/work >/dev/null; done
    run_load_iteration "baseline" "${i}" "${REQUEST_COUNT}" "${CONCURRENCY}"
    EXECUTION_ORDER+=("baseline_${i}")
  fi

  if (( i < ITERATIONS )); then
    restart_app_workloads
  fi
done

sleep 3
docker logs pt-bench-otelcol > "${OUT_DIR}/otelcol-delivery.log" 2>&1 || true

run_optional_obi_pprof() {
  local pprof_status="${OUT_DIR}/obi-pprof-status.json"
  if [[ "${ENABLE_OBI_PPROF}" != "true" ]]; then
    python3 -c "import json; json.dump({'enabled': False, 'captured': False, 'reason': 'Disabled via BENCH_ENABLE_OBI_PPROF'}, open('${pprof_status}', 'w'), indent=2)"
    return 0
  fi

  local pprof_port=16060
  if [[ "${OBI_PROFILE}" == "host-network" ]]; then
    pprof_port=6060
  fi

  if ! start_obi "pprof" "true"; then
    python3 -c "import json; json.dump({'enabled': True, 'captured': False, 'reason': 'Failed to start OBI with profile_port=6060'}, open('${pprof_status}', 'w'), indent=2)"
    return 0
  fi

  python3 - <<'PY' &
import time, urllib.request
t_end = time.time() + 8.0
while time.time() < t_end:
    try:
        urllib.request.urlopen("http://127.0.0.1:18081/api/work", timeout=2).read()
    except Exception:
        pass
PY
  local load_pid=$!

  local cap_ok="false" err_msg=""
  if curl -fsS --max-time 15 "http://127.0.0.1:${pprof_port}/debug/pprof/profile?seconds=5" -o "${OUT_DIR}/obi_cpu.pprof" \
    && curl -fsS --max-time 5 "http://127.0.0.1:${pprof_port}/debug/pprof/heap" -o "${OUT_DIR}/obi_heap.pprof" \
    && curl -fsS --max-time 5 "http://127.0.0.1:${pprof_port}/debug/pprof/goroutine?debug=1" -o "${OUT_DIR}/obi_goroutine.txt"; then
    cap_ok="true"
    docker run --rm -v "${OUT_DIR}:/p:ro" "${GO_IMAGE}" go tool pprof -top -nodecount=25 /p/obi_cpu.pprof > "${OUT_DIR}/obi_pprof_cpu_top.txt" 2>&1 || true
    docker run --rm -v "${OUT_DIR}:/p:ro" "${GO_IMAGE}" go tool pprof -top -alloc_space -nodecount=20 /p/obi_heap.pprof > "${OUT_DIR}/obi_pprof_heap_top.txt" 2>&1 || true
  else
    err_msg="Failed to fetch /debug/pprof endpoints on 127.0.0.1:${pprof_port}"
  fi
  wait "${load_pid}" 2>/dev/null || true
  stop_obi "pprof"

  python3 - "${pprof_status}" "${pprof_port}" "${cap_ok}" "${err_msg}" <<'PY'
import json, sys
out_p, port, cap_ok, err_msg = sys.argv[1:5]
json.dump({
    "enabled": True,
    "bind": f"127.0.0.1:{port}",
    "captured": (cap_ok == "true"),
    "reason": err_msg or None,
}, open(out_p, "w"), indent=2)
PY
}

echo "=== [4/5] Optional Diagnostic Native Linux Profiling ==="
run_optional_perf_profiling || true
run_optional_obi_pprof || true

echo "=== [5/5] Structured Telemetry Verification & Overhead Assessment ==="
set +e
PYTHONPATH="${SCRIPT_DIR}" python3 - "${OUT_DIR}" "${ITERATIONS}" "${REQUEST_COUNT}" "$(IFS=,; echo "${EXECUTION_ORDER[*]}")" <<'PY'
import json, os, sys, benchmark_lib

out_dir = sys.argv[1]
iters = int(sys.argv[2])
reqs = int(sys.argv[3])
exec_order = sys.argv[4].split(",") if sys.argv[4] else []

assessment, exit_code = benchmark_lib.assess_benchmark(out_dir, iters, reqs, exec_order)
with open(os.path.join(out_dir, "telemetry-verification.json"), "w") as fp:
    json.dump(assessment["telemetry_verification"], fp, indent=2)
with open(os.path.join(out_dir, "assessment.json"), "w") as fp:
    json.dump(assessment, fp, indent=2)
benchmark_lib.write_summary_md(assessment, os.path.join(out_dir, "summary.md"))
print(json.dumps(assessment, indent=2))
sys.exit(exit_code)
PY
FINAL_EXIT=$?
set -e
STATUS="$(python3 -c "import json; print(json.load(open('${OUT_DIR}/assessment.json'))['status'])")"
STATUS_REASON="$(python3 -c "import json; print(json.load(open('${OUT_DIR}/assessment.json'))['reason'])")"
exit "${FINAL_EXIT}"
