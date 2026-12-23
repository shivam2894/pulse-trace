#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — Phase 13D-4E Realistic Spring Boot + PostgreSQL + Phase 5 Tail-Sampling OBI Benchmark

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
BENCH_LIB_DIR="${REPO_ROOT}/performance/obi"
OUT_DIR="${BENCH_OUT_DIR:-/tmp/phase-13d-4e-realistic-benchmark}"

ITERATIONS="${BENCH_ITERATIONS:-5}"
REQUEST_COUNT="${BENCH_REQUEST_COUNT:-6000}"
CONCURRENCY="${BENCH_CONCURRENCY:-10}"
COOLDOWN_SEC="${BENCH_COOLDOWN_SEC:-10}"
SAMPLE_INTERVAL_SEC="${BENCH_SAMPLE_INTERVAL_SEC:-0.25}"
MIN_SAMPLES="${BENCH_MIN_SAMPLES:-5}"
MIN_DURATION_SEC="${BENCH_MIN_DURATION_SEC:-2.0}"
WARMUP_MIN_STABLE="${BENCH_WARMUP_MIN_STABLE:-3}"
WARMUP_MAX_WINDOWS="${BENCH_WARMUP_MAX_WINDOWS:-12}"
WARMUP_SPREAD_PCT="${BENCH_WARMUP_SPREAD_PCT:-12.0}"

RUN_CONFIG_VAL="${BENCH_RUN_CONFIG_VALIDATION:-true}"
RUN_CANONICAL="${BENCH_RUN_CANONICAL:-true}"
RUN_HIGH_TP="${BENCH_RUN_HIGH_THROUGHPUT:-true}"
RUN_PATCHED="${BENCH_RUN_PATCHED:-false}"
ENABLE_OBI_PPROF="${BENCH_ENABLE_OBI_PPROF:-false}"

OBI_IMAGE="${BENCH_OBI_IMAGE:-otel/ebpf-instrument:v1.0.0@sha256:a68d70e934260f72540f157ccf4fb4adfa38f11de060d7d905696dad6a3fca02}"
PATCHED_OBI_IMAGE="${BENCH_PATCHED_OBI_IMAGE:-}"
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

  python3 - "${OUT_DIR}" "${OBI_IMAGE}" <<'PY'
import json, os, platform, subprocess, sys
out_dir, obi_img = sys.argv[1:3]
env_info = {
    "hostname": platform.node(),
    "os": platform.system(),
    "release": platform.release(),
    "arch": platform.machine(),
    "nproc": os.cpu_count(),
    "runner_id": f"{platform.node()}:{platform.machine()}:{os.cpu_count()}",
    "obi_image": obi_img,
}
try:
    env_info["docker_version"] = subprocess.check_output(["docker", "--version"], text=True).strip()
except Exception:
    pass
open(os.path.join(out_dir, "environment.json"), "w").write(json.dumps(env_info, indent=2))
PY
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
  local img="${OBI_IMAGE}"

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
    canonical-patched)
      sed 's|http://envoy:4317|http://pt-rbench-otelcol:4317|g' "${REPO_ROOT}/infra/obi/obi-config.yaml" > "${cfg_file}"
      img="${PATCHED_OBI_IMAGE}"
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
    "${img}" -config /etc/obi/config.yaml >/dev/null
  sleep 5
  docker logs pt-rbench-obi > "${OUT_DIR}/${profile}_iter-${iter}_obi.log" 2>&1 || true
  sudo -n bpftool prog show -j > "${OUT_DIR}/${profile}_iter-${iter}_bpftool_progs.json" 2>/dev/null || echo "[]" > "${OUT_DIR}/${profile}_iter-${iter}_bpftool_progs.json"
}

stop_obi_profile() {
  docker stop -t 10 pt-rbench-obi >/dev/null 2>&1 || true
  docker rm -f pt-rbench-obi >/dev/null 2>&1 || true
}

