# PulseTrace APM — Consolidated Engineering Audit (Phases 0–4) & Phase 5 Readiness Assessment

**Project:** PulseTrace APM (`/Users/shivam/Desktop/APM_Tool`)  
**Audit Scope:** Phases 0–4 + Complete Frontend UI/UX Redesign & Design System Modernization  
**Date:** 2026-12-16  
**Final Disposition:** **READY WITH QUALIFICATIONS**  

---

## 1. Executive Summary

PulseTrace APM has progressed cleanly from Phase 0 through Phase 4 and a full UI/UX design-system overhaul. All three automated suites pass in the current working tree (`backend`: 19/19 tests; `agent`: 6/6 tests; `frontend`: 10/10 tests + clean `tsc -b && vite build`), and live Dockerized infrastructure (`apm-postgres`, `apm-clickhouse`, `apm-otel-collector`, `apm-envoy`) is operational.

No **Critical** security, tenant-isolation, or data-integrity blockers were found. Two **High**-priority architectural items (`F-01` ClickHouse `tenant_id` key placement in future rollups; `F-02` Phase 5 `spanmetrics` vs head-sampling interaction) and six **Medium/Low/Observation** items are documented below as Phase 5 prerequisites and hardening recommendations.

---

## 2. Audit Scope and Methodology

- **Read-Only Audit:** Zero modifications were made to application source code, frontend components/styles, backend configuration, Docker Compose/infra, database schemas, or `unified-feature-inventory.md`.
- **Verification Method:** Direct inspection of source files, Maven/npm manifests, ClickHouse live DDL (`SHOW CREATE TABLE otel_traces`), Envoy & OTel Collector configurations, and fresh execution of `backend`, `agent`, and `frontend` test suites.

---

## 3. Documentation Review

