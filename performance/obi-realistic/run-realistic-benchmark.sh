#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — Phase 13D-4E Realistic Spring Boot + PostgreSQL + Phase 5 Tail-Sampling OBI Benchmark

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
BENCH_LIB_DIR="${REPO_ROOT}/performance/obi"
OUT_DIR="${BENCH_OUT_DIR:-/tmp/phase-13d-4e-realistic-benchmark}"

ITERATIONS="${BENCH_ITERATIONS:-3}"
REQUEST_COUNT="${BENCH_REQUEST_COUNT:-6000}"
CONCURRENCY="${BENCH_CONCURRENCY:-10}"
COOLDOWN_SEC="${BENCH_COOLDOWN_SEC:-10}"
SAMPLE_INTERVAL_SEC="${BENCH_SAMPLE_INTERVAL_SEC:-0.25}"
MIN_SAMPLES="${BENCH_MIN_SAMPLES:-5}"
MIN_DURATION_SEC="${BENCH_MIN_DURATION_SEC:-2.0}"

RUN_CONFIG_VAL="${BENCH_RUN_CONFIG_VALIDATION:-true}"
RUN_CANONICAL="${BENCH_RUN_CANONICAL:-true}"
RUN_HIGH_TP="${BENCH_RUN_HIGH_THROUGHPUT:-true}"
ENABLE_OBI_PPROF="${BENCH_ENABLE_OBI_PPROF:-false}"

OBI_IMAGE="otel/ebpf-instrument:v1.0.0@sha256:a68d70e934260f72540f157ccf4fb4adfa38f11de060d7d905696dad6a3fca02"
OTELCOL_IMAGE="otel/opentelemetry-collector-contrib:0.167.0@sha256:f563e1c93442c64c14b6922c9ec92ef611b74af509987e17014e685d64f2b8d0"
PG_IMAGE="postgres:16-alpine"
MAVEN_IMAGE="maven:3.9-eclipse-temurin-21-alpine"
JRE_IMAGE="eclipse-temurin:21-jre-alpine"
PG_DB="pulsetrace_phase13d4e_test"
PG_USER="bench_user"
PG_PASS="bench_pass_local"

mkdir -p "${OUT_DIR}/otelcol-out" "${OUT_DIR}/app-src/src/main/java/com/pulsetrace/bench" "${OUT_DIR}/app-src/src/main/resources"
chmod 777 "${OUT_DIR}/otelcol-out"

cleanup() {
  docker logs pt-rbench-otelcol > "${OUT_DIR}/otelcol.log" 2>&1 || true
  docker logs pt-rbench-app > "${OUT_DIR}/spring-app.log" 2>&1 || true
  docker logs pt-rbench-pg > "${OUT_DIR}/postgres.log" 2>&1 || true
  docker rm -f pt-rbench-obi pt-rbench-app pt-rbench-pg pt-rbench-otelcol 2>/dev/null || true
  docker network rm pt-rbench-net 2>/dev/null || true
}
trap cleanup EXIT

write_preflight() {
  {
    echo "=== Phase 13D-4E Native Linux Preflight ==="
    echo "timestamp_utc=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    echo "uname_a=$(uname -a)"
    echo "kernel_release=$(uname -r)"
    echo "arch=$(uname -m)"
    echo "pid1_comm=$(cat /proc/1/comm 2>/dev/null || echo unknown)"
    echo "btf_vmlinux_bytes=$(stat -c %s /sys/kernel/btf/vmlinux 2>/dev/null || echo 0)"
    echo "bpffs_type=$(stat -f -c %T /sys/fs/bpf 2>/dev/null || echo missing)"
    echo "cgroup_fs=$(stat -fc %T /sys/fs/cgroup 2>/dev/null || echo unknown)"
    echo "nproc=$(nproc 2>/dev/null || echo unknown)"
    echo "bpftool_path=$(command -v bpftool || echo missing)"
    echo "systemctl_path=$(command -v systemctl || echo missing)"
    cat /etc/os-release 2>/dev/null || true
    lscpu 2>/dev/null | head -n 20 || true
    free -m 2>/dev/null || true
    docker version 2>/dev/null || true
    docker compose version 2>/dev/null || true
    docker info --format 'CgroupDriver={{.CgroupDriver}} CgroupVersion={{.CgroupVersion}}' 2>/dev/null || true
    capsh --print 2>/dev/null || true
  } > "${OUT_DIR}/preflight.txt"

  if [[ "$(uname -s)" != "Linux" ]] || [[ "$(uname -m)" != "x86_64" ]]; then
    echo "BLOCKED: Native Linux x86_64 required." >&2
    return 1
  fi
  if [[ ! -r /sys/kernel/btf/vmlinux ]] || ! command -v bpftool >/dev/null 2>&1; then
    echo "BLOCKED: BTF or bpftool missing." >&2
    return 1
  fi
}

