# Phase 13D-3 — Final Remediation & Closure Report

**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch:** `main`  
**HEAD:** `b780b9d` *(all uncommitted entries preserved)*  
**Final Disposition:** **IMPLEMENTATION COMPLETE — READY FOR HOSTED LINUX EXECUTION**

---

## 1. Exact Defects Corrected
1. **Global BPF Program-ID Correlation Replaced with Process-Level Attribution:** Previously, any newly loaded BPF program ID in the global before/after diff could be attributed to OBI. Now `correlate_ebpf_attachment` requires `obi_pids` (container host PID + child PIDs) to match `bpftool prog show -j` `pids` ownership metadata and `perf_event` `pid`s, classifying `ATTACHED_AND_ATTRIBUTED`, `LOADED_ONLY`, `NOT_ATTACHED`, or `UNVERIFIABLE`.
2. **Lexical Iteration Sorting Fixed for 3–10 Iterations:** Replaced lexical `glob` sorting (`baseline_iter_10.json` before `baseline_iter_2.json`) with numeric regex parsing `_collect_sorted_iteration_files` and strict `1..N` pairing.
3. **Mandatory Request Accounting:** Enforces integer, non-negative `total_requests`, `successful_requests`, and `failed_requests` on every baseline and OBI iteration, verifying `successful_requests + failed_requests == total_requests == expected_requests` and `failed_requests == 0` (never defaulting missing fields to `0`).
4. **Actual Sampling Coverage & Bounded Timeouts:** Records `window_start_ts` / `window_end_ts`, excludes out-of-window samples, checks `timestamp_span_sec >= min_duration_sec * 0.5`, rejects excessive gaps (`> max(sample_interval * 3.5, 2.0)`), adds `timeout=3.0` to `docker stats`/`docker inspect`, and verifies `sampler_thread.join(timeout=5.0)` (`sampler_stopped_cleanly`).
5. **Strict OTLP Metric Identity Validation:** Removed metric-name prefix fallback (`http.`, `rpc.`, `db.`) so only metrics whose resource `service.name` matches `GO_SERVICES` (`go_app`) or `NODE_SERVICES` (`node_app`, `node`) with non-empty `dataPoints` satisfy workload metric validation.

## 2. Files Modified
- `performance/obi/benchmark_lib.py`
- `performance/obi/run-linux-benchmark.sh`
- `performance/obi/test_benchmark_math.py`
- `docs/roadmap/phase-13D/phase-13D-report.md`
- `docs/roadmap/phase-13D-3-final-remediation/phase-13D-3-final-remediation-report.md`

## 3. Implementation Decisions
- Shared logic lives in `performance/obi/benchmark_lib.py` so `run-linux-benchmark.sh` and `test_benchmark_math.py` execute the exact same verification, aggregation, and assessment code.
- `.github/workflows/phase-13d-obi-linux-benchmark.yml` was kept unchanged (`workflow_dispatch` only, `ubuntu-24.04`, `permissions: contents: read`, `persist-credentials: false`, SHA-pinned actions, `request_count=3000`, `retention-days: 30`).

## 4. Regression Tests Added & Results
Executed `python3 -m unittest performance/obi/test_benchmark_math.py -v` (**7/7 passed**, 0 failed, 0 skipped, exit code `0`):
- `test_a_process_level_ebpf_attribution` — OBI-owned attached passes (`ATTACHED_AND_ATTRIBUTED`), unrelated PID attached fails (`NOT_ATTACHED`), loaded without attachment fails (`LOADED_ONLY`), missing `pids` metadata or empty `obi_pids` yields `UNVERIFIABLE` (`BLOCKED`).
- `test_b_ten_iteration_numeric_ordering_and_pairing` — Full 10-iteration numeric pairing passes; mismatched iteration identity fails.
- `test_c_mandatory_request_accounting` — Missing `failed_requests`, negative values, mismatched totals, string types, and nonzero failures all return `FAIL` (exit `1`).
- `test_d_sampling_coverage_window_gaps_and_thread_stop` — Valid coverage passes; 5 samples compressed to `0.04s`, out-of-window samples, `2.1s` gaps, missing OBI container, sampling errors, and unstopped sampler thread all fail.
- `test_e_strict_otlp_metric_identity_rejects_unrelated_http_fake_metric` — Unrelated service emitting `http.fake.metric` fails workload metric validation.
- `test_numerical_integrity_and_variance_qualification` — `None`/`NaN` in `p99_ms` returns `FAIL` (exit `1`).
- `test_local_script_execution_blocks_honestly_on_macos` — Controlled execution of `run-linux-benchmark.sh` on macOS returns exit `2` (`BLOCKED`) with `preflight.txt`, `assessment.json`, and `summary.md` preserved.

