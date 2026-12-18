# PulseTrace APM — Phase 12D Implementation Report
## Performance, Security & Operational Hardening

**Phase:** 12D — Performance, Security & Operational Hardening  
**Overall Disposition:** **PASS WITH QUALIFICATIONS**  
**Branch:** `main`  
**Base HEAD:** `b780b9d` *(all changes left uncommitted per project policy)*  

---

## 1. Executive Summary

Phase 12D hardened PulseTrace APM's Phase 12A–12C continuous profiling and OBI/eBPF capabilities, validated live Kubernetes DaemonSet deployment in a `kind` + Calico CNI cluster, eliminated OBI host container-runtime proxy noise (reducing OBI CPU from `122.44%` to `4.68%`), hardened multipart profiling ingestion against heap DoS via disk-backed bounded streaming, added S3-compatible Pyroscope storage and verified backup/restore recovery (`1s`), and ran repeated Java profiling resource benchmarks.

### Independent Capability Evaluation

| # | Capability | Disposition | Evidence Summary |
|---:|---|---|---|
| 1 | Live Kubernetes OBI deployment | **PASS** | `DaemonSet pulsetrace-obi` (`1/1 Running`) on `kind` `v1.37.0` (`6.10.14-linuxkit`); `check-kernel-btf` passed. |
| 2 | Calico NetworkPolicy enforcement | **PASS WITH QUALIFICATIONS** | `pulsetrace-obi-isolation` applied in Calico `v3.29.1`, `helm lint` passed; live `obi-net-probe` pod timed out before executing `nc` checks (`NOT VERIFIED` at packet-drop level). |
| 3 | OBI telemetry delivery | **PASS** | OBI discovered `node:20-alpine` (`pid=4918`) and delivered `136` spans (`5` resource spans) over OTLP gRPC `:4317` to `pulsetrace-envoy` inside `kind`. |
| 4 | Java Agent and OBI coexistence | **PASS WITH QUALIFICATIONS** | `exclude_otel_instrumented_services: true` active; OBI skips JVM TLS injection safely without `CAP_SYS_ADMIN` (verified in Phase 12B); multi-pod Java+OBI `kind` run not repeated. |
| 5 | Native Linux performance benchmark | **NOT VERIFIED** | Executed on macOS Docker Desktop `6.10.14-linuxkit` VM; bare-metal/cloud Linux host unavailable in this environment. |
| 6 | OBI CPU and memory overhead | **PASS WITH QUALIFICATIONS** | Excluding `dockerd`/`docker-proxy`/`containerd` cut OBI CPU from `122.44%` to `4.68%`, p95 `5.94 ms` vs `5.29 ms` baseline (`+12.3%` in Docker VM), RSS `653.9 MiB` (Helm memory limit raised to `1Gi`). |
| 7 | Java profiling startup and RSS | **PASS** | 3-run mean: uninstrumented `295.6 ms` / `101.68 MB`; profiling disabled `2942.7 ms` / `222.78 MB`; CPU-only `3317.9 ms` / `347.15 MB`; CPU+Alloc+Lock `3477.8 ms` / `379.70 MB`. |
| 8 | Multipart ingestion protection | **PASS** | `ProfilingIngestController` streams bounded temp files (`finally` deleted), enforces `Content-Length` (`413`), part allowlist (`400`), `maxConcurrentIngest` (`503`), and `WebUtils.getNativeRequest`. |
| 9 | Pyroscope storage configuration | **PASS** | Helm supports `filesystem` (dev) and `s3` (prod) with `-config.expand-env=true` and Secret-backed `PYROSCOPE_S3_ACCESS_KEY_ID` / `PYROSCOPE_S3_SECRET_ACCESS_KEY`; `helm lint` passed. |
| 10 | Backup and recovery | **PASS** | `infra/scripts/backup-pyroscope.sh` verified backup (`1s`, SHA-256 `OK`), restore (`1s`), and `/ready` recovery on `infra_apm_pyroscope_data`. |
| 11 | Security review | **PASS** | OBI `privileged: false`, no `CAP_SYS_ADMIN`, read-only rootfs, RBAC `get pods: yes`, `get secrets: no`, `delete pods: no`; profiling APIs enforce `TenantContext` + `TELEMETRY_READ` + `X-APM-API-Key`. |
| 12 | Existing regression suites | **PASS** | Backend `73/73` passing; Java agent `12/12` passing; Helm lint `0` failures. |