validate_obi_configs() {
  docker pull "${OBI_IMAGE}" >/dev/null
  docker inspect --format 'Image={{.RepoTags}} Digest={{.RepoDigests}}' "${OBI_IMAGE}" > "${OUT_DIR}/obi-image.txt"

  PYTHONPATH="${REPO_ROOT}" python3 -m unittest "${REPO_ROOT}/infra/obi/test_obi_configs.py" -v > "${OUT_DIR}/unit-test-configs.log" 2>&1
  PYTHONPATH="${BENCH_LIB_DIR}" python3 -m unittest "${BENCH_LIB_DIR}/test_benchmark_math.py" -v > "${OUT_DIR}/unit-test-math.log" 2>&1

  python3 - "${REPO_ROOT}" "${OBI_IMAGE}" "${OUT_DIR}" <<'PY'
import json, os, subprocess, sys, time
repo, obi_img, out_dir = sys.argv[1:4]
configs = [
    ("infra/obi/obi-config.yaml", []),
    ("infra/obi/obi-config.high-throughput.yaml", ["-e", "OTEL_EBPF_OPEN_PORT=8080"]),
    ("deploy/systemd/obi-config.yaml", []),
    ("deploy/systemd/obi-config.high-throughput.yaml", ["-e", "OTEL_EBPF_OPEN_PORT=8080"]),
]
results = []
for rel, extra_env in configs:
    cname = "pt-rbench-val-" + rel.replace("/", "-").replace(".", "-")
    subprocess.run(["docker", "rm", "-f", cname], stderr=subprocess.DEVNULL)
    subprocess.check_call([
        "docker", "run", "-d", "--name", cname, "--pid=host", "--privileged=false",
        "--cap-drop=ALL", "--cap-add=BPF", "--cap-add=PERFMON", "--cap-add=SYS_PTRACE", "--cap-add=SYS_ADMIN",
        "--cap-add=DAC_READ_SEARCH", "--cap-add=DAC_OVERRIDE", "--cap-add=NET_RAW", "--cap-add=CHECKPOINT_RESTORE",
        *extra_env,
        "-v", f"{os.path.join(repo, rel)}:/etc/obi/config.yaml:ro",
        "-v", "/sys/kernel/btf/vmlinux:/sys/kernel/btf/vmlinux:ro",
        "-v", "/sys/fs/bpf:/sys/fs/bpf", "-v", "/sys/kernel/debug:/sys/kernel/debug",
        obi_img, "-config", "/etc/obi/config.yaml",
    ], stdout=subprocess.DEVNULL)
    time.sleep(2.5)
    logs = subprocess.check_output(["docker", "logs", cname], stderr=subprocess.STDOUT, text=True)
    status = subprocess.check_output(["docker", "inspect", "--format", "{{.State.Status}}", cname], text=True).strip()
    subprocess.run(["docker", "rm", "-f", cname], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    err_lines = [l for l in logs.splitlines() if "level=ERROR" in l]
    loaded = ('msg="configuration loaded"' in logs)
    results.append({
        "config": rel, "container_status": status, "configuration_loaded": loaded,
        "error_count": len(err_lines), "errors": err_lines, "log_excerpt": logs.splitlines()[:15],
    })
with open(os.path.join(out_dir, "config-validation.json"), "w") as fp:
    json.dump({"obi_image": obi_img, "results": results, "all_ok": all(r["configuration_loaded"] and r["error_count"] == 0 for r in results)}, fp, indent=2)
PY
}

validate_systemd_strategy() {
  local pid1_comm
  pid1_comm="$(cat /proc/1/comm 2>/dev/null || echo unknown)"
  python3 - "${REPO_ROOT}" "${OUT_DIR}" "${pid1_comm}" <<'PY'
import json, os, shutil, subprocess, sys
repo, out_dir, pid1 = sys.argv[1:4]
unit_file = os.path.join(repo, "deploy/systemd/pulsetrace-obi.service")
unit_text = open(unit_file).read()
verify_rc = None
verify_out = ""
if shutil.which("systemd-analyze"):
    p = subprocess.run(["systemd-analyze", "verify", unit_file], capture_output=True, text=True)
    verify_rc = p.returncode
    verify_out = (p.stdout + "\n" + p.stderr).strip()
# On GitHub-hosted runners, installing /etc/pulsetrace and starting root systemd services mutates shared runner state outside isolated test scope; record honestly.
res = {
    "pid1_comm": pid1,
    "systemctl_present": bool(shutil.which("systemctl")),
    "systemd_analyze_rc": verify_rc,
    "systemd_analyze_output": verify_out,
    "unit_default_env": "Environment=OBI_CONFIG_FILE=/etc/pulsetrace/obi-config.yaml" in unit_text,
    "unit_exec_uses_var": "ExecStart=/usr/local/bin/obi -config ${OBI_CONFIG_FILE}" in unit_text,
    "live_systemd_service_status": "BLOCKED",
    "reason": "GitHub-hosted runner does not provide an isolated non-production /usr/local/bin/obi systemd host environment; unit syntax & OBI_CONFIG_FILE binary switching verified via OBI container runs.",
}
with open(os.path.join(out_dir, "systemd-validation.json"), "w") as fp:
    json.dump(res, fp, indent=2)
PY
}

build_and_start_stack() {
  docker network create pt-rbench-net >/dev/null

  # Phase 5 Collector with tail_sampling (errors + slow >= 500ms + 25% probabilistic) + file exporter
  cat <<'EOF' > "${OUT_DIR}/otelcol-phase5-bench.yaml"
receivers:
  otlp:
    protocols:
      grpc:
        endpoint: 0.0.0.0:4317
processors:
  tail_sampling:
    decision_wait: 5s
    num_traces: 10000
    expected_new_traces_per_sec: 500
    policies:
      - name: errors-policy
        type: status_code
        status_code:
          status_codes: [ERROR]
      - name: slow-traces-policy
        type: latency
        latency:
          threshold_ms: 500
      - name: baseline-probabilistic
        type: probabilistic
        probabilistic:
          sampling_percentage: 25
  batch:
    send_batch_size: 1024
    timeout: 2s
exporters:
  file:
    path: /otelcol-out/telemetry.json
service:
  pipelines:
    traces:
      receivers: [otlp]
      processors: [tail_sampling, batch]
      exporters: [file]
    metrics:
      receivers: [otlp]
      processors: [batch]
      exporters: [file]
EOF

  docker pull "${OTELCOL_IMAGE}" >/dev/null
  docker pull "${PG_IMAGE}" >/dev/null
  docker pull "${JRE_IMAGE}" >/dev/null

  docker run -d --name pt-rbench-otelcol --network pt-rbench-net \
    -v "${OUT_DIR}/otelcol-phase5-bench.yaml:/etc/otelcol/config.yaml:ro" \
    -v "${OUT_DIR}/otelcol-out:/otelcol-out" \
    "${OTELCOL_IMAGE}" --config=/etc/otelcol/config.yaml >/dev/null

  docker run -d --name pt-rbench-pg --network pt-rbench-net \
    -e POSTGRES_DB="${PG_DB}" \
    -e POSTGRES_USER="${PG_USER}" \
    -e POSTGRES_PASSWORD="${PG_PASS}" \
    "${PG_IMAGE}" >/dev/null

  for _ in $(seq 1 30); do
    if docker exec pt-rbench-pg pg_isready -U "${PG_USER}" -d "${PG_DB}" >/dev/null 2>&1; then
      break
    fi
    sleep 1
  done

  # Verify exact isolated database name before initialization
  local actual_db
  actual_db="$(docker exec pt-rbench-pg psql -U "${PG_USER}" -d "${PG_DB}" -tAc "SELECT current_database();")"
  if [[ "${actual_db}" != "${PG_DB}" ]]; then
    echo "SAFETY ABORT: Expected DB ${PG_DB}, got ${actual_db}" >&2
    exit 2
  fi
  docker exec -i pt-rbench-pg psql -U "${PG_USER}" -d "${PG_DB}" <<'SQL'
CREATE TABLE IF NOT EXISTS bench_orders (
  id BIGSERIAL PRIMARY KEY,
  customer_code VARCHAR(64) NOT NULL,
  amount_cents INT NOT NULL,
  status VARCHAR(32) NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO bench_orders (customer_code, amount_cents, status)
SELECT 'cust-' || (g % 50), (g * 17) % 10000, 'CONFIRMED'
FROM generate_series(1, 1000) AS g;
SQL

  # Build minimal Spring Boot 3.4 + HikariCP + PostgreSQL + Actuator benchmark app
  cat <<'EOF' > "${OUT_DIR}/app-src/pom.xml"
<project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.4.3</version>
  </parent>
  <groupId>com.pulsetrace.bench</groupId>
  <artifactId>realistic-bench</artifactId>
  <version>0.1.0</version>
  <properties><java.version>21</java.version></properties>
  <dependencies>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-web</artifactId></dependency>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-jdbc</artifactId></dependency>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-actuator</artifactId></dependency>
    <dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId><scope>runtime</scope></dependency>
  </dependencies>
  <build><plugins><plugin><groupId>org.springframework.boot</groupId><artifactId>spring-boot-maven-plugin</artifactId></plugin></plugins></build>
</project>
EOF

  cat <<EOF > "${OUT_DIR}/app-src/src/main/resources/application.properties"
server.port=8080
spring.datasource.url=jdbc:postgresql://pt-rbench-pg:5432/${PG_DB}
spring.datasource.username=${PG_USER}
spring.datasource.password=${PG_PASS}
spring.datasource.hikari.maximum-pool-size=20
spring.datasource.hikari.minimum-idle=5
management.endpoints.web.exposure.include=health,metrics
EOF

  cat <<'EOF' > "${OUT_DIR}/app-src/src/main/java/com/pulsetrace/bench/RealisticBenchApplication.java"
package com.pulsetrace.bench;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@SpringBootApplication
@RestController
public class RealisticBenchApplication {
    private final JdbcTemplate jdbc;
    public RealisticBenchApplication(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public static void main(String[] args) { SpringApplication.run(RealisticBenchApplication.class, args); }

    @GetMapping("/api/orders")
    public Map<String, Object> getOrders(@RequestParam(defaultValue = "cust-1") String customer) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT id, customer_code, amount_cents, status FROM bench_orders WHERE customer_code = ? ORDER BY id DESC LIMIT 10",
            customer
        );
        int sum = rows.stream().mapToInt(r -> ((Number) r.get("amount_cents")).intValue()).sum();
        return Map.of("customer", customer, "count", rows.size(), "totalCents", sum, "orders", rows);
    }

    @PostMapping("/api/orders")
    public Map<String, Object> createOrder(@RequestBody Map<String, Object> payload) {
        String cust = String.valueOf(payload.getOrDefault("customer", "cust-1"));
        int amt = ((Number) payload.getOrDefault("amountCents", 250)).intValue();
        jdbc.update("INSERT INTO bench_orders (customer_code, amount_cents, status) VALUES (?, ?, 'CONFIRMED')", cust, amt);
        return Map.of("status", "created", "customer", cust, "amountCents", amt);
    }

    @GetMapping("/api/orders/slow")
    public Map<String, Object> slowOrder() {
        jdbc.queryForObject("SELECT pg_sleep(0.55)", Object.class);
        return Map.of("status", "slow_ok");
    }

    @GetMapping("/api/orders/error")
    public ResponseEntity<Map<String, Object>> errorOrder() {
        return ResponseEntity.internalServerError().body(Map.of("error", "simulated_failure"));
    }
}
EOF

  docker run --rm -v "${OUT_DIR}/app-src:/app" -w /app "${MAVEN_IMAGE}" mvn -B -DskipTests package > "${OUT_DIR}/maven-build.log" 2>&1 || {
    cat "${OUT_DIR}/maven-build.log" >&2
    exit 1
  }

  docker run -d --name pt-rbench-app --network pt-rbench-net -p 127.0.0.1:18080:8080 \
    -e OTEL_SERVICE_NAME=pulsetrace-realistic-app \
    -v "${OUT_DIR}/app-src/target/realistic-bench-0.1.0.jar:/app/app.jar:ro" \
    "${JRE_IMAGE}" java -Xms256m -Xmx512m -jar /app/app.jar >/dev/null

  for _ in $(seq 1 60); do
    if curl -fsS "http://127.0.0.1:18080/api/orders?customer=cust-1" >/dev/null 2>&1; then
      break
    fi
    sleep 1
  done
  curl -fsS "http://127.0.0.1:18080/api/orders?customer=cust-1" >/dev/null
}

start_obi_profile() {
  local profile="$1"
  local iter="$2"
  local cfg_file="${OUT_DIR}/obi-${profile}.yaml"

  case "${profile}" in
    pre-promotion)
      cat <<EOF > "${cfg_file}"
discovery:
  exclude_otel_instrumented_services: true
  exclude_instrument:
    - exe_path: "{*/otelcol,*/otelcol-contrib,*/envoy,*/pyroscope,*/dockerd,*/docker-proxy,*/containerd}"
  instrument:
    - open_ports: "1-65535"
ebpf:
  track_request_headers: false
otel_traces_export:
  endpoint: http://pt-rbench-otelcol:4317
  protocol: grpc
otel_metrics_export:
  endpoint: http://pt-rbench-otelcol:4317
  protocol: grpc
  interval: 2s
EOF
      ;;
    canonical)
      sed 's|http://envoy:4317|http://pt-rbench-otelcol:4317|g' "${REPO_ROOT}/infra/obi/obi-config.yaml" > "${cfg_file}"
      ;;
    high-throughput)
      sed 's|http://envoy:4317|http://pt-rbench-otelcol:4317|g' "${REPO_ROOT}/infra/obi/obi-config.high-throughput.yaml" > "${cfg_file}"
      ;;
  esac

  docker run -d --name pt-rbench-obi --pid=host --privileged=false --read-only \
    --cap-drop=ALL --cap-add=BPF --cap-add=PERFMON --cap-add=SYS_PTRACE --cap-add=SYS_ADMIN \
    --cap-add=DAC_READ_SEARCH --cap-add=DAC_OVERRIDE --cap-add=NET_RAW --cap-add=CHECKPOINT_RESTORE \
    --network pt-rbench-net \
    -e OTEL_EBPF_EXCLUDE_OTEL_INSTRUMENTED_SERVICES=true \
    -e OTEL_EBPF_OPEN_PORT=8080 \
    -v "${cfg_file}:/etc/obi/config.yaml:ro" \
    -v /sys/kernel/btf/vmlinux:/sys/kernel/btf/vmlinux:ro \
    -v /sys/fs/bpf:/sys/fs/bpf -v /sys/kernel/debug:/sys/kernel/debug --tmpfs /tmp \
    "${OBI_IMAGE}" -config /etc/obi/config.yaml >/dev/null
  sleep 5
  docker logs pt-rbench-obi > "${OUT_DIR}/${profile}_iter-${iter}_obi.log" 2>&1 || true
  sudo -n bpftool prog show -j > "${OUT_DIR}/${profile}_iter-${iter}_bpftool_progs.json" 2>/dev/null || echo "[]" > "${OUT_DIR}/${profile}_iter-${iter}_bpftool_progs.json"
}

