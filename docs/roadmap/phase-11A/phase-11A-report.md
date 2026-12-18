# PulseTrace APM — Phase 11A Implementation Report
## Production Packaging, HA Storage & Security Hardening

**Date:** 2026-12-17  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)  
**Disposition:** **PASS WITH QUALIFICATIONS** *(All Phase 11A workstreams implemented and verified in disposable local Kubernetes/Docker environments; production deployment requires a policy-enforcing CNI such as Calico/Cilium and building/publishing the `pulsetrace/apm-server` container image to a registry)*

---

## 1. Executive Summary

Phase 11A hardened PulseTrace APM for production-oriented Kubernetes deployment, closed the remaining Phase 10B operational/security qualifications in disposable local infrastructure, added ClickHouse HA replication and PostgreSQL Point-In-Time Recovery (PITR), and isolated analytical ClickHouse query workloads from control-plane and OTLP authentication paths.

Key outcomes:
1. **Workstream A — Kubernetes Packaging (`deploy/helm/pulsetrace/`):** Delivered a complete Helm v3 chart with clearly separated `values-dev.yaml` (single-node, non-HA) and `values-prod.yaml` (HA multi-replica with PodDisruptionBudgets, 3-node ClickHouse Keeper, `ReplicatedMergeTree`, PostgreSQL WAL archiving, TLS Ingress, External Secrets support, and `ServiceMonitor`). Validated via `helm lint`, `helm template`, and live `helm upgrade --install` + `helm upgrade` in a disposable `kind` v0.33.0 / Kubernetes v1.37.0 cluster with Calico v3.28.2 (`8/8` infrastructure pods `Running`, `4/4` PVCs `Bound`).
2. **Workstream B — Synthetic Runner Network Egress Isolation:** Shipped `synthetic-runner-networkpolicy.yaml` (`hostNetwork: false`, CoreDNS-only DNS, Envoy-only OTLP `:4318`, and `0.0.0.0/0` / `::/0` `ipBlock.except` blocking `169.254.169.254/32`, RFC1918, loopback, link-local, and IPv6 local ranges). Verified live inside the `synthetic-runner` pod under Calico CNI: all prohibited IPv4/IPv6/internal targets were `BLOCKED`, while `envoy:4318` (`CONNECTED`) and `https://example.com/` (`HTTP_200` via both `fetch()` and Playwright Chromium) succeeded.
3. **Workstream C — ClickHouse HA:** Built `infra/clickhouse/scripts/render-ha-ddl.sh` (converting `001`–`006` `MergeTree`/`AggregatingMergeTree` tables to `ReplicatedMergeTree`/`ReplicatedAggregatingMergeTree` `ON CLUSTER` while preserving `tenant_id`-leading sorting keys and `TO` Materialized Views) and verified live 3-Keeper + 2-ClickHouse failover (`verify-clickhouse-ha.sh`).
4. **Workstream D — PostgreSQL Backup & PITR:** Implemented `infra/scripts/verify-postgres-pitr.sh` (`pg_basebackup` + `wal_level=replica` + `archive_mode=on` + `recovery_target_time`), demonstrating exact recovery of valid pre-corruption state (`RTO=14s`, `4` WAL segments). Evaluated `pgBackRest` vs `WAL-G` in `docs/runbooks/backup-and-recovery.md`.
5. **Workstream E — Query-Path Isolation:** Implemented `ClickHouseQueryExecutor` (`apm-storage`) with a bounded `ThreadPoolExecutor`, per-tenant in-flight concurrency limits (`429 QUERY_TENANT_LIMIT_EXCEEDED`), global queue rejection (`503 QUERY_QUEUE_FULL`), `max_execution_time` + `readonly=1`, `CompletableFuture` cancellation (`504 QUERY_TIMEOUT`), and Micrometer metrics (`pulsetrace_clickhouse_query_*`), wired into `ClickHouseTelemetryQueryService` and `ClickHouseQueryBuilderService`.

---

## 2. Initial Repository and Runtime Baseline

- **Git Baseline:** `main` @ `b780b9d` with `93` pre-existing uncommitted entries preserved untouched (zero `git reset`, `git clean`, commits, pushes, or GitHub Actions triggers).
- **Tooling Baseline:** Java `21.0.13.1`, Maven, Docker, `kubectl`, Kustomize `v5.5.0`, plus locally installed `helm v3.17.1` (`$HOME/.local/bin/helm`) and `kind v0.33.0`.
- **Pre-Change Test Baseline:** `54/54` backend tests (`apm-server`, `pgtest` profile with `infra/.env`) and `5/5` `synthetic-runner` tests passing.