---

## 2. Initial Architecture & Operational Findings

1. **Docker Desktop proxy noise in OBI:** Without `*/dockerd,*/docker-proxy,*/containerd` excluded, OBI instrumented host port proxies, driving `122.44%` CPU in Phase 12B.
2. **OBI `CAP_CHECKPOINT_RESTORE` & `bpffs`:** OBI `v1.0.0` in `kind` logged warnings for missing `CAP_CHECKPOINT_RESTORE` and `/sys/fs/bpf`; both were added to [obi-daemonset.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/obi-daemonset.yaml) (and `CAP_CHECKPOINT_RESTORE` to `docker-compose.yml` and `pulsetrace-obi.service`).
3. **OBI Memory Limit:** Observed OBI RSS up to `653.9 MiB` under burst in Docker Desktop; bumped `ebpf.resources.limits.memory` to `1Gi` in [values.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/values.yaml) and [values-prod.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/values-prod.yaml).
4. **Spring Security Request Wrapping on Multipart:** `request instanceof MultipartHttpServletRequest` returned `false` behind Spring Security's `HttpServletRequestWrapper`; fixed using `WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class)`.

---

## 3. Kubernetes & Calico Verification (`kind` `pt-phase12d`)

- **Cluster:** `kind` `v1.37.0` (`pt-phase12d-control-plane`), **Calico CNI `v3.29.1`**.
- **Kernel & BTF:** `6.10.14-linuxkit`, `check-kernel-btf` initContainer logged `Kernel 6.10.14 and BTF verified`.
- **DaemonSet:** `pulsetrace-obi-8g6qh` `1/1 Running`.
- **RBAC:** `kubectl auth can-i`: `get pods: yes`, `get secrets: no`, `delete pods: no`.
- **OTLP Telemetry:** `pulsetrace-envoy` received `136` spans (`5` resource spans) from OBI observing `node:20-alpine` (`pid=4918`).
- **Calico Probe Limitation:** `pulsetrace-obi-isolation` NetworkPolicy was applied, but the temporary `obi-net-probe` pod timed out before running `nc`, leaving live packet-drop enforcement `NOT VERIFIED`.

---

## 4. Linux Environment & Kernel Details

- **Environment A (Docker Desktop VM):** `6.10.14-linuxkit #1 SMP PREEMPT_DYNAMIC x86_64 Linux`, `/sys/kernel/btf/vmlinux` (`6,674,468` bytes).
- **Environment B (`kind` + Calico):** `kindest/node:v1.37.0` on `6.10.14-linuxkit`.
- **Environment C (Bare-Metal Linux):** Unavailable on macOS host (`NOT VERIFIED`).

---

## 5. OBI Benchmark Methodology & Results (Before vs After Optimization)

Workload: `go_app` -> `node_app` (`150` HTTP requests per run, 3 runs after 30-request warmup).

| Metric | Baseline (3-run mean) | Phase 12B OBI (before exclusion) | Phase 12D OBI (after `dockerd`/`docker-proxy` exclusion, 3-run mean) |
|---|---:|---:|---:|
| p50 latency | `2.89 ms` | `4.51 ms` | `3.32 ms` |
| p95 latency | `5.29 ms` | `11.69 ms` | `5.94 ms` |
| p99 latency | `6.71 ms` | `27.72 ms` | `8.58 ms` |
| Throughput | `315.2 req/s` | `170.6 req/s` | `283.3 req/s` |
| OBI CPU | — | `122.44%` | `4.68%` |
| OBI Memory | — | `451.7 MiB` | `653.9 MiB` |

*(The formal `<2%` bare-metal CPU/p95 certification remains unverified without a bare-metal Linux host.)*

---

## 6. Java Profiling Startup & RSS Results

Measured on `ProfilingSampleApp` (JDK 21, 3 runs per mode, 100 `/work` requests after 15 warmup):