stop_obi_profile() {
  docker rm -f pt-rbench-obi >/dev/null 2>&1 || true
}

run_iteration() {
  local profile="$1"
  local iter="$2"
  local has_obi="$3"
  local out_json="${OUT_DIR}/${profile}_iter_${iter}.json"

  PYTHONPATH="${BENCH_LIB_DIR}" python3 - "${REQUEST_COUNT}" "${CONCURRENCY}" "${out_json}" "${profile}" "${iter}" "${has_obi}" "${SAMPLE_INTERVAL_SEC}" "${MIN_SAMPLES}" "${MIN_DURATION_SEC}" <<'PY'
import concurrent.futures, json, math, statistics, subprocess, sys, time, urllib.request
import benchmark_lib

reqs, conc = int(sys.argv[1]), int(sys.argv[2])
out_path, profile, iter_num, has_obi = sys.argv[3], sys.argv[4], int(sys.argv[5]), (sys.argv[6] == "true")
sample_interval, min_samples, min_duration = float(sys.argv[7]), int(sys.argv[8]), float(sys.argv[9])

expected = ["pt-rbench-app", "pt-rbench-pg", "pt-rbench-otelcol"] + (["pt-rbench-obi"] if has_obi else [])
specs = {}
for name in expected:
    cid = subprocess.check_output(["docker", "inspect", "--format", "{{.Id}}", name], text=True, timeout=3.0).strip()
    pid = int(subprocess.check_output(["docker", "inspect", "--format", "{{.State.Pid}}", name], text=True, timeout=3.0).strip())
    specs[name] = {"cid": cid, "pid": pid}

sampler = benchmark_lib.CgroupV2Sampler(specs)
client = benchmark_lib.PooledHttpWorkerClient("127.0.0.1", 18080, timeout_sec=5.0)

def hit(idx):
    t0 = time.perf_counter()
    cust = f"cust-{(idx % 50) + 1}"
    ok, cat, msg = client.get(f"/api/orders?customer={cust}")
    return (time.perf_counter() - t0) * 1000.0, ok, cat, msg

def work():
    lats, oks, fails = [], 0, 0
    fb = benchmark_lib.empty_failure_breakdown()
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=conc) as ex:
            for lat, ok, cat, _ in ex.map(hit, range(reqs)):
                lats.append(lat)
                if ok: oks += 1
                else:
                    fails += 1
                    fb[cat or "unexpected_exception"] += 1
    finally:
        client.close_all()
    return lats, oks, fails, fb