run_jvm_warmup() {
  echo "=== [3b/6] Dedicated JVM Steady-State Warmup (excluded from measured averages) ==="
  PYTHONPATH="${SCRIPT_DIR}:${BENCH_LIB_DIR}" python3 - "${OUT_DIR}" "${CONCURRENCY}" "${SAMPLE_INTERVAL_SEC}" "${WARMUP_MIN_STABLE}" "${WARMUP_MAX_WINDOWS}" "${WARMUP_SPREAD_PCT}" <<'PY'
import concurrent.futures, json, math, os, statistics, subprocess, sys, time, urllib.request
import benchmark_lib, realistic_bench_lib

out_dir, conc = sys.argv[1], int(sys.argv[2])
sample_interval = float(sys.argv[3])
min_stable, max_win, max_spread = int(sys.argv[4]), int(sys.argv[5]), float(sys.argv[6])

cid = subprocess.check_output(["docker", "inspect", "--format", "{{.Id}}", "pt-rbench-app"], text=True).strip()
pid = int(subprocess.check_output(["docker", "inspect", "--format", "{{.State.Pid}}", "pt-rbench-app"], text=True).strip())
sampler = benchmark_lib.CgroupV2Sampler({"pt-rbench-app": {"cid": cid, "pid": pid}})

def warmup_window(idx):
    reqs = 3000
    client = benchmark_lib.PooledHttpWorkerClient("127.0.0.1", 18080, timeout_sec=5.0)
    def work():
        lats, fails = [], 0
        try:
            with concurrent.futures.ThreadPoolExecutor(max_workers=conc) as ex:
                for ok, _, _ in ex.map(lambda i: client.get(f"/api/orders?customer=cust-{(i%50)+1}"), range(reqs)):
                    if not ok: fails += 1
        finally:
            client.close_all()
        return lats, fails
    def work_timed():
        lats, fails = [], 0
        try:
            with concurrent.futures.ThreadPoolExecutor(max_workers=conc) as ex:
                def hit(i):
                    t0 = time.perf_counter()
                    ok, _, _ = client.get(f"/api/orders?customer=cust-{(i%50)+1}")
                    return (time.perf_counter() - t0) * 1000.0, ok
                for lat, ok in ex.map(hit, range(reqs)):
                    lats.append(lat)
                    if not ok: fails += 1
        finally:
            client.close_all()
        return lats, fails

    win = benchmark_lib.run_sampling_window(work_timed, sampler.sample, ["pt-rbench-app"], sample_interval, 5.0)
    lats, fails = win["work_result"]
    lats.sort()
    p95 = round(lats[max(0, min(len(lats)-1, math.ceil(0.95*len(lats))-1))], 3) if lats else 0.0
    cpus = [s["containers"]["pt-rbench-app"]["cpu_pct"] for s in win["samples"]]
    app_cpu = round(statistics.mean(cpus), 3) if cpus else 0.0
    app_ok = False
    try:
        with urllib.request.urlopen("http://127.0.0.1:18080/actuator/health", timeout=2) as r:
            app_ok = (r.status == 200)
    except Exception:
        pass
    pg_rc = subprocess.run(["docker", "exec", "pt-rbench-pg", "pg_isready", "-U", "bench_user", "-d", "pulsetrace_phase13d4e_test"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode
    return {
        "app_cpu_pct": app_cpu,
        "throughput_rps": round(reqs / win["elapsed_sec"], 2),
        "p95_ms": p95,
        "failed_requests": fails,
        "app_healthy": app_ok,
        "db_healthy": (pg_rc == 0),
        "sample_count": len(cpus),
    }

res = realistic_bench_lib.run_warmup_until_stable(
    warmup_window, min_stable_windows=min_stable, max_windows=max_win, max_rel_spread_pct=max_spread
)
open(os.path.join(out_dir, "warmup.json"), "w").write(json.dumps(res, indent=2))
print(json.dumps({k: v for k, v in res.items() if k != "windows"}))
if not res["warmup_ok"]:
    sys.exit(2)
PY
}

run_iteration() {
  local profile="$1"
  local iter="$2"
  local has_obi="$3"
  local pair_id="$4"
  local block="$5"
  local out_json="${OUT_DIR}/${profile}_iter_${iter}.json"

  PYTHONPATH="${BENCH_LIB_DIR}" python3 - "${REQUEST_COUNT}" "${CONCURRENCY}" "${out_json}" "${profile}" "${iter}" "${has_obi}" "${SAMPLE_INTERVAL_SEC}" "${MIN_SAMPLES}" "${MIN_DURATION_SEC}" "${pair_id}" "${block}" <<'PY'
import concurrent.futures, json, math, os, platform, statistics, subprocess, sys, time, urllib.request
import benchmark_lib

reqs, conc = int(sys.argv[1]), int(sys.argv[2])
out_path, profile, iter_num, has_obi = sys.argv[3], sys.argv[4], int(sys.argv[5]), (sys.argv[6] == "true")
sample_interval, min_samples, min_duration = float(sys.argv[7]), int(sys.argv[8]), float(sys.argv[9])
pair_id, block = sys.argv[10], int(sys.argv[11])
runner_id = f"{platform.node()}:{platform.machine()}:{os.cpu_count()}"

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
    "profile": profile, "iteration": iter_num, "pair_id": pair_id, "block": block,
    "runner_id": runner_id, "is_warmup": False, "has_obi": has_obi,
    "window_start_ts": round(win["window_start_ts"], 3), "window_end_ts": round(win["window_end_ts"], 3),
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
  local t0 t_load t_obi_wait t_obi_stop t_col_wait
  t0="$(date +%s)"
  start_obi_profile "${profile}" "tailprobe"
  # 1. Generate normal, error (HTTP 500), and slow (>500ms) traces
  for _ in $(seq 1 20); do curl -s "http://127.0.0.1:18080/api/orders/error" >/dev/null || true; done
  for _ in $(seq 1 10); do curl -s "http://127.0.0.1:18080/api/orders/slow" >/dev/null || true; done
  for _ in $(seq 1 100); do curl -s "http://127.0.0.1:18080/api/orders?customer=cust-1" >/dev/null || true; done
  t_load="$(date +%s)"
  # 2. Keep OBI running to export spans & 2s RED metrics
  sleep 8
  t_obi_wait="$(date +%s)"
  # 3. Gracefully stop OBI (SIGTERM flush)
  stop_obi_profile
  t_obi_stop="$(date +%s)"
  # 4. Allow Collector tail_sampling (5s decision_wait) + batch (2s) + file flush to complete
  sleep 9
  t_col_wait="$(date +%s)"
  if [[ -f "${OUT_DIR}/otelcol-out/telemetry.json" ]]; then
    tail -n "+$((prev_lines + 1))" "${OUT_DIR}/otelcol-out/telemetry.json" > "${OUT_DIR}/${profile}_tail_telemetry.json"
  fi
  python3 - "${OUT_DIR}/${profile}_drain_timing.json" "$((t_load - t0))" "$((t_obi_wait - t_load))" "$((t_obi_stop - t_obi_wait))" "$((t_col_wait - t_obi_stop))" <<'PY'
import json, sys
json.dump({"load_sec": int(sys.argv[2]), "obi_export_wait_sec": int(sys.argv[3]), "obi_graceful_stop_sec": int(sys.argv[4]), "collector_drain_wait_sec": int(sys.argv[5])}, open(sys.argv[1], "w"), indent=2)
PY
}

echo "=== [1/6] Native Linux Preflight ==="
write_preflight

if [[ "${RUN_CONFIG_VAL}" == "true" ]]; then
  echo "=== [2/6] OBI v1.0.0 Config & Systemd Strategy Validation ==="
  validate_obi_configs
  validate_systemd_strategy
fi

echo "=== [3/6] Building & Starting Spring Boot + PostgreSQL + Phase 5 Collector ==="
build_and_start_stack
run_jvm_warmup

echo "=== [4/6] Interleaved Paired Realistic Benchmark (${ITERATIONS} blocks) ==="
OBI_PROFILES=("pre-promotion")
if [[ "${RUN_CANONICAL}" == "true" ]]; then OBI_PROFILES+=("canonical"); fi
if [[ "${RUN_HIGH_TP}" == "true" ]]; then OBI_PROFILES+=("high-throughput"); fi
if [[ "${RUN_PATCHED}" == "true" ]]; then OBI_PROFILES+=("canonical-patched"); fi

PYTHONPATH="${SCRIPT_DIR}" python3 - "${OUT_DIR}" "${ITERATIONS}" "${OBI_PROFILES[*]}" <<'PY'
import json, os, sys, realistic_bench_lib
out_dir, iters, profs = sys.argv[1], int(sys.argv[2]), sys.argv[3].split()
plan = realistic_bench_lib.build_interleaved_plan(profs, iterations=iters)
open(os.path.join(out_dir, "measurement-plan.json"), "w").write(json.dumps(plan, indent=2))
PY

while IFS='|' read -r prof iter has_obi pair_id block; do
  if [[ "${has_obi}" == "false" ]]; then
    run_iteration "${prof}" "${iter}" "false" "${pair_id}" "${block}"
  else
    start_obi_profile "${prof}" "${iter}"
    run_iteration "${prof}" "${iter}" "true" "${pair_id}" "${block}"
    stop_obi_profile
  fi
  sleep "${COOLDOWN_SEC}"
done < <(python3 -c "import json; [print(f\"{x['profile']}|{x['iteration']}|{str(x['has_obi']).lower()}|{x['pair_id']}|{x['block']}\") for x in json.load(open('${OUT_DIR}/measurement-plan.json'))]")

echo "=== [5/6] Tail-Sampling & Independent RED Metrics Probes ==="
if [[ "${RUN_CANONICAL}" == "true" ]]; then run_tail_sampling_probe "canonical"; fi
if [[ "${RUN_HIGH_TP}" == "true" ]]; then run_tail_sampling_probe "high-throughput"; fi
if [[ "${RUN_PATCHED}" == "true" ]]; then run_tail_sampling_probe "canonical-patched"; fi

echo "=== [6/6] Paired Statistical Assessment & Evidence Gates ==="
PYTHONPATH="${SCRIPT_DIR}" python3 - "${OUT_DIR}" "${ITERATIONS}" "${OBI_PROFILES[*]}" <<'PY'
import json, os, sys
import realistic_bench_lib

out_dir, iters, profs = sys.argv[1], int(sys.argv[2]), sys.argv[3].split()
plan = json.load(open(os.path.join(out_dir, "measurement-plan.json")))
measurements = []
for step in plan:
    p_path = os.path.join(out_dir, f"{step['profile']}_iter_{step['iteration']}.json")
    if os.path.exists(p_path):
        measurements.append(json.load(open(p_path)))
open(os.path.join(out_dir, "measurements.json"), "w").write(json.dumps(measurements, indent=2))

warmup = json.load(open(os.path.join(out_dir, "warmup.json")))
paired = realistic_bench_lib.compute_paired_overhead(measurements, profs, min_valid_pairs=iters)
open(os.path.join(out_dir, "paired-results.json"), "w").write(json.dumps(paired, indent=2))

tail_res, red_res = {}, {}
for p in ("canonical", "high-throughput", "canonical-patched"):
    tf = os.path.join(out_dir, f"{p}_tail_telemetry.json")
    if os.path.exists(tf):
        tail_res[p] = realistic_bench_lib.validate_tail_sampling_telemetry(tf, is_head_sampled=(p == "high-throughput"))
        red_res[p] = realistic_bench_lib.validate_red_metrics(tf)

open(os.path.join(out_dir, "tail-sampling-results.json"), "w").write(json.dumps(tail_res, indent=2))
open(os.path.join(out_dir, "red-metrics-results.json"), "w").write(json.dumps(red_res, indent=2))
open(os.path.join(out_dir, "telemetry-validation.json"), "w").write(json.dumps({"tail_sampling": tail_res, "red_metrics": red_res}, indent=2))

ass = realistic_bench_lib.assess_realistic_benchmark(warmup, paired, tail_res, red_res)
open(os.path.join(out_dir, "assessment.json"), "w").write(json.dumps(ass, indent=2))

with open(os.path.join(out_dir, "benchmark-summary.md"), "w") as fp:
    fp.write(f"# Phase 13D-4F Realistic Benchmark Summary\n\n- **Status:** {ass['status']}\n- **Evidence Valid:** {ass['evidence_valid']}\n- **Reason:** {ass['reason']}\n")
    for p, pdata in paired["profiles"].items():
        fp.write(f"- **{p}**: valid_pairs={pdata['valid_pairs_count']}, cpu_ov_mean={pdata['cpu_overhead_pct']['mean']}%, p95_ov_mean={pdata['p95_overhead_pct']['mean']}%, perf={ass['profile_acceptance'].get(p)}\n")

print(json.dumps(ass, indent=2))
if not ass["evidence_valid"]:
    sys.exit(2)
if ass["status"] == "FAIL":
    sys.exit(1)
PY
