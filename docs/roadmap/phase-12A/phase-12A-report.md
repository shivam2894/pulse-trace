# PulseTrace APM — Phase 12A Implementation Report
## Continuous Profiling Foundation (Grafana Pyroscope Integration)

**Phase:** 12A — Continuous Profiling Foundation  
**Disposition:** **PASS**  
**Branch:** `main`  
**Base HEAD:** `b780b9d` *(all changes left uncommitted per project policy)*  

---

## 1. Executive Summary

Phase 12A delivers the Continuous Profiling Foundation for PulseTrace APM using **Grafana Pyroscope (`2.1.2`)** as an independent profiling backend, keeping PostgreSQL dedicated to control-plane metadata and ClickHouse dedicated to traces, metrics, and logs.

Key outcomes:
- **Independent Pyroscope Deployment:** Optional `profiling` profile in `infra/docker-compose.yml` and gated (`profiling.enabled: false` default) ClusterIP-only StatefulSet/Service/ConfigMap templates in `deploy/helm/pulsetrace/`.
- **Tenant-Isolated Backend Query & Ingestion Proxy:** `ProfilingQueryAdapter`, `ProfilingController`, and `ProfilingIngestController` in `apm-server` enforce `TenantContext.requireTenantId()`, unconditionally inject `X-Scope-OrgID`, enforce `TELEMETRY_READ` RBAC on reads and `X-APM-API-Key` (`ROLE_AGENT`) on ingestion, and isolate Pyroscope latency/failures with bounded concurrency, timeouts, and response caps.
- **Opt-In Java Agent Continuous Profiling:** Integrated `io.pyroscope:agent:2.10.0` (`async-profiler` / JFR) and `io.pyroscope:otel:2.2.0` (`PyroscopeOtelSpanProcessor`) into `pulsetrace-javaagent.jar`, disabled by default (`pulsetrace.profiling.enabled=false`) and fail-safe on backend outages or invalid configuration.
- **Verified Live End-to-End:** Confirmed real Java JFR CPU and allocation profiles flow from `ProfilingSampleApp` + `pulsetrace-javaagent.jar` -> `POST /api/v1/agents/profiling/ingest` -> `apm-pyroscope:4040` -> `GET /api/v1/profiling/{labels,profile-types,flamegraph}`, returning 836 stack symbols (`total: 3050000000` CPU ns) and surviving Pyroscope outages with zero host-app request errors.

---

## 2. Architecture & Component Boundaries

```text
Java App + pulsetrace-javaagent.jar
  (io.pyroscope:agent:2.10.0 + io.pyroscope:otel:2.2.0, opt-in)
       │
       │  POST /api/v1/agents/profiling/ingest (X-APM-API-Key, multipart JFR)
       ▼
apm-server (SecurityConfig agentSecurityFilterChain + Bucket4jRateLimitFilter)
  └── ProfilingIngestController
       │  Unconditionally sets X-Scope-OrgID = ApiKeyPrincipal.tenantId()
       ▼
Grafana Pyroscope 2.1.2 (ClusterIP :4040, -auth.multitenancy-enabled=true)
       ▲
       │  POST /querier.v1.QuerierService/* (X-Scope-OrgID = TenantContext.requireTenantId())
apm-server
  └── ProfilingController (@PreAuthorize("@authz.hasPermission('TELEMETRY_READ')"))
        └── ProfilingQueryAdapter (Semaphore, timeouts, allowlist, bounded reads)
```

---

## 3. Infrastructure & Packaging (Workstreams A & D)

| File | Purpose |
|---|---|
| `infra/pyroscope/pyroscope.yaml` | Pyroscope HTTP `:4040`, filesystem storage backend (`/var/lib/pyroscope`) |
| `infra/docker-compose.yml` | Added `pyroscope` (`grafana/pyroscope:2.1.2`) under `profiles: ["profiling"]`, `-auth.multitenancy-enabled=true`, `-compactor.blocks-retention-period=168h`, `127.0.0.1:4040:4040`, `mem_limit: 1g`, `apm_pyroscope_data` volume |
| `deploy/helm/pulsetrace/values.yaml` | Added `profiling.*` (`enabled: false`, `retention: "168h"`, `persistence.size: 10Gi`) |
| `deploy/helm/pulsetrace/values-dev.yaml` | Set `profiling.enabled: false`, `retention: "168h"`, `persistence.size: 5Gi` |
| `deploy/helm/pulsetrace/values-prod.yaml` | Set `profiling.enabled: false`, `retention: "336h"`, `persistence.size: 50Gi` |
| `deploy/helm/pulsetrace/templates/pyroscope-configmap.yaml` | ConfigMap gated by `.Values.profiling.enabled` |
| `deploy/helm/pulsetrace/templates/pyroscope-service.yaml` | ClusterIP-only Service on `:4040` (no public Ingress) |
| `deploy/helm/pulsetrace/templates/pyroscope-statefulset.yaml` | Non-root (`10001`), read-only rootfs, dropped capabilities, `/ready` probes, PVC |
| `deploy/helm/pulsetrace/templates/apm-server-deployment.yaml` | Injects `APM_PROFILING_ENABLED` and `PYROSCOPE_BASE_URL` |

**Helm Verification:** `helm lint` passed (`0` failures) across `values-dev.yaml` and `values-prod.yaml` with `profiling.enabled=false` and `profiling.enabled=true`. `helm template` rendered Pyroscope resources when enabled.

---

## 4. Backend Query & Ingestion Proxy (Workstreams B & E)