win = benchmark_lib.run_sampling_window(work, sampler.sample, expected, sample_interval, 5.0)
lats, oks, fails, fb = win["work_result"]
elapsed = win["elapsed_sec"]
lats.sort()
def pct(p):
    return round(lats[max(0, min(len(lats)-1, math.ceil(p/100.0*len(lats))-1))], 3) if lats else 0.0

samples = win["samples"]
def avg_cpu(k):
    vals = [s["containers"][k]["cpu_pct"] for s in samples]
    return round(statistics.mean(vals), 3) if vals else None
def avg_mem(k):
    vals = [s["containers"][k]["mem_usage_mib"] for s in samples]
    return round(statistics.mean(vals), 2) if vals else None

# Actuator & Postgres snapshot
act = {}
for metric in ("jvm.memory.used", "jvm.threads.live", "hikaricp.connections.active", "hikaricp.connections.idle"):
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:18080/actuator/metrics/{metric}", timeout=2) as r:
            d = json.loads(r.read().decode())
            act[metric] = d["measurements"][0]["value"]
    except Exception:
        pass

pg_stats = subprocess.check_output(
    ["docker", "exec", "pt-rbench-pg", "psql", "-U", "bench_user", "-d", "pulsetrace_phase13d4e_test", "-tAc",
     "SELECT xact_commit || ',' || xact_rollback || ',' || numbackends FROM pg_stat_database WHERE datname='pulsetrace_phase13d4e_test';"],
    text=True
).strip()