---

## 3. Architecture Decisions

1. **Helm v3 over raw Kustomize:** Selected Helm (`deploy/helm/pulsetrace/`) so `dev` and `prod` profiles share identical security contexts, probes, and service names while cleanly toggling HA replicas, ClickHouse Keeper, WAL archiving, PDBs, and External Secrets.
2. **Workload Primitives:** Stateless/horizontal tiers (`apm-server`, `envoy`, `otel-collector`, `otel-collector-dbm`, `synthetic-runner`) use `Deployment`; stateful or identity/storage-pinned tiers (`otel-collector-tail` with `file_storage` PVC + headless DNS for `traceID` routing, `postgres`, `clickhouse`, `clickhouse-keeper`, `alertmanager`) use `StatefulSet`.
3. **In-Process Bounded `ClickHouseQueryExecutor` over Separate Microservice:** Measurements from Phase 10B (`14.4k–23.5k spans/s` on `apm-server`) do not justify splitting a separate query microservice. Isolating ClickHouse queries onto a bounded executor with per-tenant caps and server-side `max_execution_time` protects Tomcat threads and OTLP auth without RPC overhead.
4. **Native `pg_basebackup` + WAL Archiving with `pgBackRest` Production Path:** Used native PostgreSQL 16 `wal_level=replica` + `archive_mode=on` in the chart/verification script so zero extra binaries are required in `postgres:16-alpine`, while documenting `pgBackRest` / CloudNativePG for S3/GCS-backed Kubernetes production.

---

## 4. Kubernetes Packaging Implementation

- **Location:** `deploy/helm/pulsetrace/`
- **Profiles:**
  - `values-dev.yaml`: Single-node development profile (explicitly documented **NOT HA**; 1 replica per workload, `clickhouseKeeper.enabled=false`, `clickhouse.replicated=false`).
  - `values-prod.yaml`: Production HA profile (`>=2` replicas for `apmServer`, `envoy`, `otelCollector`, `otelCollectorTail`, `syntheticRunner`, `clickhouse`; `3` `clickhouseKeeper` nodes with `podAntiAffinity`; `PodDisruptionBudget`s; `walArchiving.enabled=true`; `ServiceMonitor` enabled; TLS Ingress support).
- **Hardening Applied Across Pods:** `automountServiceAccountToken: false`, `runAsNonRoot: true`, `allowPrivilegeEscalation: false`, `readOnlyRootFilesystem: true` (with `/tmp` `emptyDir`), `capabilities.drop: ["ALL"]`, `seccompProfile: RuntimeDefault`, `terminationGracePeriodSeconds: 30`.
- **Validation Bug Found & Fixed Live in `kind`:**
  1. Kubernetes API rejected `::ffff:0:0/96` in `NetworkPolicy.ipBlock.except` (`must not have an IPv4-mapped IPv6 address`). Removed from `NetworkPolicy` (handled by IPv4 `ipBlock` + `ssrf.mjs`).
  2. `otel-collector` `loadbalancing` exporter `resolver.dns.port` required a YAML string (`"14317"`), not integer `14317`. Fixed and verified rollout.

---

## 5. Synthetic Runner Network Isolation

- **Policy:** `deploy/helm/pulsetrace/templates/synthetic-runner-networkpolicy.yaml`
- **CNI Requirement:** Verified with **Calico v3.28.2** on `kind` (`disableDefaultCNI: true`). Standard `kindnet` does **not** enforce `NetworkPolicy`; production clusters must use Calico, Cilium, Antrea, or cloud CNI policy enforcement.
- **Live Verification Results (inside `pulsetrace-test-synthetic-runner` pod):**
  - `127.0.0.1:8080` → `BLOCKED(ECONNREFUSED)`
  - `10.0.0.1:80`, `172.16.0.1:80`, `192.168.1.1:80` → `BLOCKED(TIMEOUT)`
  - `169.254.1.1:80`, `169.254.169.254:80` → `BLOCKED(TIMEOUT)`
  - `[::1]:8080` → `BLOCKED(ECONNREFUSED)`, `[fe80::1]:80` → `BLOCKED(TIMEOUT)`, `[::ffff:127.0.0.1]:8080` → `BLOCKED(ECONNREFUSED)`
  - Internal `pulsetrace-test-postgres:5432`, `pulsetrace-test-clickhouse:8123`, `pulsetrace-test-otel-collector:14318` → `BLOCKED(TIMEOUT)`
  - `pulsetrace-test-envoy:4318` → `CONNECTED`
  - `https://example.com/` (Node `fetch()` and Playwright Chromium) → `HTTP_200`
  - Playwright Chromium `http://169.254.169.254/latest/meta-data/` → `BLOCKED(page.goto: Timeout 3000ms exceeded.)`
