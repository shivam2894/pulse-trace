# Phase 13D-3D — Benchmark Harness Stabilization & Native Linux `perf` Profiling Report

**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch:** `main` @ `3efe2fd` (uncommitted local implementation; no commit, push, PR, or workflow dispatch executed)  
**Disposition:** **PASS WITH QUALIFICATIONS** *(Harness stabilization, unit tests, and local Docker pooled-HTTP verification passed; native Linux cgroup v2 host execution and `perf` capture remain pending authorized `ubuntu-24.04` workflow execution.)*

---

## 1. Executive Summary

Phase 13D-3D stabilizes the Phase 13D OBI benchmark harness (`performance/obi/` and `.github/workflows/phase-13d-obi-linux-benchmark.yml`) to eliminate the measurement artifacts confirmed in Phase 13D-3C (`docs/roadmap/phase-13D-3C/phase-13D-3C-report.md`) without modifying OBI configuration, `otel/ebpf-instrument:v1.0.0`, or the strict `<2%` CPU and `<2%` p95 latency acceptance thresholds.

## 2. Phase Objective and Scope

- **In Scope:** `performance/obi/benchmark_lib.py`, `performance/obi/run-linux-benchmark.sh`, `performance/obi/test_benchmark_math.py`, `.github/workflows/phase-13d-obi-linux-benchmark.yml`, and `docs/roadmap/phase-13D-3D/phase-13D-3D-report.md`.
- **Out of Scope (Unchanged):** `infra/obi/obi-config.yaml`, OBI tuning/version, PulseTrace application code, and `<2%` acceptance criteria.

## 3. Phase 13D-3C Findings Addressed

| Finding (13D-3C) | Resolution Implemented (13D-3D) |
|---|---|
| `docker stats --no-stream` `~2.01s–2.59s` blocking cadence | Replaced with direct `CgroupV2Sampler` reading `cpu.stat` (`usage_usec`), `memory.current`, and `/proc/<pid>/stat` |
| Unpooled `urllib` + Go `MaxIdleConnsPerHost=2` (`>20k` `TIME_WAIT`) | Replaced with `PooledHttpWorkerClient` (`http.client.HTTPConnection` per worker thread) + Go `http.Transport{MaxIdleConns: 100, MaxIdleConnsPerHost: 100, IdleConnTimeout: 90s}` |
| Suppressed HTTP exception details in `hit()` | Added exact 10-category `failure_breakdown` + capped `failure_samples` + strict `validate_failure_accounting` |
| Cross-iteration TCP/process state carryover | Added `restart_app_workloads()` + `BENCH_COOLDOWN_SEC` (default `12s`) + `tcp_before`/`tcp_after` diagnostics |
| Cross-runner AWS vs Azure A/B comparison | Added balanced alternating paired execution (`baseline_1, obi_1, obi_2, baseline_2, ...`) on the same runner |
| Missing `perf` profiling | Added optional post-benchmark `run_optional_perf_profiling` (`perf stat` + `perf record`) with explicit `profiling-status.json` |

## 4. Files Changed

- **Phase 13D-3D Modified:**
  - `performance/obi/benchmark_lib.py`
  - `performance/obi/run-linux-benchmark.sh`
  - `performance/obi/test_benchmark_math.py`
  - `.github/workflows/phase-13d-obi-linux-benchmark.yml`
- **Phase 13D-3D Created:**
  - `docs/roadmap/phase-13D-3D/phase-13D-3D-report.md`
- **Pre-existing Uncommitted Files Preserved Untouched:**
  - `infra/obi/obi-config.yaml`, `docs/roadmap/phase-13D-3-performance-investigation/`, `docs/roadmap/phase-13D-3A/`, `docs/roadmap/phase-13D-3B/phase-13D-3B-report.md`, `docs/roadmap/phase-13D-3C/phase-13D-3C-report.md`.

## 5. Resource Sampling Implementation and Measured Cadence

- `CgroupV2Sampler` resolves each container's cgroup v2 directory via `/proc/<pid>/cgroup` (`0::<rel_path>`) with fallbacks to `/sys/fs/cgroup/system.slice/docker-<cid>.scope` and `/sys/fs/cgroup/docker/<cid>`.
- CPU% is computed from `cpu.stat` `usage_usec` deltas over `time.monotonic()` (`compute_cpu_pct_from_usec`), memory is read from `memory.current` (`MiB`), and process ticks are read from `/proc/<pid>/stat` (`read_proc_pid_stat`).
- Counter resets (`curr_usec < prev_usec`), `dt_sec <= 0`, missing cgroup files, or malformed lines raise explicit errors rather than substituting `0`.
- Unit-tested with synthetic cgroup v2 / `/proc` trees (`test_f_cgroup_v2_sampling_and_edge_cases`). Native Linux host cadence (`~0.25s`) will be verified on the next authorized `ubuntu-24.04` run.

## 6. HTTP Pooling Implementation and Connection Reuse Evidence

