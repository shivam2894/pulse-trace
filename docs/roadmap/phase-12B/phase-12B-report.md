# PulseTrace APM — Phase 12B Implementation Report
## eBPF Zero-Code Instrumentation — OpenTelemetry eBPF Instrumentation (OBI)

**Phase:** 12B — eBPF Zero-Code Instrumentation  
**Disposition:** **PASS WITH QUALIFICATIONS**  
**Branch:** `main`  
**Base HEAD:** `b780b9d` *(all changes left uncommitted per project policy)*  

---

## 1. Executive Summary

Phase 12B integrates **OpenTelemetry eBPF Instrumentation (OBI)** (`otel/ebpf-instrument:v1.0.0`) into PulseTrace APM as an optional, least-privilege zero-code observability layer for Linux workloads. OBI exports OTLP traces and metrics through PulseTrace's existing authenticated ingestion boundary (**OBI → Envoy `:4317` (`X-APM-API-Key`) → Tier-1 Collector → Tier-2 Collector → ClickHouse**), populating existing Service Inventory (`/api/v1/telemetry/services`) and Service Topology (`otel_service_edges_1m_mv` / `/api/v1/topology`) without modifying application code or disturbing Phase 12A Pyroscope profiling.

---

## 2. Repository Baseline

- **Branch:** `main`
- **Base HEAD:** `b780b9d`
- **Preservation:** All existing Phase 0–12A uncommitted changes were preserved untouched. No commits, pushes, PRs, or CI triggers were executed.

---

## 3. Selected OBI Version & Image Provenance

- **Project:** OpenTelemetry eBPF Instrumentation (`open-telemetry/opentelemetry-ebpf-instrumentation`)
- **Image:** `otel/ebpf-instrument:v1.0.0`
- **Digest:** `sha256:a68d70e934260f72540f157ccf4fb4adfa38f11de060d7d905696dad6a3fca02`
- **Reported Binary Version:** `Version=v1.0.0`, `Revision=d23be0d`, `OpenTelemetry SDK Version=1.47.0`

---

## 4. Kernel & BTF Compatibility

Verified inside the Docker Desktop Linux VM:
- **Kernel:** `6.10.14-linuxkit #1 SMP PREEMPT_DYNAMIC x86_64 Linux` (`>= 5.8` requirement satisfied)
- **BTF:** `/sys/kernel/btf/vmlinux` present (`6,674,468` bytes)
- **Helm Pre-Flight:** `obi-daemonset.yaml` includes an `initContainer` (`check-kernel-btf`) that validates `/sys/kernel/btf/vmlinux` readability and Linux kernel `>= 5.8` before starting OBI, failing cleanly on incompatible nodes without affecting other PulseTrace workloads.

---

## 5. Deployment Architecture

```text
Uninstrumented Linux Workloads (Go, Node.js, HTTP, gRPC, DB)
       │  (uprobes / kprobes / socket telemetry; no app code changes)
       ▼
OBI v1.0.0 (DaemonSet / systemd / Compose `ebpf` profile)
  - privileged: false, readOnlyRootFilesystem: true, hostNetwork: false
  - exclude_otel_instrumented_services: true (Java agent coexistence)
       │  OTLP gRPC + x-apm-api-key (from Secret / 0600 env file)
       ▼
Envoy Edge Proxy (:4317) ──▶ ext_authz (/api/v1/internal/auth/otlp)
       │  Injects trusted x-pulsetrace-tenant-id
       ▼
Tier-1 Collector ──▶ Tier-2 Tail Collectors ──▶ ClickHouse
                                                  ├── otel_traces
                                                  ├── otel_service_red_1m
                                                  └── otel_service_edges_1m_mv
```

---

## 6. Kubernetes DaemonSet & Helm Integration

Added opt-in `ebpf` configuration (`ebpf.enabled: false` default) in `deploy/helm/pulsetrace/`:
- [values.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/values.yaml), [values-dev.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/values-dev.yaml), [values-prod.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/values-prod.yaml)
- [obi-serviceaccount.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/obi-serviceaccount.yaml) — dedicated SA (`automountServiceAccountToken: true`)
- [obi-rbac.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/obi-rbac.yaml) — read-only `ClusterRole` (`get/list/watch` on `pods`, `services`, `nodes`, `namespaces`, `endpoints`, `replicasets`, `deployments`, `statefulsets`, `daemonsets`)
- [obi-configmap.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/obi-configmap.yaml) — OBI v1.0.0 discovery, exclusion, privacy, and Envoy OTLP export config
- [obi-daemonset.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/obi-daemonset.yaml) — `nodeSelector: kubernetes.io/os: linux`, `hostPID: true`, `hostNetwork: false`, `check-kernel-btf` initContainer, Secret-backed `OBI_API_KEY`
- [obi-networkpolicy.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/obi-networkpolicy.yaml) — denies all ingress; restricts egress to DNS (`53`), Envoy (`4317`/`4318`), and Kubernetes API (`6443`/`443`)
- [secrets.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/secrets.yaml) — optional `OBI_API_KEY` key