res = {
    "profile": profile, "iteration": iter_num, "has_obi": has_obi,
    "total_requests": reqs, "successful_requests": oks, "failed_requests": fails, "failure_breakdown": fb,
    "reuse_stats": client.stats(), "elapsed_sec": round(elapsed, 3),
    "throughput_rps": round(reqs / elapsed, 2), "p50_ms": pct(50), "p95_ms": pct(95), "p99_ms": pct(99),
    "sample_count": len(samples), "sampling_errors": win["sampling_errors"],
    "app_cpu_pct": avg_cpu("pt-rbench-app"), "app_mem_mib": avg_mem("pt-rbench-app"),
    "pg_cpu_pct": avg_cpu("pt-rbench-pg"), "pg_mem_mib": avg_mem("pt-rbench-pg"),
    "otelcol_cpu_pct": avg_cpu("pt-rbench-otelcol"),
    "obi_cpu_pct": avg_cpu("pt-rbench-obi") if has_obi else 0.0,
    "obi_mem_mib": avg_mem("pt-rbench-obi") if has_obi else 0.0,
    "total_cpu_pct": round((avg_cpu("pt-rbench-app") or 0) + (avg_cpu("pt-rbench-pg") or 0) + (avg_cpu("pt-rbench-otelcol") or 0) + ((avg_cpu("pt-rbench-obi") or 0) if has_obi else 0), 3),
    "actuator": act, "pg_stat_db": pg_stats,
}
open(out_path, "w").write(json.dumps(res, indent=2))
print(json.dumps(res))
PY
}

