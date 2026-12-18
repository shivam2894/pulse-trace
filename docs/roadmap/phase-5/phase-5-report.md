# PulseTrace APM — Phase 5 Implementation Report

**Phase:** Phase 5 — Tail-Based Sampling, Trace-Aware Routing & Multi-Level Telemetry Rollups  
**Disposition:** **PASS**  
**Date:** 2026-12-16  

---

## 1. Executive Summary

Phase 5 has been implemented and verified end-to-end, evolving PulseTrace from a stateless OTLP ingestion gateway into a two-tier, trace-aware telemetry processing pipeline with tenant-leading multi-level ClickHouse rollups:

- **Tier-1 Gateway (`otel-collector`):** Runs `resource/pulsetrace_identity`, `memory_limiter`, `spanmetrics` connector (`AGGREGATION_TEMPORALITY_DELTA`, `15s` flush), and `loadbalancing` exporter (`routing_key: traceID`) targeting two Tier-2 tail-sampling workers.
- **Tier-2 Tail Samplers (`otel-collector-tail-1`, `otel-collector-tail-2`):** Retain `100%` of head-sampled error traces, `100%` of slow traces (`>= 500ms`), and `25%` of ordinary baseline traces (`decision_wait: 5s`, `num_traces: 10000`).
- **Multi-Level ClickHouse Rollups (`002_phase5_rollups.sql`):** `otel_service_red_1m` -> `10m` -> `1h` (`quantileState`/`quantileMergeState` for true mergeable P95) and `otel_error_counts_1m` -> `1h`, all leading `ORDER BY` with `tenant_id`.
- **Sampling & RED Semantics (`F-02`):** `SamplingMetadataDto` exposes `metricPopulation` (`PRE_TAIL_SAMPLED` vs `TAIL_SAMPLED_ROLLUP`), `metricSource`, `traceRetentionPolicy`, `headSampledPossible: true`, `inverseMultiplierApplied: false`, and `resolutionUsed` (`1m`/`10m`/`1h`).

---

## 2. Initial Repository and Architecture Assessment

- Verified `otel/opentelemetry-collector-contrib:0.167.0` includes `spanmetricsconnector`, `loadbalancingexporter`, `tail_sampling`, `clickhouseexporter`, and `file_storage`.
- Preserved Java 21 / Spring Boot 4.2.0, Envoy `ext_authz`, PostgreSQL control plane, React 18 + Ant Design 5 + `uPlot` + ReactBits UI, and deferred Kafka.

---

## 3. Phase 5 Scope and Implementation Summary

- **Collector Pipeline:** `infra/otel-collector/otel-collector.yaml` (Tier-1 gateway) and `infra/otel-collector/otel-collector-tail.yaml` (Tier-2 tail-sampling workers) + `infra/docker-compose.yml` (`apm-otel-collector-tail-1`, `apm-otel-collector-tail-2`, dedicated `file_storage` volumes).
- **ClickHouse Rollups:** `infra/clickhouse/migrations/002_phase5_rollups.sql`.
- **Backend Query Layer:** Updated `TelemetryDtos.java` and `ClickHouseTelemetryQueryService.java` (resolution selection, `otel_service_red_{1m,10m,1h}`, `otel_metrics_sum` pre-tail counts, `otel_error_counts_{1m,1h}`, and `Phase5RollupsAndSamplingTest.java`).
- **Frontend:** Updated `client.ts`, `ServicesPage.tsx` (sampling population badge + tooltip), and `ErrorsPage.tsx` (rollup error counts + `rawScanCapped` notice).

---

## 4. Final Architecture and Data-Flow Explanation

