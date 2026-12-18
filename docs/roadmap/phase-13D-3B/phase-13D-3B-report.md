# Phase 13D-3B — Native Linux Validation of Tuned OBI Configuration Report

**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch:** `main` @ `ebf006a` *(Phase 13D-3B changes prepared locally; NOT committed, pushed, or executed on GitHub Actions per Section 1 & Section 8)*  
**Target Configurations:**
- **Configuration A (`standard-excl-proxies`):** Existing baseline OBI settings (`ebpf.track_request_headers: false`, no `wakeup_len`/`batch_length` overrides; Run `50339249475` baseline).
- **Configuration B (`tuned-wakeup-500`):** Adopted Phase 13D-3A ringbuffer tuning (`ebpf.track_request_headers: false`, `ebpf.wakeup_len: 500`, `ebpf.batch_length: 100`).

---

## 1. Prepared Changes
1. **`performance/obi/run-linux-benchmark.sh`:** Added `tuned-wakeup-500` `OBI_PROFILE` branch injecting `wakeup_len: 500` and `batch_length: 100` under `ebpf:` while keeping `otel/ebpf-instrument:v1.0.0`, Go → Node workload, `30,000` requests/iteration, concurrency `10`, OTLP export, and `< 2%` thresholds identical.
2. **`performance/obi/benchmark_lib.py`:** Added `shared_trace_ids` (`len(go_trace_ids & node_trace_ids)`) to `verify_otlp_telemetry_file` and `write_summary_md` to verify Go → Node distributed trace continuity on native Linux.
3. **`.github/workflows/phase-13d-obi-linux-benchmark.yml`:** Added `tuned-wakeup-500` to `inputs.obi_profile.options` and input validation (`workflow_dispatch` only, `ubuntu-24.04`, `permissions: contents: read`, `persist-credentials: false`, SHA-pinned actions).
4. **`performance/obi/test_benchmark_math.py`:** Verified `shared_trace_ids` tracking in unit tests.

## 2. Local Phase 13D-3A Reference Comparison (`task-6042`, LinuxKit VM)
- Control (`1_control_wildcard_100pct`): OBI CPU `157.69%`, `1,054.3 req/s`, p95 `17.204 ms`, `116` shared `traceId`s.
- Tuned (`5_workstream_d_wakeup_500`): OBI CPU `110.05%` (`-30.2%`), `1,181.8 req/s` (`+12.1%`), p95 `18.015 ms`, `952` shared `traceId`s.

## 3. Local Validation Results
- `python3 -m py_compile performance/obi/benchmark_lib.py performance/obi/test_benchmark_math.py` → `PY_COMPILE_OK`
- `python3 -m unittest performance/obi/test_benchmark_math.py -v` → **9/9 passed**
- `bash -n performance/obi/run-linux-benchmark.sh` → `BASH_SYNTAX_OK`
- `ruby -ryaml` workflow & `obi-config.yaml` validation → `YAML_OK`

## 4. Hosted Linux Comparison & Final Disposition
- **Hosted Linux Execution Status:** **PENDING AUTHORIZATION** — Changes exist only in the local uncommitted working tree; GitHub Actions (`ubuntu-24.04`) cannot execute them until committed and pushed to `origin/main` and triggered via `workflow_dispatch`.
- **Disposition:** **PREPARED — AWAITING COMMIT, PUSH & WORKFLOW AUTHORIZATION**