| File | Responsibility |
|---|---|
| `backend/apm-server/src/main/java/com/apm/platform/profiling/ProfilingProperties.java` | `@ConfigurationProperties(prefix = "apm.profiling")` (`enabled=false`, `baseUrl=http://localhost:4040`, `connectTimeoutMs=2000`, `requestTimeoutMs=5000`, `maxConcurrentQueries=8`, `maxResponseBytes=4MiB`, `maxIngestBytes=10MiB`) |
| `backend/apm-server/src/main/java/com/apm/platform/profiling/ProfilingQueryAdapter.java` | Enforces `TenantContext.requireTenantId()`, injects `X-Scope-OrgID`, validates profile-type allowlist, clamps ranges (`<= 7d`), validates label values (`^[a-zA-Z0-9_.:/@\\-]+$`), enforces `Semaphore` concurrency + response size cap, maps timeouts to `504` (`QueryTimeoutException`) and outages/overload to `503` (`QueryOverloadException`) |
| `backend/apm-server/src/main/java/com/apm/platform/profiling/ProfilingController.java` | Exposes `GET /api/v1/profiling/{labels,profile-types,flamegraph,diff}` guarded by `@PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")` |
| `backend/apm-server/src/main/java/com/apm/platform/profiling/ProfilingIngestController.java` | Exposes `POST /api/v1/agents/profiling/ingest` under `/api/v1/agents/**` (`ApiKeyAuthenticationFilter` + `Bucket4jRateLimitFilter`), re-encodes Spring `MultipartHttpServletRequest` / raw payload, and overrides `X-Scope-OrgID` from `ApiKeyPrincipal.tenantId()` |
| `backend/apm-server/src/main/resources/application.yml` | Added `apm.profiling.*` configuration properties |

---

## 5. Java Agent Continuous Profiling Integration (Workstream C)

| File | Responsibility |
|---|---|
| `agent/pulsetrace-otel-extension/pom.xml` | Added `io.pyroscope:agent:2.10.0` and `io.pyroscope:otel:2.2.0` (excluding duplicate `io.opentelemetry.*` artifacts) |
| `agent/pulsetrace-otel-extension/src/main/java/com/pulsetrace/agent/config/PulseTraceProfilingConfig.java` | Precedence `pulsetrace.profiling.* > PULSETRACE_PROFILING_* > defaults` (`enabled=false` default, endpoint defaults to `<controlPlaneUrl>/api/v1/agents/profiling`, CPU/alloc/lock/interval/uploadInterval/span correlation) |
| `agent/pulsetrace-otel-extension/src/main/java/com/pulsetrace/agent/profiling/PulseTraceProfilingManager.java` | Non-blocking daemon initialization with URI validation, `X-APM-API-Key` header, `Format.JFR`, bounded queue (`8`), and `try/catch (Throwable)` outage isolation |
| `agent/pulsetrace-otel-extension/src/main/java/com/pulsetrace/agent/extension/PulseTraceAutoConfigurationCustomizerProvider.java` | Conditionally registers `PyroscopeOtelSpanProcessor` only when `profilingConfig.enabled()` is `true` |
| `agent/pulsetrace-otel-extension/src/main/java/com/pulsetrace/agent/extension/PulseTraceAgentListener.java` | Calls `PulseTraceProfilingManager.startIfEnabled(...)` |

Packaged artifact: `agent/pulsetrace-javaagent/target/pulsetrace-javaagent.jar` (`31,263,171` bytes).

---

## 6. Verification & Performance Baseline (Workstreams F & G)

### Automated Test Results
- **Backend (`mvn test -pl apm-server -am`):** **68/68 tests passing** (`Tests run: 68, Failures: 0, Errors: 0, Skipped: 0`), including all 10 tests in `Phase12AProfilingIntegrationTest` (missing `TenantContext` fail-closed, 401 unauthenticated, 403 RBAC, spoofed `X-Scope-OrgID` ignored, cross-tenant isolation, 400 invalid profileType/timeRange/label injection, 504 timeout, 503 backend unavailable, concurrency overload, API-key ingestion tenant pinning).
- **Java Agent (`mvn test` in `agent/`):** **12/12 tests passing** (`Tests run: 12, Failures: 0, Errors: 0, Skipped: 0`), including all 4 tests in `PulseTraceProfilingTest`.

### Live E2E & Overhead Comparison (`ProfilingSampleApp`, JDK 21)

| Mode | Startup (ms) | p50 (ms) | p95 (ms) | p99 (ms) | RSS (MB) |
|---|---:|---:|---:|---:|---:|
| Uninstrumented | 234.1 | 2.15 | 3.10 | 3.28 | 103.85 |
| Agent (profiling disabled, default) | 2439.7 | 2.72 | 3.72 | 5.75 | 295.35 |
| Agent (profiling enabled) | 3240.4 | 3.16 | 3.83 | 4.50 | 524.03 |

- **Live E2E Ingestion & Query:** `GET /api/v1/profiling/labels` returned `200` with `service_name`, `span_name`, `environment`, `instance_id`, `jfr_event`, `pyroscope_spy`; `GET /api/v1/profiling/profile-types` returned `memory:alloc_in_new_tlab_bytes`, `memory:alloc_in_new_tlab_objects`, and `process_cpu:cpu:nanoseconds`; `GET /api/v1/profiling/flamegraph?profileType=cpu&serviceName=phase12a-prof-demo` returned `200` with `total: 3050000000` and `836` stack symbols.
- **Outage Resilience:** Stopping `apm-pyroscope` while `ProfilingSampleApp` remained under load resulted in `10/10` HTTP `200` responses from the app and controlled HTTP `503` from `GET /api/v1/profiling/labels`.

---

## 7. Scope Compliance & Next Phases

- Frontend `/profiling` FlameGraph UI, trace-to-profile jump UI, and Linux eBPF/OBI profiling were intentionally excluded from Phase 12A and remain scoped for Phases 12B–12D.
- `docs/roadmap/unified-feature-inventory.md` updated to reflect Phase 12A completion.