`Java Agent (Tier-1 Head Sampling) -> Envoy (:4317/:4318, ext_authz + Lua header strip) -> Tier-1 OTel Collector Gateway (resource/pulsetrace_identity -> memory_limiter -> [spanmetrics (DELTA) -> ClickHouse otel_metrics_*] + [loadbalancing (traceID) -> Tier-2 Tail Samplers]) -> Tier-2 Tail Samplers (memory_limiter -> tail_sampling -> batch -> file_storage -> ClickHouse otel_traces) -> ClickHouse MVs (1m -> 10m -> 1h rollups)`

---

## 5. Sampling Design and Semantics

- **Tier-1 (Agent):** `PulseTraceDynamicSampler` (`ParentBased` + `TraceIdRatioBased`, ETag-polled; dev default `1.0`, prod configurable e.g. `0.25`).
- **Tier-2 (Collector):** Evaluates complete traces arriving from Tier-1. Because `spanmetrics` runs in Tier-1 before tail-sampling drops, it captures 100% of head-sampled traffic; **no inverse sampling multiplier is ever applied** (`inverseMultiplierApplied: false`).

---

## 6. Trace-Aware Routing Design

- `loadbalancing` exporter uses `routing_key: traceID` with `resolver.static.hostnames: [otel-collector-tail-1:14317, otel-collector-tail-2:14317]`.
- Adding or removing tail-sampling replicas changes the consistent-hash ring during scaling events, which can temporarily split in-flight traces across old/new replicas; static 2-replica Compose topology eliminates churn locally.

---

## 7. Tail-Sampling Policy Configuration

Configured in `infra/otel-collector/otel-collector-tail.yaml`:
- `decision_wait: 5s`, `num_traces: 10000`, `expected_new_traces_per_sec: 500`
- Policies: `errors-policy` (`status_code: [ERROR]`), `slow-traces-policy` (`latency >= 500ms`), `baseline-probabilistic` (`25%`).

---

## 8. ClickHouse Rollup Schema and Sorting Keys

Verified in `system.tables` (`apm_telemetry`):
- `otel_service_red_1m`: `ORDER BY (tenant_id, service_name, environment, bucket_1m)` (`TTL 30d`)
- `otel_service_red_10m`: `ORDER BY (tenant_id, service_name, environment, bucket_10m)` (`TTL 90d`)
- `otel_service_red_1h`: `ORDER BY (tenant_id, service_name, environment, bucket_1h)` (`TTL 365d`)
- `otel_error_counts_1m`: `ORDER BY (tenant_id, service_name, environment, exception_type, bucket_1m)` (`TTL 30d`)
- `otel_error_counts_1h`: `ORDER BY (tenant_id, service_name, environment, exception_type, bucket_1h)` (`TTL 365d`)

Percentiles use `quantileState(0.95)(Duration)` merged via `quantileMergeState(0.95)` / `quantileMerge(0.95)` — never averaged percentiles.

---

## 9. Tenant-Isolation Verification

- All rollup queries lead with `tenant_id = {tenantId:String}` derived from `AuditService.DEFAULT_TENANT_ID`.
- Verified by `Phase5RollupsAndSamplingTest.multiLevelRollupsEnforceTenantIsolationAndSamplingSemantics`: equivalent spans for a second random tenant were excluded across `1m`, `10m`, `1h`, and `otel_error_counts_1m` queries.

---

## 10. RED Metrics Accuracy and Limitations

- When `samplingRate == 1.0`, `PRE_TAIL_SAMPLED` (`otel_metrics_sum` `pulsetrace.spanmetrics.calls` with `AGGREGATION_TEMPORALITY_DELTA`) reflects 100% of requests reaching the gateway (e.g., `100` requests counted vs `26` tail-sampled traces retained).
- When `samplingRate < 1.0`, `spanmetrics` reflects the head-sampled population only; `headSampledPossible: true` and `inverseMultiplierApplied: false` are surfaced in both API and UI.

---

## 11. Collector Memory and Capacity Assessment