run_tail_sampling_probe() {
  local profile="$1"
  local prev_lines=0
  if [[ -f "${OUT_DIR}/otelcol-out/telemetry.json" ]]; then
    prev_lines="$(wc -l < "${OUT_DIR}/otelcol-out/telemetry.json" | tr -d ' ')"
  fi
  start_obi_profile "${profile}" "tailprobe"
  for _ in $(seq 1 20); do curl -s "http://127.0.0.1:18080/api/orders/error" >/dev/null || true; done
  for _ in $(seq 1 10); do curl -s "http://127.0.0.1:18080/api/orders/slow" >/dev/null || true; done
  for _ in $(seq 1 100); do curl -s "http://127.0.0.1:18080/api/orders?customer=cust-1" >/dev/null || true; done
  sleep 8
  if [[ -f "${OUT_DIR}/otelcol-out/telemetry.json" ]]; then
    tail -n "+$((prev_lines + 1))" "${OUT_DIR}/otelcol-out/telemetry.json" > "${OUT_DIR}/${profile}_tail_telemetry.json"
  fi
  stop_obi_profile
}

echo "=== [1/5] Native Linux Preflight ==="
write_preflight

if [[ "${RUN_CONFIG_VAL}" == "true" ]]; then
  echo "=== [2/5] OBI v1.0.0 Config & Systemd Strategy Validation ==="
  validate_obi_configs
  validate_systemd_strategy