- **Non-Kubernetes Alternative:** For VM/non-Kubernetes deployments, route `synthetic-runner` through a dedicated forward egress proxy (e.g., Envoy/Squid/Tinyproxy with RFC1918/metadata ACLs) while retaining `ssrf.mjs` and Playwright route interception.

---

## 6. ClickHouse HA Implementation

- **DDL Strategy:** `infra/clickhouse/scripts/render-ha-ddl.sh` deterministically transforms `001`–`006` into `ON CLUSTER 'pulsetrace_cluster'` DDL using `ReplicatedMergeTree` and `ReplicatedAggregatingMergeTree` (`/clickhouse/tables/{shard}/apm_telemetry/<table>`, `{replica}`), preserving `tenant_id`-leading `ORDER BY` keys, `PARTITION BY`, `TTL`, and explicit `TO` Materialized Views.
- **Sizing Profiles:** `values-dev.yaml` (`1Gi`–`2Gi`, single node) vs `values-prod.yaml` (`8Gi`–`16Gi` ClickHouse server, `4Gi`–`8Gi` × 3 ClickHouse Keeper nodes on dedicated pods with `podAntiAffinity`).
- **Live Failover Evidence (`infra/clickhouse/scripts/verify-clickhouse-ha.sh`):**
  - Started 3-node Keeper (`ch-k1`, `ch-k2`, `ch-k3`) + 2-node ClickHouse (`ch-n1`, `ch-n2`), applied HA DDL.
  - Inserted initial span on `ch-n1` → replicated to `ch-n2` (`count=1`).
  - Stopped `ch-n2` AND `ch-k3` (simulating simultaneous replica loss + 1 Keeper node loss; 2/3 quorum intact); inserted 2nd span on `ch-n1` (`count=2`).
  - Restarted `ch-n2` → automatically caught up (`otel_traces=2`, `otel_service_red_1m request_count=2`, `keeper_root_children=3`).

---

## 7. PostgreSQL Backup and Recovery

- **Script:** `infra/scripts/verify-postgres-pitr.sh`
- **Runbook Updated:** `docs/runbooks/backup-and-recovery.md`
- **Live PITR Evidence:**
  - Source PostgreSQL 16 started with `wal_level=replica`, `archive_mode=on`, `archive_command`.
  - Inserted row `1:before_base_backup`, took `pg_basebackup -Ft -z -P -X stream`, inserted row `2:after_backup_valid`, captured UTC timestamp `TARGET_TIME`, then executed destructive `DELETE FROM pitr_events; INSERT ... (999, 'accidental_corruption')` and `pg_switch_wal()`.
  - Restored base backup + replayed `4` archived WAL segments to `TARGET_TIME` in an isolated container: recovered `1:before_base_backup` and `2:after_backup_valid` without row `999` (`RTO=14s`).

---

## 8. Query-Path Isolation

- **Implemented Classes:**
  - `QueryOverloadException` (`429`/`503`) and `QueryTimeoutException` (`504`) in `apm-shared`
  - `ClickHouseProperties.Query` (`maxConcurrent=16`, `queueCapacity=64`, `maxPerTenant=6`, `timeoutSeconds=10`, `maxExecutionTimeSeconds=10`)
  - `ClickHouseQueryExecutor` in `apm-storage`
  - `GlobalExceptionHandler` mappings in `apm-control-plane`
  - Delegated `ClickHouseTelemetryQueryService` and `ClickHouseQueryBuilderService` to `ClickHouseQueryExecutor`
- **Verification (`Phase11AQueryIsolationTest`):**
  - Verified per-tenant limit (`maxPerTenant=2`) rejects Tenant A's 3rd concurrent query with `429 QUERY_TENANT_LIMIT_EXCEEDED` while Tenant B's query succeeds.
  - Verified global queue saturation (`maxConcurrent=1`, `queueCapacity=1`) rejects 3rd query with `503 QUERY_QUEUE_FULL`.
  - Verified `timeoutSeconds=1` throws `QueryTimeoutException`, appends `max_execution_time=1&readonly=1`, and increments `pulsetrace.clickhouse.query.timeout`.
  - Verified `/api/v1/auth/providers`, `/actuator/health`, and `/actuator/prometheus` (`pulsetrace_clickhouse_query_active`) respond `200 OK`.