## 5. Local Validation Commands & Exit Codes
| Command | Result | Exit Code |
|---|---|---:|
| `python3 -m py_compile performance/obi/benchmark_lib.py performance/obi/test_benchmark_math.py` | `PY_COMPILE_OK` | `0` |
| `python3 -m unittest performance/obi/test_benchmark_math.py -v` | `7/7 passed` | `0` |
| `bash -n performance/obi/run-linux-benchmark.sh` | `BASH_SYNTAX_OK` | `0` |
| `ruby -ryaml` workflow schema & security check | `YAML_AND_SECURITY_OK` | `0` |

## 6. eBPF Process-Attribution Evidence Design
- Host OBI PID + child PIDs (`pgrep -P`) are captured from `pt-bench-obi` and matched against `bpftool prog show -j` `pids[].pid` and `bpftool perf show -j` `pid`, plus `bpf_link`/`net` `prog_id` correlation against `obi_owned_program_ids`.

## 7. Sampling Coverage & Telemetry-Validation Evidence
- `0.5s` `docker stats` cadence with `MIN_SAMPLES_PER_ITERATION=5`, `MIN_DURATION_SEC=2.0`, `timestamp_span_sec >= 1.0`, and gap tolerance `<= 2.0s`.
- Collector `file` exporter JSON (`/otelcol-out/telemetry.json`) independently reports `valid_span_records`, `go_workload_spans`, `node_workload_spans`, `valid_metrics_records`, `go_metric_data_points`, and `node_metric_data_points`.

## 8. Ten-Iteration Validation
- Verified numerically via `test_b_ten_iteration_numeric_ordering_and_pairing` across `baseline_iter_1..10.json` and `obi_iter_1..10.json`.

## 9. Numerical & Variance Qualification
- Enforces finite CPU `>= 0` (baseline `> 0`), finite latency `> 0`, finite throughput `> 0`, and computes per-iteration values, mean, median, stdev, and `cv_pct`, flagging `HIGH_VARIANCE_QUALIFICATION` if `cv_pct > 10%` on shared GitHub-hosted VMs while preserving the `< 2%` threshold.

## 10. Workflow Security Review
- `workflow_dispatch` only, `ubuntu-24.04`, `permissions: contents: read`, `persist-credentials: false`, SHA-pinned `actions/checkout` and `actions/upload-artifact`, no secrets, `timeout-minutes: 25`, `retention-days: 30`.

## 11. Git Status & Preservation Confirmation
- Branch `main` @ `b780b9d`, all prior uncommitted work preserved (`130` entries). Zero commits, pushes, PRs, merges, or GitHub Actions executions occurred.

## 12. Final Disposition & Remaining Operational Dependency
- **Disposition:** **IMPLEMENTATION COMPLETE — READY FOR HOSTED LINUX EXECUTION**
- **Remaining Operational Action:** Separately authorized manual `workflow_dispatch` execution of `.github/workflows/phase-13d-obi-linux-benchmark.yml` on GitHub-hosted `ubuntu-24.04`.

---

## 13. Final Targeted Corrections (Per-Iteration Numerical Validation & Synchronized Sampling Boundaries)
1. **Correction A — Per-Iteration Numerical Validation Before Aggregation (`validate_iteration_numerics` in `performance/obi/benchmark_lib.py`):**
   - Validates every baseline and OBI iteration immediately upon loading, before aggregate calculation: `app_avg_cpu_pct` (finite `>= 0`, baseline `> 0`), `total_avg_cpu_pct` & `obi_avg_cpu_pct` (finite `>= 0`), optional peak CPU fields (finite `>= 0`), `p50_ms` / `p95_ms` / `p99_ms` / `throughput_rps` / `app_avg_mem_mib` (finite `> 0`), `obi_avg_mem_mib` & optional `obi_peak_mem_mib` (finite `> 0` for OBI, finite `>= 0` for baseline).
   - Rejects negative values, zeros on latency/throughput, `NaN`, `Infinity`, booleans, strings, `None`, and missing mandatory fields with `FAIL` (exit `1`), while preserving legitimate baseline `0.0` OBI-only values.
2. **Correction B — Synchronized Workload-Bounded Sampling (`run_sampling_window` in `performance/obi/benchmark_lib.py` & `performance/obi/run-linux-benchmark.sh`):**
   - Synchronizes sampler start with `start_event` immediately after `window_start_ts = time.time()`, captures `window_end_ts = time.time()` immediately after `work_fn()` completes (before `sampler_thread.join(timeout=5.0)`), and rejects pre-/post-workload or shutdown-delayed samples (`out_of_window_samples_count`).