- All three Collector containers (`apm-otel-collector`, `apm-otel-collector-tail-1`, `apm-otel-collector-tail-2`) run within `mem_limit: 512m` (`memory_limiter` `limit_mib: 384`, `spike_limit_mib: 96`).
- Under a `2,052.9 spans/sec` burst (`203` spans / `202` traces in `0.099s`), memory increased modestly and stayed well below `512 MiB`:
  - `apm-otel-collector`: `45.08 MiB` -> `51.52 MiB` (`10.06%`)
  - `apm-otel-collector-tail-1`: `47.30 MiB` -> `50.36 MiB` (`9.84%`)
  - `apm-otel-collector-tail-2`: `51.77 MiB` -> `52.15 MiB` (`10.19%`)

---

## 12. Error Aggregation Improvements

- `searchErrorGroups` supplements the bounded `500`-span raw stacktrace scan with unbounded `otel_error_counts_1m` / `otel_error_counts_1h` rollup counts (`rollupErrorCount`, `totalRollupErrors`) and sets `rawScanCapped: true` when raw spans hit `500`, surfaced in `ErrorsPage.tsx`.

---

## 13. Backend, Agent, Collector, Frontend and E2E Test Results

- **Collector Validation:** `otelcol-contrib validate` exited `0` for both gateway and tail configs.
- **Backend (`cd backend && mvn test package`):** **20/20 tests passed** (0 failures, 0 errors, 0 skipped), including `Phase5RollupsAndSamplingTest`.
- **Frontend (`cd frontend && npm test && npm run build`):** **4 test files, 10/10 tests passed**; `tsc -b && vite build` succeeded with 0 errors.
- **E2E Pipeline:** Verified 100% error retention (`errors-policy`), 100% 2-span slow trace retention via `traceID` affinity (`slow-traces-policy`), ~25% baseline retention (`26/100` on `p5-delta-ccfbe8`, `50/202` on `p5-load-53e3b3`), and `PRE_TAIL_SAMPLED` count = `100` on `p5-delta-ccfbe8`.

---

## 14. Load-Test Methodology and Measured Results

- **Workload:** 200 fast healthy traces (`20ms`) + 1 error trace + 1 slow 2-span trace (`700ms`) sent in 20-span HTTP/OTLP batches via Envoy (`:4318`) with `X-APM-API-Key`, followed by a second 100-trace `DELTA` `spanmetrics` verification.
- **Throughput:** `2,052.9 spans/sec` (`203` spans in `0.099s`); `0` dropped spans.
- **Query Latency:** `GET /api/v1/telemetry/services` responded in `128.1ms`.

---

## 15. Operational and Deployment Configuration Changes

- Added `infra/otel-collector/otel-collector-tail.yaml`, updated `infra/otel-collector/otel-collector.yaml`, added `otel-collector-tail-1` & `otel-collector-tail-2` + volumes to `infra/docker-compose.yml`, and added `infra/clickhouse/migrations/002_phase5_rollups.sql`.

---

## 16. Known Limitations and Deferred Work

- Static hostnames in `loadbalancing` (`otel-collector-tail-1`, `otel-collector-tail-2`) require DNS resolver (`dns:`) if dynamically scaling replicas in Kubernetes.
- Individual error-group *fingerprints* still group from the latest `500` raw error spans while *totals* come from `otel_error_counts_{1m,1h}`.

---

## 17. Architecture Decisions and Trade-Offs

- Used `AGGREGATION_TEMPORALITY_DELTA` on `spanmetrics` so ClickHouse `sum(Value)` accurately sums pre-tail counts across flush intervals without cumulative double-counting.
- Used cascading ClickHouse Materialized Views (`1m -> 10m -> 1h`) with `quantileMergeState` for mathematically valid quantile merging.

---

## 18. Final Disposition

**PASS** — All Phase 5 requirements (trace-aware routing, tail sampling, multi-level tenant-leading ClickHouse rollups, pre-tail RED semantics, error rollups, memory/load validation, and tests) are implemented and verified.