Reviewed all authoritative documents:
- `docs/architecture-evolution-policy.md`, `docs/roadmap/phase-0/phase-0-report.md`, `docs/roadmap/phase-1/phase-1-report.md`, `docs/roadmap/phase-2/phase-2-report.md`, `docs/roadmap/phase-3/phase-3-report.md`, `docs/roadmap/phase-4/phase-4-report.md`, `docs/roadmap/ui-redesign/ui-redesign-report.md`, `docs/guides/application-only-appcds.md`, and `docs/roadmap/unified-feature-inventory.md`.
- **Consistency Check:** Authoritative decisions (OTLP ingestion, Envoy `ext_authz` + stock Collector Contrib, ClickHouse + PostgreSQL split, deferred agent AppCDS, Phase 3 vs Phase 5 boundaries) are consistently reflected in the codebase. One legacy artifact discrepancy (`001_init_telemetry.sql` vs `clickhouseexporter`'s `otel_traces`) is logged as `F-06`.

---

## 4. Architecture Assessment

- **Backend Module Graph (`backend/pom.xml`):** Clean acyclic dependency flow: `apm-shared` -> `apm-storage` -> `apm-control-plane` / `apm-telemetry-ingestion` -> `apm-server`.
- **Logical vs Deployment Separation:** Control-plane JPA/PostgreSQL traffic (`server.tomcat.threads.max: 64`) is isolated from ClickHouse analytical queries (`ClickHouseTelemetryQueryService` dedicated 8-thread `apm-ch-query` `HttpClient`) and from the OTLP ingestion path (now running out-of-process in `apm-envoy` + `apm-otel-collector`).
- **Agent Separation:** `agent/` is properly isolated as an independent Maven build (`pulsetrace-agent-parent`), avoiding Java 21 / Spring Boot 4 coupling.

---

## 5. Backend Assessment

- **Control Plane (`apm-control-plane`):** Spring Boot 4.2.0 / Java 21 with Flyway (`V1` + `V2`), JPA repositories, `Bucket4jRateLimitFilter`, `AuditService`, and `GlobalExceptionHandler` (`ApiErrorResponse`).
- **Telemetry Query APIs (`TelemetryQueryController.java`, `ClickHouseTelemetryQueryService.java`):** All endpoints (`/services`, `/services/timeseries`, `/traces`, `/traces/{traceId}`, `/errors`, `/errors/{fingerprint}`) enforce server-side `AuditService.DEFAULT_TENANT_ID`, clamp time windows to `MAX_RANGE = 7 days`, and bound pagination (`limit <= 100`).
- **`apm-telemetry-ingestion`:** Currently holds `IngestionIsolationConfig.java` (`telemetryIngestionExecutor`). Since OTLP ingestion is handled by Envoy + OTel Collector Contrib, this module is minimal and harmless (`F-06`).

---

## 6. Java Agent Assessment

- **Packaging (`agent/pulsetrace-javaagent/pom.xml` + `package_agent.py`):** Embeds `pulsetrace-otel-extension.jar` into upstream `opentelemetry-javaagent.jar` cleanly.
- **Instrumentation & Config:** `PulseTraceAutoConfigurationCustomizerProvider` sets bounded BSP defaults (`max.queue.size=2048`, `max.export.batch.size=512`, `export.timeout=10000`), `balanced` instrumentation allowlist by default, `PulseTraceDynamicSampler` (parent-based + `TraceIdRatioBased` with cached delegate), `PulseTraceSpanExporter` (BT normalization + `pulsetrace.slow`), and `TomcatThreadPoolMetrics` JMX gauges.

---

## 7. Security Assessment

- **Control Plane:** Spring Security filter chains (`SecurityConfig.java`) separate admin session + CSRF (`CookieCsrfTokenRepository`) from agent `X-APM-API-Key` auth and internal Envoy `ext_authz` (`/api/v1/internal/auth/otlp/**`). Ephemeral `SecureRandom` admin password is generated if `APM_ADMIN_PASSWORD` is unset. Raw API keys are never persisted (SHA-256 hex only in `api_keys.key_hash`).
- **Caffeine Auth Cache (`ApiKeyService.java:136-142`):** 30-second TTL, max 10,000 entries, immediate invalidation on `revoke()`.
- **Envoy (`infra/envoy/envoy.yaml`):** Lua filter strips client-supplied `x-pulsetrace-tenant-id`, `x-pulsetrace-application-id`, `x-pulsetrace-environment-id` **before** `ext_authz`; `failure_mode_allow: false` fails closed; `x-apm-api-key` is removed before upstream forwarding to `otel-collector`.
- **Internal Endpoint Exposure (`F-05`):** `/api/v1/internal/auth/otlp/**` is permitted without caller auth on `:8080` for local Envoy `host.docker.internal` access; production deployments must restrict this path to internal networks/mTLS.

---

## 8. Tenant Isolation Assessment

- All ClickHouse queries in `ClickHouseTelemetryQueryService.java` parameterize `{tenantId:String}` from `AuditService.DEFAULT_TENANT_ID` (`TelemetryQueryController.java`), never from client query parameters.
- Verified by `Phase4ErrorsAndComparisonIntegrationTest`, which inserts an error span for a second random `tenantId` and confirms `/api/v1/telemetry/errors` excludes it.

---

## 9. ClickHouse and Telemetry Storage Assessment

- **Live Schema (`apm_telemetry.otel_traces`):** Managed by `clickhouseexporter` (`create_schema: true`): `MergeTree`, `PARTITION BY toDate(Timestamp)`, `ORDER BY (ServiceName, SpanName, toDateTime(Timestamp), Timestamp)`, 7-day TTL, bloom-filter indexes on `TraceId` and `ResourceAttributes` keys/values.
- **Queries:**
  - `listServices` + `compareDayBefore`: Exact 24h-prior window with identical filters and safe zero-division guards (`buildServiceComparison`).
  - `getServiceTimeSeries`: 24 uniform buckets (`min 5s`), shifted `+24h` for Day-before overlay.
  - `searchErrorGroups` / `getErrorGroupDetail`: Parameterized query capped at `LIMIT 500` error spans (`F-04`).
  - `getTraceDetail`: Direct `TraceId` query (`LIMIT 2000`, `F-08`).

---

## 10. Collector Reliability Assessment

- **Config (`infra/otel-collector/otel-collector.yaml`):** Stock `otel/opentelemetry-collector-contrib:0.167.0` with `otlp(include_metadata: true)`, `resource/pulsetrace_identity` (before `memory_limiter` and `batch`), `file_storage` (`bbolt` on `apm_otel_queue_data` volume, `max_size: 536870912` storage-extension size limit — not a hard filesystem/Docker quota), `sending_queue.queue_size: 1000`, `block_on_overflow: false`, `retry_on_failure.max_elapsed_time: 120s`, and `health_check :13133`.
- **Cold-Start (`F-03`):** `create_schema: true` fails `Start()` if ClickHouse is unreachable at boot; mitigated in Compose by `depends_on: clickhouse: condition: service_healthy`. Post-boot ClickHouse outages recover via `file_storage` within the retry window.

---

## 11. Frontend Architecture Assessment

- React 18 + TypeScript + Ant Design 5 + `@tanstack/react-query` + `uPlot` + `motion` + `react-router-dom`.
- Typed `apiClient` (`frontend/src/api/client.ts`) handles `X-XSRF-TOKEN` CSRF headers and `credentials: 'include'`.
- Route structure cleanly separates Observability (`/services`, `/traces`, `/errors`, `/jvm`) and Control Plane (`/applications`, `/applications/:applicationId`), ready for Phase 5 rollup-backed metrics without structural rewrites.

---

## 12. UI/UX and Design-System Assessment

- Cohesive Dark (`#0b0e14` / `#121722`) and Light (`#f5f7fb` / `#ffffff`) design tokens in `tokens.css`, `Inter` + `JetBrains Mono` typography, tabular numerals, and no-flash `localStorage` initialization in `index.html`.
- Purposeful ReactBits integration (`SpotlightCard`, `ShinyText`, `CountUp`, `DotGrid`) and `emil-design-eng` motion curves (`140–200ms`, `scale(0.97)` press feedback, `MotionConfig reducedMotion="user"`).
- All data tables include `scroll={{ x: 'max-content' }}` and `minWidth: 0` container guards (verified `scrollWidth === 390` at `390×844`).

---

## 13. Accessibility Assessment

- Semantic landmarks, `:focus-visible` `2px` focus rings, `aria-label` controls on theme switcher/sidebar/sparklines, `prefers-reduced-motion` compliance, and verified contrast across Dark and Light modes.

---

## 14. Docker and Operational Assessment

- `infra/docker-compose.yml` binds all host ports to `127.0.0.1` (`5433`, `8123`, `9000`, `4317`, `4318`, `9901`), uses externalized `.env` defaults, scopes named volumes (`apm_pg_data`, `apm_ch_data`, `apm_otel_queue_data`), enforces `mem_limit: 512m` on `otel-collector`, and orders startup via `service_healthy` on `postgres` and `clickhouse`.

---

## 15. Testing and Verification Results

All automated suites were executed fresh during this audit:
- **Backend (`cd backend && mvn test`):** `BUILD SUCCESS` — **19/19 tests passed** (0 failures, 0 errors, 0 skipped) in `20.352s`.
- **Java Agent (`cd agent && mvn test`):** `BUILD SUCCESS` — **6/6 tests passed** (0 failures, 0 errors, 0 skipped) in `2.761s`.
- **Frontend (`cd frontend && npm test && npm run build`):** **4 test files, 10/10 tests passed** in `14.89s`; `tsc -b && vite build` succeeded in `6.36s`.

---

## 16. Performance and Scalability Assessment

- **Current Baseline:** Local ClickHouse queries respond in `22–98ms`; backend/agent memory footprints are bounded (`512m` Collector limit, `2048`-span agent BSP queue, 8-thread `apm-ch-query` pool).
- **Scale Bottlenecks:** `ResourceAttributes['pulsetrace.tenant.id']` not being in `otel_traces`'s `ORDER BY` key (`F-01`), `LIMIT 500` in-Java error grouping (`F-04`), and `1.42 MB` unsplit frontend JS bundle (`F-07`).

---

## 17. Technical Debt Register

| ID | Severity | Affected Module / File | Evidence | Impact | Recommended Action | Blocks Phase 5? | Target |
|---|---|---|---|---|---|---|---|
| **F-01** | **High** | `ClickHouseTelemetryQueryService.java`, `otel_traces` DDL | `ORDER BY (ServiceName, SpanName, toDateTime(Timestamp), Timestamp)` omits `tenant_id` | Multi-tenant queries rely on `bloom_filter` rather than primary key pruning at scale | Include `tenant_id` as leading `ORDER BY` key in Phase 5 `1m/10m/1h` rollup tables | **Prerequisite** | Phase 5 |
| **F-02** | **High** | `DynamicAgentConfig.java:12-13`, `AgentService.java:172` | Default `samplingRate` is `1.0`; Phase 5 plans `0.25` prod head sampling + `spanmetrics` | `spanmetrics` before `tail_sampling` only sees head-sampled spans when `samplingRate < 1.0` | Document/label pre-tail vs full-traffic RED metrics in Phase 5 UI & APIs | **Prerequisite** | Phase 5 |
| **F-03** | **Medium** | `infra/otel-collector/otel-collector.yaml:52` | `create_schema: true` fails Collector `Start()` if ClickHouse is unreachable | Collector cannot cold-boot before ClickHouse is healthy | Keep `depends_on: service_healthy`; add restart policy in prod orchestrator | No | Phase 5+ |
| **F-04** | **Medium** | `ClickHouseTelemetryQueryService.java:564-576` | `loadErrorGroups` uses `LIMIT 500` and aggregates in Java | High-volume error spikes (>500 error spans) can undercount occurrences | Move error aggregation to ClickHouse `GROUP BY` / rollups & surface cap indicator | No | Phase 5 |
| **F-05** | **Medium** | `SecurityConfig.java`, `InternalOtlpAuthController.java` | `/api/v1/internal/auth/otlp/**` is `permitAll` on `:8080` | Relies on network boundary in prod so external callers cannot probe API keys | Restrict `/api/v1/internal/**` to internal network / mTLS in production | No | Phase 10 |
| **F-06** | **Low** | `infra/clickhouse/migrations/001_init_telemetry.sql`, `apm-telemetry-ingestion` | Legacy `spans/metrics/logs` DDL unused; `IngestionIsolationConfig` unused by Envoy/Collector | Minor confusion for new contributors | Archive/mark `001_init_telemetry.sql` as superseded in Phase 5 rollup migration | No | Phase 5 |
| **F-07** | **Low** | `ApplicationDetailPage.tsx:19`, `frontend/vite.config.ts` | `useForm` modal warning; `1,422.68 kB` single JS chunk | Benign dev warning; slower initial cold bundle download | Connect `keyForm` lazily when modal opens; add `React.lazy` route splitting | No | Phase 5+ |
| **F-08** | **Observation** | `ClickHouseTelemetryQueryService.java:320-340` | `getTraceDetail` queries `otel_traces` directly by `TraceId` | Scans bloom filter across partitions instead of narrowing `Timestamp` via `otel_traces_trace_id_ts` | Optionally pre-lookup `(min, max)` timestamp in `otel_traces_trace_id_ts` | No | Phase 5+ |

---

## 18. Architecture Evolution Recommendations

- Retain the current polyglot deployment split: **Envoy** (edge auth), **OTel Collector Contrib (Go)** (stateless ingestion -> Phase 5 two-tier pipeline), **ClickHouse** (telemetry OLAP + Phase 5 rollups), **PostgreSQL** (control plane), and **Spring Boot 4 / Java 21** (Control Plane + isolated ClickHouse Query API). Do **not** introduce Kafka until sustained ingestion > 50k spans/sec or multi-AZ durable buffering triggers are met.

---

## 19. Phase 5 Readiness Assessment

Phase 5 (two-tier sampling, trace-ID-affine `loadbalancing` exporter, `tail_sampling`, `spanmetrics`, and ClickHouse `1m/10m/1h` rollups) is **architecturally unblocked**:
- **Ready:** `pulsetrace.{tenant,application,environment}.id` resource identity is reliably promoted by Envoy + `resource/pulsetrace_identity`; W3C `TraceId` is preserved end-to-end; `PulseTraceDynamicSampler` supports runtime rate updates via ETag.
- **Phase 5 Acceptance Prerequisites:** (1) Lead rollup `ORDER BY` keys with `tenant_id` (`F-01`); (2) place `spanmetrics` before `tail_sampling` drops and distinguish pre-tail vs full-traffic RED metrics (`F-02`); (3) validate Collector `decision_wait` / `num_traces` memory under the `512m` (or tuned Phase 5) container budget.

---

## 20. Blocking and Nonblocking Findings

- **Blocking (Critical):** None (`0`).
- **Phase 5 Design Prerequisites (High):** `F-01`, `F-02`.
- **Nonblocking (Medium / Low / Observation):** `F-03` through `F-08`.

---

## 21. Final Disposition

**READY WITH QUALIFICATIONS** — PulseTrace APM is technically sound, secure, tenant-isolated, test-verified, and ready to begin **Phase 5**, provided `F-01` and `F-02` are incorporated into the Phase 5 rollup and two-tier sampling implementation.