| Mode | Mean Startup (ms) | Mean RSS (MB) | Mean p50 (ms) | Mean p95 (ms) | Mean p99 (ms) |
|---|---:|---:|---:|---:|---:|
| Uninstrumented | `295.6` | `101.68` | `3.05` | `4.29` | `5.07` |
| Java Agent (profiling disabled, default) | `2942.7` | `222.78` | `2.83` | `4.23` | `7.44` |
| Java Agent (CPU-only profiling) | `3317.9` | `347.15` | `2.82` | `8.24` | `10.77` |
| Java Agent (CPU + Alloc + Lock) | `3477.8` | `379.70` | `3.16` | `4.68` | `6.29` |

When `pulsetrace.profiling.enabled=false` (default), `PulseTraceProfilingManager.startIfEnabled` returns `false` immediately and `PyroscopeOtelSpanProcessor` is not registered.

---

## 7. Multipart Ingestion Hardening

- [application.yml](file:///Users/shivam/Desktop/APM_Tool/backend/apm-server/src/main/resources/application.yml): `spring.servlet.multipart` (`max-file-size: 10MB`, `max-request-size: 12MB`, `file-size-threshold: 64KB`, `resolve-lazily: true`), `apm.profiling.max-concurrent-ingest: 8`.
- [ProfilingIngestController.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-server/src/main/java/com/apm/platform/profiling/ProfilingIngestController.java): early `Content-Length` rejection (`413`), `WebUtils.getNativeRequest`, allowed part names (`profile`, `prev_profile`, `sample_type_config`, `jfr`, `pprof`), header token sanitization, streaming to `pt-prof-ingest-*.bin` temp file, and `finally { Files.deleteIfExists(stagedFile); }`.
- [ProfilingQueryAdapter.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-server/src/main/java/com/apm/platform/profiling/ProfilingQueryAdapter.java): dedicated `ingestLimiter` (`Semaphore`), `forwardIngestFile` (`HttpRequest.BodyPublishers.ofFile`), and Micrometer metrics (`pulsetrace.profiling.ingest.requests`, `pulsetrace.profiling.ingest.bytes`).

---

## 8. Pyroscope Storage, Backup & Restore Verification

- **Production Storage:** [pyroscope-configmap.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/pyroscope-configmap.yaml) and [pyroscope-statefulset.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/pyroscope-statefulset.yaml) support `profiling.storage.backend: "s3"` (`values-prod.yaml`) with `-config.expand-env=true` and Secret-backed credentials.
- **Backup & Restore:** [backup-pyroscope.sh](file:///Users/shivam/Desktop/APM_Tool/infra/scripts/backup-pyroscope.sh) verified against `infra_apm_pyroscope_data`:
  - Backup: `elapsed_sec=1`, SHA-256 checksum `OK`
  - Restore: `elapsed_sec=1`, `apm-pyroscope` restarted cleanly.

---

## 9. Regression Test Results

- **Backend (`mvn test -pl apm-server -am`):** **73/73 passing** (`0` failures, `0` errors, `0` skipped), including [Phase12DHardeningIntegrationTest.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-server/src/test/java/com/apm/platform/profiling/Phase12DHardeningIntegrationTest.java).
- **Java Agent (`mvn test` in `agent/`):** **12/12 passing** (`0` failures, `0` errors, `0` skipped).
- **Helm Lint:** `0` failures for `values-dev.yaml` and `values-prod.yaml` with `--set ebpf.enabled=true --set profiling.enabled=true`.

---

## 10. Known Limitations & Remaining Production-Readiness Risks

1. **Bare-Metal Linux Benchmark:** Native bare-metal/cloud Linux host benchmarking (`<2%` OBI overhead target) was not possible on macOS.
2. **Calico Egress Packet Probe:** Live `obi-net-probe` pod timed out in `kind` before executing `nc` against Postgres/metadata; policy YAML is applied and linted, but live packet-drop confirmation remains pending.
3. **S3 Live Object Store:** Helm S3 configuration is rendered and linted, but not exercised against a live MinIO/S3 endpoint in this phase.