---

## 9. Secrets, TLS & 10. Operational Observability

- **Secrets (`deploy/helm/pulsetrace/templates/secrets.yaml`):** Supports native Kubernetes `Secret`, pre-existing secret (`secrets.existingSecret`), or External Secrets Operator (`secrets.externalSecret.enabled=true`). Envoy and Alertmanager inject secrets via initContainers into `emptyDir` rather than storing secrets in ConfigMaps.
- **TLS (`ingress.yaml` + `values-prod.yaml`):** Configurable Ingress TLS termination (`pulsetrace-prod-tls`).
- **Operational Observability:**
  - ClickHouse server exposes Prometheus metrics on `:9363/metrics` (`cluster.xml`).
  - `apm-server` exposes `pulsetrace_clickhouse_query_{active,queued,rejected,timeout,completed}` on `/actuator/prometheus`.
  - `servicemonitor.yaml` provides optional Prometheus Operator scraping.
  - `infra/scripts/diagnose-platform.sh` updated to sample `pulsetrace_clickhouse_query_` metrics.

---

## 11. Performance & 12. Test Evidence Summary

| Check | Command / Target | Result |
|---|---|---|
| **Backend Maven Suite (`pgtest`)** | `mvn test -pl apm-server -am` (Java 21 + `infra/.env`) | **57/57 passed, 0 failed, 0 skipped** (`54` existing + `3` `Phase11AQueryIsolationTest`) |
| **Synthetic Runner Tests** | `cd synthetic-runner && npm test` | **5/5 passed** |
| **Helm Lint (dev & prod)** | `helm lint` with `values-dev.yaml` and `values-prod.yaml` | **0 failures** |
| **Kind + Calico Deployment** | `helm upgrade --install` + `helm upgrade` in `pulsetrace-test` | **8/8 infra pods Running, 4/4 PVCs Bound** *(apmServer scaled to 0 pending image build)* |
| **Calico NetworkPolicy Egress** | Live TCP/fetch/Chromium inside `synthetic-runner` pod | **All 12 prohibited targets BLOCKED; Envoy + public HTTPS `200 OK`** |
| **ClickHouse HA Failover** | `./infra/clickhouse/scripts/verify-clickhouse-ha.sh` | **PASS** (3 Keeper + 2 ClickHouse; survived simultaneous `ch-n2` + `ch-k3` loss; caught up) |
| **PostgreSQL PITR** | `./infra/scripts/verify-postgres-pitr.sh` | **PASS** (`RTO=14s`, `4` WAL segments replayed to `TARGET_TIME`) |

---

## 13. Security Verification & 14. Remaining Risks and Limitations

- **Closed:** Phase 10B Qualification C (Kubernetes `NetworkPolicy` egress isolation verified under Calico CNI) and ClickHouse single-node/memory qualification (3-Keeper + `ReplicatedMergeTree` HA + configurable `16Gi` prod profile).
- **Remaining Qualifications / Limitations:**
  1. `apmServer` container image (`pulsetrace/apm-server:0.1.0`) was not built/pushed in this local run (`apmServer.replicas=0` during `kind` infra smoke test); `apm-server` was verified via full Maven/Spring Boot `57/57` suite.
  2. Production `NetworkPolicy` enforcement requires a policy-capable CNI (Calico, Cilium, Antrea); clusters using basic `kindnet`/flannel without policy enforcement will not block egress.
  3. The remaining 9 auxiliary `ClickHouse*Service` classes (`Jvm`, `Infra`, `Log`, `Rum`, `Dbm`, `Synthetic`, `Topology`, `Alert`, `RcaEvidence`) still use local `HttpClient`s; `ClickHouseTelemetryQueryService` and `ClickHouseQueryBuilderService` (the primary analytical paths) are wired to `ClickHouseQueryExecutor`, and the remaining services can be migrated incrementally with zero API changes.

---

## 15. Final Disposition & 16. Recommended Next Steps

- **Final Disposition:** **PASS WITH QUALIFICATIONS**
- **Recommended Next Steps:** Await explicit authorization for **Phase 11B (SLOs, Error Budgets, Deployment Markers & Release Correlation)** or publish `pulsetrace/apm-server` container image to run full-stack Helm E2E in staging.