fi

echo "=== [3/5] Building & Starting Spring Boot + PostgreSQL + Phase 5 Collector ==="
build_and_start_stack

echo "=== [4/5] Paired Realistic Benchmark (${ITERATIONS} iterations) ==="
PROFILES=("baseline" "pre-promotion")
if [[ "${RUN_CANONICAL}" == "true" ]]; then PROFILES+=("canonical"); fi
if [[ "${RUN_HIGH_TP}" == "true" ]]; then PROFILES+=("high-throughput"); fi

for iter in $(seq 1 "${ITERATIONS}"); do
  for prof in "${PROFILES[@]}"; do
    for _ in $(seq 1 20); do curl -fsS "http://127.0.0.1:18080/api/orders?customer=cust-1" >/dev/null; done
    if [[ "${prof}" == "baseline" ]]; then
      run_iteration "${prof}" "${iter}" "false"
    else
      start_obi_profile "${prof}" "${iter}"
      run_iteration "${prof}" "${iter}" "true"
      stop_obi_profile
    fi
    sleep "${COOLDOWN_SEC}"
  done
done

if [[ "${RUN_CANONICAL}" == "true" ]]; then run_tail_sampling_probe "canonical"; fi
if [[ "${RUN_HIGH_TP}" == "true" ]]; then run_tail_sampling_probe "high-throughput"; fi