- **Python (`PooledHttpWorkerClient`):** Thread-local `http.client.HTTPConnection` with `Connection: keep-alive`, single safe reconnect on stale `RemoteDisconnected`/`BrokenPipeError`/`ConnectionResetError`, `close_all()` cleanup, and `connect_count`/`reuse_count`/`reuse_ratio` tracking.
- **Go (`go_app.go`):** Explicit `http.Transport{MaxIdleConns: 100, MaxIdleConnsPerHost: 100, IdleConnTimeout: 90 * time.Second}` shared `http.Client`.
- **Local Docker Verification (`10,000` requests, concurrency `10` against `go_app -> node_app`):**
  - `elapsed=2.852s` (`3,506.3 RPS`), **`10,000/10,000` OK (`0` failures)**
  - `connect_count: 10`, `reuse_count: 9,990`, `reconnect_count: 0`, **`reuse_ratio: 0.999`**
  - `pt-bench-go` `/proc/net/tcp`: `total: 11`, `established: 10`, **`time_wait: 0`**, `listen: 1` (down from `22,432` `TIME_WAIT` sockets in Phase 13D-3C `Exp1B`).

## 7. Failure Classification Implementation and Test Evidence

- Exact categories (`FAILURE_CATEGORIES`): `http_4xx`, `http_5xx`, `connection_refused`, `connection_reset`, `ephemeral_port_exhaustion`, `connect_timeout`, `read_timeout`, `dns_failure`, `other_socket_error`, `unexpected_exception`.
- `validate_failure_accounting` enforces `successful + failed == total` and `sum(failure_breakdown.values()) == failed_requests`.
- `assess_benchmark` aggregates `failure_breakdown_totals` while preserving strict failure on any `failed_requests > 0`.

## 8. TCP Diagnostics and Iteration Isolation

- `read_linux_tcp_diagnostics` and `parse_proc_net_tcp` capture `/proc/net/tcp`, `/proc/net/tcp6`, and `ip_local_port_range` before and after each iteration (host + `pt-bench-go` container).
- `restart_app_workloads()` recreates `pt-bench-go` and `pt-bench-node` with a `BENCH_COOLDOWN_SEC` (default `12s`) between measurements while keeping `pt-bench-otelcol` running.

## 9. Same-Runner Paired Benchmark Methodology

- `run-linux-benchmark.sh` executes balanced alternating pairs on the same runner (`baseline_1, obi_1, obi_2, baseline_2, baseline_3, obi_3, ...`), records `execution_order`, and preserves all per-iteration JSONs.
- `assess_benchmark` continues to require complete, valid `1..N` baseline and OBI pairs before computing overhead.

## 10. Native Linux Profiling Availability and Actual Results

- `run_optional_perf_profiling` runs in step `[4/5]` **after** all strict acceptance measurements complete, checking `command -v perf` and `/proc/sys/kernel/perf_event_paranoid`, running a bounded `4s` `perf stat` and `3s` `perf record`, and writing `profiling-status.json`.
- **Actual Status:** **NOT RUN on native Linux** (macOS host blocks at preflight; `.github/workflows/phase-13d-obi-linux-benchmark.yml` was not dispatched per Phase 13D-3D authorization boundaries).

## 11. Automated Test Results

- `python3 -m py_compile performance/obi/benchmark_lib.py performance/obi/test_benchmark_math.py` → **PASS**
- `python3 -m unittest performance/obi/test_benchmark_math.py -v` → **12/12 PASS** (`2.447s`, including `test_f_cgroup_v2_sampling_and_edge_cases`, `test_g_http_failure_classification_and_pooling`, `test_h_tcp_diagnostics_parsing`, and `test_local_script_execution_blocks_honestly_on_macos`)
- `bash -n performance/obi/run-linux-benchmark.sh` → **PASS**
- `ruby -ryaml -e "YAML.load_file('.github/workflows/phase-13d-obi-linux-benchmark.yml')"` → **PASS (`YAML_OK`)**

## 12. Local vs. Native Linux Verification Distinction

- **Verified Locally (macOS + Docker Desktop `6.10.14-linuxkit`):** Python unit tests (12/12), synthetic cgroup v2 parsing, `PooledHttpWorkerClient` + Go `http.Transport` connection reuse (`99.9%` reuse, `0` `TIME_WAIT`), macOS preflight `BLOCKED` behavior, bash syntax, and workflow YAML.
- **Pending Native Linux (`ubuntu-24.04`):** Live host cgroup v2 `/sys/fs/cgroup` sampling cadence under `run-linux-benchmark.sh` and `perf stat` / `perf record` execution.

## 13. Strict Acceptance-Gate Behavior

- `<2%` CPU overhead, `<2%` p95 latency overhead, `0` failed requests, `min_samples >= 5`, `min_duration >= 2.0s`, process-level `ATTACHED_AND_ATTRIBUTED`, and strict Go/Node OTLP telemetry verification are all preserved unchanged.

## 14. Remaining Limitations and Risks

- GitHub-hosted runners may restrict `perf_event_paranoid` (`> 1`); `run_optional_perf_profiling` handles this non-fatally and records the exact `skip_reason`.
- Shared VM background noise on GitHub-hosted runners still warrants inspecting `cv_pct` alongside paired means.

## 15. Explicit Confirmation

- `infra/obi/obi-config.yaml`, `otel/ebpf-instrument:v1.0.0`, and the `<2%` CPU / `<2%` p95 acceptance thresholds were **NOT** modified.

## 16. Final Disposition

- **Harness Implementation Status:** **COMPLETE** (12/12 unit tests + local Docker pooled-HTTP check passing)
- **Benchmark Measurement Validity:** **READY FOR NATIVE LINUX VALIDATION**
- **Actual OBI Overhead Acceptance Status:** **NOT RUN** (no workflow dispatched in Phase 13D-3D)
- **Phase 13D-3D Disposition:** **PASS WITH QUALIFICATIONS**