3. **Updated Regression & Validation Results:**
   - `python3 -m py_compile performance/obi/benchmark_lib.py performance/obi/test_benchmark_math.py` → `PY_COMPILE_OK` (exit `0`)
   - `python3 -m unittest performance/obi/test_benchmark_math.py -v` → **9/9 passed** (exit `0`), including `test_correction_a_per_iteration_validation_before_aggregation` and `test_correction_b_sampling_window_boundaries_and_coordination`.
   - `bash -n performance/obi/run-linux-benchmark.sh` → `BASH_SYNTAX_OK` (exit `0`)
   - `ruby -ryaml` workflow validation → `YAML_VALIDATION_OK` (exit `0`)
   - Git state: `main` @ `b780b9d` (`131` uncommitted entries preserved; no commits, pushes, PRs, or GitHub Actions executions).

---

## 14. Authorized Hosted Linux Benchmark Execution (Run `50336999937`, 2026-12-18)
- **Workflow Run:** `50336999937` (`https://github.com/shivam2894/pulse-trace/actions/runs/50336999937`), `workflow_dispatch` on `main` (`5f57ffd`).
- **Artifact:** `phase-13d-obi-linux-benchmark` (ID `17243239978`, `3620` bytes, `sha256:f56f70bee80e20c19ef6c085e3dabc2628e4f2c82f20a2c0a2c5402f62a38569`).
- **Runner Environment (Preflight PASSED):**
  - OS / Kernel / Arch: `Ubuntu 24.04.5 LTS`, `7.0.0-1020-azure`, `x86_64`
  - CPU / Memory: `4` vCPUs (`AMD EPYC 7763`), `15,983 MiB` RAM
  - Kernel BTF & bpffs: `/sys/kernel/btf/vmlinux` = `7,320,981` bytes; `/sys/fs/bpf` = `bpf_fs`; `cgroup2fs`; `/usr/sbin/bpftool`; Docker `28.0.4`
- **Failure Evidence:**
  - `assessment.json`: `{"status": "BLOCKED", "reason": "Aborted unexpectedly with exit code 1."}`
  - Job log line 160: `Error response from daemon: manifest for otel/opentelemetry-collector-contrib@sha256:f563e1c934260f72540f157ccf4fb4adfa38f11de060d7d905696dad6a3fca02 not found: manifest unknown`
  - Root cause: `OTELCOL_IMAGE` in `performance/obi/run-linux-benchmark.sh` had a corrupted digest suffix (valid digest for `otel/opentelemetry-collector-contrib:0.167.0` is `sha256:f563e1c93442c64c14b6922c9ec92ef611b74af509987e17014e685d64f2b8d0`).
---

## 15. Final Hosted Linux Benchmark Execution (Run `50339249475`, 2026-12-18)
- **Workflow Run:** `50339249475` (`https://github.com/shivam2894/pulse-trace/actions/runs/50339249475`), `workflow_dispatch` on `main` (`eb2820f`), `ubuntu-24.04` (`7.0.0-1020-azure`, `AMD EPYC 7763`, `4` vCPUs, `15,983 MiB` RAM).
- **Verification Gates Passed:**
  - `ATTACHED_AND_ATTRIBUTED` on all 3 OBI iterations (`bpftool perf.pid` + `bpftool link` correlation).
  - `3/3` baseline and `3/3` OBI iterations complete (`0` failed requests across `180,000` total requests, `0` sampling errors).
  - Structured OTLP verification: `446,464` spans (`332,392` `go_app`, `114,072` `node_app`), `98` valid metric records (`246` `go_app` + `279` `node_app` data points), `0` malformed JSON lines.
- **Performance Results (`30,000` requests/iter, concurrency `10`):**
  - Baseline: CPU `103.475%` (CV `2.18%`), p50 `5.282 ms`, p95 `9.744 ms` (CV `0.7%`), p99 `12.416 ms`, throughput `1740.89 req/s`, app mem `60.13 MiB`.
  - OBI (`otel/ebpf-instrument:v1.0.0`): total CPU `186.361%` (CV `10.36%`, OBI-only `41.608%`), p50 `6.761 ms`, p95 `13.356 ms` (CV `5.37%`), p99 `17.906 ms`, throughput `1337.047 req/s`, OBI mem `389.45 MiB`.
  - **Overhead:** CPU **`+80.1%`**, p95 **`+37.07%`**, p50 **`+28.0%`**, p99 **`+44.22%`**, throughput **`-23.2%`**.
  - **Variance Qualification:** `HIGH_VARIANCE_QUALIFICATION` (OBI total CPU CV `10.36%` on shared GitHub-hosted VM).
- **Final Disposition:** **FAIL — BENCHMARK ACCEPTANCE CRITERIA NOT MET** *(all verification gates succeeded on native Linux, and the measured overhead exceeded the `< 2.0%` CPU and p95 latency targets without altering thresholds).*