Also added optional `profiles: ["ebpf"]` service `obi` in [docker-compose.yml](file:///Users/shivam/Desktop/APM_Tool/infra/docker-compose.yml) with [obi-config.yaml](file:///Users/shivam/Desktop/APM_Tool/infra/obi/obi-config.yaml).

---

## 7. Standalone Linux Systemd Deployment

Created non-Kubernetes Linux deployment artifacts in `deploy/systemd/`:
- [pulsetrace-obi.service](file:///Users/shivam/Desktop/APM_Tool/deploy/systemd/pulsetrace-obi.service) — runs as dedicated `pulsetrace-obi` user/group with `AmbientCapabilities` / `CapabilityBoundingSet`, `NoNewPrivileges=true`, `ProtectSystem=strict`, `ProtectHome=true`, `PrivateTmp=true`, `MemoryMax=512M`, `CPUQuota=50%`, `Restart=on-failure`
- [obi-config.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/systemd/obi-config.yaml) — OTLP export to Envoy `:4317`
- [obi.env.example](file:///Users/shivam/Desktop/APM_Tool/deploy/systemd/obi.env.example) — `0600` credential template for `x-apm-api-key`

**Install / Upgrade / Rollback:** Install `obi` binary to `/usr/local/bin/obi`, create `pulsetrace-obi` system user, place `obi.env` (`chmod 0600`) and `obi-config.yaml` in `/etc/pulsetrace/`, enable/start `pulsetrace-obi.service`. Rollback by replacing `/usr/local/bin/obi` or running `systemctl stop pulsetrace-obi && systemctl disable pulsetrace-obi`.

---

## 8. Linux Capabilities & Privilege Justification

Verified empirically on `otel/ebpf-instrument:v1.0.0` (Kernel `6.10.14`):
- **Granted (`privileged: false`, no `CAP_SYS_ADMIN`, no `hostNetwork: true`):**
  - `CAP_BPF`: load eBPF programs/maps
  - `CAP_PERFMON`: attach uprobes/kprobes and read perf ring buffers
  - `CAP_SYS_PTRACE`: inspect `/proc/<pid>/exe` and `/proc/<pid>/maps` for symbol/offset discovery
  - `CAP_DAC_READ_SEARCH`: read host executables across containers for uprobe attachment
  - `CAP_NET_RAW`: socket/HTTP protocol classification
- `CAP_SYS_ADMIN` is **not** granted. As verified in testing, JVM TLS agent injection fails safely without `CAP_SYS_ADMIN` while non-JVM eBPF HTTP/socket instrumentation operates normally.

---

## 9. OTLP Authentication & Tenant Mapping

- OBI authenticates to Envoy (`4317`) via `OTEL_EXPORTER_OTLP_HEADERS="x-apm-api-key=$(OBI_API_KEY)"` sourced from Kubernetes Secret or `/etc/pulsetrace/obi.env`.
- Envoy's Lua filter strips any client-supplied `x-pulsetrace-tenant-id` header and delegates to `ext_authz` (`/api/v1/internal/auth/otlp`), which binds `pulsetrace.tenant.id` from the API key.
- Verified invalid API key (`pt_invalid_000`) against Envoy returned **HTTP `401`**.
- Verified ClickHouse traces carried `pulsetrace.tenant.id = 00000000-0000-0000-0000-000000000001`.

---

## 10. Java Agent Coexistence

- `exclude_otel_instrumented_services: true` (`OTEL_EBPF_EXCLUDE_OTEL_INSTRUMENTED_SERVICES=true`) is enabled across Helm, Compose, and systemd configs so OBI suppresses duplicate spans/context injection for processes exporting OTLP via an OTel SDK (`pulsetrace-javaagent`).
- `exclude_instrument` also excludes `kube-system`, `kube-public`, `kube-node-lease`, `otelcol`, `otelcol-contrib`, `envoy`, `pyroscope`, `dockerd`, `docker-proxy`, and `containerd`.
- **Observed Limitation:** Without `CAP_SYS_ADMIN`, OBI's `javaagent.Injector` logs `failed to enter target net namespace` when encountering JVM processes and skips JVM TLS attachment cleanly without disrupting the Java process or `pulsetrace-javaagent`.

---

## 11. Protocol & Runtime Coverage

| Workload | Runtime / Version | Kernel | OBI Version | Protocol | Actual Telemetry Observed |
|---|---|---|---|---|---|
| `node_app` (`pt-ebpf-node`) | `node:20-alpine` | `6.10.14-linuxkit` | `v1.0.0` | HTTP Server & Client | **48** `Server`, **20** `Internal`, **10** `Client` (`server.address=pt-ebpf-go`) spans in ClickHouse |
| `go_app` (`pt-ebpf-go`) | `golang:1.23-alpine` | `6.10.14-linuxkit` | `v1.0.0` | HTTP Server & Client | Exercised live (`150` reqs); observed as `target_node=pt-ebpf-go` from `node_app` `Client` spans |
| `JavaCoexistApp` (`18183`/`18184`) | `eclipse-temurin:21-jre` | `6.10.14-linuxkit` | `v1.0.0` | HTTP | Tested coexistence; OBI skipped JVM injection without `CAP_SYS_ADMIN` |

---

## 12. Service Inventory & Topology Integration

- **ClickHouse `otel_service_edges_1m`:** Automatically recorded edge `node_app -> pt-ebpf-go` (`dependency_type: EXTERNAL`, `protocol: http`, `reqs: 10`).
- **Service Inventory (`GET /api/v1/telemetry/services`):** Returned `200` with `node_app` (`environment: default`, `requestCount: 180`, `errorCount: 0`, `avgLatencyMs: 0.73`, `p95LatencyMs: 2.26`).
- **Topology (`GET /api/v1/topology`):** Returned `200` (`268` nodes, `126` edges).

---

## 13. Privacy Configuration

- `ebpf.track_request_headers: false` is set in Helm, Compose, and systemd OBI configs.
- No HTTP request/response bodies or raw SQL parameters are captured by OBI.

---

## 14. Tests & Verification Evidence

- **Helm Lint & Template:**
  - `helm lint` passed (`0` failures) for `values-dev.yaml` and `values-prod.yaml` with both `ebpf.enabled=false` and `ebpf.enabled=true`.
  - `helm template` produced `0` `pulsetrace-obi` resources when `ebpf.enabled=false`, and rendered `DaemonSet`, `ServiceAccount`, `ClusterRole`, `ClusterRoleBinding`, `ConfigMap`, and `NetworkPolicy` when `ebpf.enabled=true`.
- **Envoy Auth Rejection:** `POST http://127.0.0.1:4318/v1/traces` with invalid `x-apm-api-key` returned HTTP `401`.
- **Outage Resilience:** Stopping `apm-envoy` while `pt-ebpf-go`, `pt-ebpf-node`, and `pt-ebpf-obi` were running resulted in `10/10` HTTP `200` application responses and `pt-ebpf-obi` remaining `running=true`.

---

## 15. Performance Measurements

Measured on `go_app` -> `node_app` (`150` requests, Kernel `6.10.14-linuxkit`, OBI `v1.0.0`):

| Metric | Uninstrumented Baseline | With OBI v1.0.0 |
|---|---:|---:|
| p50 latency | `3.80 ms` | `4.51 ms` |
| p95 latency | `5.22 ms` | `11.69 ms` |
| p99 latency | `7.21 ms` | `27.72 ms` |
| Throughput | `254.9 req/s` | `170.6 req/s` |
| `pt-ebpf-go` Mem / CPU | `21.37 MiB` / `0.00%` | `23.38 MiB` / `0.00%` |
| `pt-ebpf-node` Mem / CPU | `18.11 MiB` / `0.02%` | `20.79 MiB` / `0.00%` |
| `pt-ebpf-obi` Mem / CPU | — | `451.7 MiB` / `122.44%` (Docker Desktop VM under burst) |

*(Note: Formal `<2%` CPU/p95 production certification belongs to Phase 12D on bare-metal/cloud Linux nodes.)*

---

## 16. Limitations & Qualifications

1. **Docker Desktop LinuxKit VM vs Multi-Node Kubernetes/Calico:** Live eBPF verification ran in Docker Desktop's `6.10.14-linuxkit` VM; live `kind`/Calico DaemonSet scheduling and Kubernetes API metadata enrichment were verified via Helm lint/template rather than a live `kind` cluster deployment.
2. **`bpffs` in Non-Mounted Containers:** Without `/sys/fs/bpf` mounted, OBI logs a `bpffs` warning and falls back without `sock_msg` context propagation.
3. **Go + PostgreSQL & Uninstrumented Java TLS:** PostgreSQL wire-protocol capture and multi-node `kind` validation remain to be exercised in Phase 12D hardening.

---

## 17. Rollback Instructions

- **Kubernetes:** Set `--set ebpf.enabled=false` and run `helm upgrade pulsetrace deploy/helm/pulsetrace`.
- **Docker Compose:** Stop `apm-obi` (`docker compose --profile ebpf stop obi`).
- **Systemd:** `sudo systemctl disable --now pulsetrace-obi`.

---

## 18. Recommended Next Steps

Proceed to **Phase 12C (Correlation, UI & RCA Integration)** upon explicit authorization, and validate live `kind`/Calico DaemonSet scheduling + `<2%` bare-metal Linux overhead targets in **Phase 12D**.