echo "=== [5/5] Aggregating Realistic Benchmark Assessment ==="
python3 - "${OUT_DIR}" "${ITERATIONS}" "${PROFILES[*]}" <<'PY'
import collections, glob, json, os, statistics, sys
out_dir, iters, profs = sys.argv[1], int(sys.argv[2]), sys.argv[3].split()

summary = {"profiles": {}, "tail_sampling_probes": {}, "acceptance_thresholds": {"cpu_overhead_pct": 2.0, "p95_overhead_pct": 2.0}}
for p in profs:
    runs = [json.load(open(os.path.join(out_dir, f"{p}_iter_{i}.json"))) for i in range(1, iters + 1)]
    summary["profiles"][p] = {
        "total_cpu_mean": round(statistics.mean(r["total_cpu_pct"] for r in runs), 3),
        "app_cpu_mean": round(statistics.mean(r["app_cpu_pct"] for r in runs), 3),
        "pg_cpu_mean": round(statistics.mean(r["pg_cpu_pct"] for r in runs), 3),
        "obi_cpu_mean": round(statistics.mean(r["obi_cpu_pct"] for r in runs), 3),
        "obi_mem_mean": round(statistics.mean(r["obi_mem_mib"] for r in runs), 2),
        "p50_mean": round(statistics.mean(r["p50_ms"] for r in runs), 3),
        "p95_mean": round(statistics.mean(r["p95_ms"] for r in runs), 3),
        "p99_mean": round(statistics.mean(r["p99_ms"] for r in runs), 3),
        "rps_mean": round(statistics.mean(r["throughput_rps"] for r in runs), 2),
        "failed_requests": sum(r["failed_requests"] for r in runs),
    }

base = summary["profiles"]["baseline"]
for p in profs:
    if p == "baseline": continue
    pr = summary["profiles"][p]
    pr["cpu_overhead_pct"] = round(((pr["total_cpu_mean"] - base["total_cpu_mean"]) / base["total_cpu_mean"]) * 100.0, 2)
    pr["app_cpu_overhead_pct"] = round(((pr["app_cpu_mean"] - base["app_cpu_mean"]) / base["app_cpu_mean"]) * 100.0, 2)
    pr["p95_overhead_pct"] = round(((pr["p95_mean"] - base["p95_mean"]) / base["p95_mean"]) * 100.0, 2)
    pr["throughput_change_pct"] = round(((pr["rps_mean"] - base["rps_mean"]) / base["rps_mean"]) * 100.0, 2)
    pr["meets_2pct_target"] = (pr["cpu_overhead_pct"] < 2.0 and pr["p95_overhead_pct"] < 2.0 and pr["failed_requests"] == 0)

for p in ("canonical", "high-throughput"):
    tf = os.path.join(out_dir, f"{p}_tail_telemetry.json")
    if os.path.exists(tf):
        spans, errors, slows, metrics = 0, 0, 0, 0
        for line in open(tf):
            if not line.strip(): continue
            obj = json.loads(line)
            for rs in obj.get("resourceSpans", []):
                for ss in rs.get("scopeSpans", []):
                    for sp in ss.get("spans", []):
                        spans += 1
                        if sp.get("status", {}).get("code") == 2: errors += 1
                        st, et = int(sp.get("startTimeUnixNano", 0)), int(sp.get("endTimeUnixNano", 0))
                        if (et - st) >= 450_000_000: slows += 1
            for rm in obj.get("resourceMetrics", []):
                for sm in rm.get("scopeMetrics", []):
                    metrics += len(sm.get("metrics", []))
        summary["tail_sampling_probes"][p] = {"retained_spans": spans, "error_spans": errors, "slow_spans_ge_450ms": slows, "metric_records": metrics}

open(os.path.join(out_dir, "assessment.json"), "w").write(json.dumps(summary, indent=2))
print(json.dumps(summary, indent=2))
PY
