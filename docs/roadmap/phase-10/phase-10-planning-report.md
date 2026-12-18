# PulseTrace APM — Phase 10 Enterprise Readiness & Platform Maturity Assessment

**Date:** 2026-12-16  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)  
**Assessment Mode:** Strictly Planning-Only (zero code, configuration, schema, container, or test modifications performed)  
**Overall Production-Readiness Disposition:** **NOT READY** *(for enterprise/multi-tenant production; functionally complete for single-tenant controlled/self-hosted evaluation)*

---

## 1. Executive Summary

Across Phases 0–9 (including Phase 8R security remediation), PulseTrace APM has evolved into a functionally broad, end-to-end observability platform covering Java bytecode instrumentation, polyglot OpenTelemetry onboarding, Envoy-authenticated two-tier OTLP ingestion (`spanmetrics` + trace-ID-affine `tail_sampling`), ClickHouse analytical storage and rollups, dynamic service topology, custom dashboards, threshold/baseline alerting + causal RCA, host/container infrastructure, log management, Browser RUM, independent database monitoring (PostgreSQL, MySQL, MariaDB, Redis), and isolated Playwright/HTTP synthetic monitoring.

However, **feature breadth does not equal enterprise or production readiness**. An independent read-only audit of the actual codebase, infrastructure, security boundaries, and operational evidence reveals critical enterprise gaps:
1. **Authentication & Authorization (`NOT IMPLEMENTED` for enterprise):** Control-plane access relies on a single shared `InMemoryUserDetailsManager` admin account (`ADMIN_AUTH_PASSWORD`) with no OIDC/SAML SSO, no multi-user management, and no RBAC (`Organization`/`Tenant`/`Project`/`Application` roles).
2. **Multi-Tenancy (`PARTIALLY IMPLEMENTED` — Single-Tenant Hardcoded):** Every control-plane read controller (`ApplicationController`, `TelemetryQueryController`, `DbmController`, `SyntheticsController`, `InfraController`, `LogController`, `RumController`, `JvmController`, `TopologyController`, `AlertingAndRcaController`) hardcodes `AuditService.DEFAULT_TENANT_ID` (`00000000-0000-0000-0000-000000000001`).
3. **Internal & Audit Security Gaps (`PARTIALLY IMPLEMENTED`):** `SecurityConfig.internalOtlpAuthFilterChain` permits `/api/v1/internal/auth/otlp/**` with `permitAll()` and no shared internal secret or rate limit; `AuditService.record(...)` covers Phase 1 & 6 mutations (`Application`, `ApiKey`, `Environment`, `AgentConfig`, `Dashboard`) but **omits** `DbmTargetService`, `SyntheticMonitorService`, `AlertRuleAndLifecycleService`, and login/logout authentication events.
4. **Backup, DR, High Availability & Load Testing (`NOT IMPLEMENTED`):** Zero automated PostgreSQL/ClickHouse backup/restore procedures, single-node stateful storage (`apm-postgres`, `apm-clickhouse`), no defined RPO/RTO validation, and no structured load/stress benchmark suite (`k6`/`Gatling`).
5. **Self-Observability (`PARTIALLY IMPLEMENTED`):** `application.yml` exposes only `/actuator/health` (no `/actuator/prometheus` or Collector internal telemetry dashboards), and `alertmanager.yml` targets `/api/v1/alerts/internal/alertmanager-sink` which is not exempted in `SecurityConfig.java`.
6. **Phase 9 Synthetic End-to-End Trace Correlation (`PARTIALLY IMPLEMENTED`):** `synthetic-runner/src/runner.mjs` injects W3C `traceparent` into outbound requests and records `traceId` in `synthetic_runs`, but does **not** emit its own OTLP root synthetic span—so external URL checks have no span in `otel_traces`.

**Recommended Next Phase (Phase 10):** Execute a focused **Enterprise Foundation & Production Hardening** phase (**P0/P1**: Internal endpoint hardening + complete audit coverage, Self-Observability & Alertmanager sink auth fix, Backup/DR & operational runbooks, Multi-user/RBAC + OIDC SSO foundation, and k6/Gatling load-testing harness), while **deferring** eBPF/Beyla, Continuous Profiling (Pyroscope/Parca), Oracle/SQL Server/MongoDB DBM, AI/LLM observability, and full Kafka/ClickHouse clustering until scale or customer triggers justify them.

---

## 2. Assessment Scope and Methodology

- **Labels Used:** `VERIFIED` (directly observed in source/config/live tool output), `IMPLEMENTED — NOT FULLY VERIFIED` (code exists, runtime/scale edge cases unverified), `PARTIALLY IMPLEMENTED`, `NOT IMPLEMENTED`, `DEFERRED`, `BLOCKED — VERIFICATION NOT POSSIBLE`.
- **Read-Only Evidence Inspected:** Git state (`main` @ `b780b9d`), `docs/architecture-evolution-policy.md`, `docs/roadmap/unified-feature-inventory.md`, Phase 0–9 reports (`phase-0` through `phase-9-m3`), `SecurityConfig.java`, `AuditService.java`, `DbmTargetService.java`, `SyntheticUrlValidator.java`, `synthetic-runner/src/{ssrf,runner}.mjs`, `ClickHouse*Service.java`, `infra/docker-compose.yml`, `infra/envoy/envoy.yaml`, `infra/otel-collector/*.yaml`, `infra/alertmanager/alertmanager.yml`, `infra/clickhouse/migrations/001`–`006`, `V1`–`V6` Flyway migrations, and `frontend/src/`.

---

## 3. Repository and Git Baseline

- **Branch & HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`).
- **Working Tree (`git status --short`):** **76** entries total (**14** modified tracked files, **62** untracked files/directories) encompassing Phases 1–9 and UI Excellence (`agent/`, `backend/`, `frontend/`, `synthetic-runner/`, `infra/`, `docs/`). All uncommitted work was preserved untouched.
- **Latest Verified Test Baselines (from Phase 9 M3 completion):**
  - Java Agent (`agent/`): `8/8` tests passing (`VERIFIED` in Phase 9 M2).
  - Backend (`backend/`): `39/39` tests in `apm-server` passing, `BUILD SUCCESS` (`VERIFIED` in Phase 9 M3).
  - Synthetic Runner (`synthetic-runner/`): `1/1` SSRF test suite passing (`VERIFIED` in Phase 9 M3).
  - Frontend (`frontend/`): `10/10` test files, `26/26` Vitest tests passing, `vite build` passing (`VERIFIED` in Phase 9 M3).

---

## 4. Current Platform Architecture

- **Control Plane & Query Plane:** Java 21 + Spring Boot `4.2.0` (`apm-server` packaging `apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`). Isolated Tomcat pool (`max: 64`) vs `telemetryIngestionExecutor` (`core: 4, max: 16, queue: 1024`).
- **Ingestion Edge & Pipeline:** Envoy `v1.31` (`:4317` gRPC, `:4318` HTTP) calling `/api/v1/internal/auth/otlp` (`ext_authz`, 30s Caffeine cache) → Tier-1 `otel-collector` (`0.167.0`, non-root `10001:10001`, `spanmetrics` `DELTA` 15s, `loadbalancing` by `traceID`) → Tier-2 `otel-collector-tail-{1,2}` (`10001:10001`, `tail_sampling`: 100% errors, 100% `>=500ms`, 25% baseline) → ClickHouse `25.12.5`.
- **Infrastructure, DBM & Synthetics:** `docker-socket-proxy:0.3.0` (read-only Docker API for `docker_stats`), `filelog` (`bbolt` checkpoints + Java multiline), `otel-collector-dbm` (`10001:10001`, static PG receiver) + `DbmTargetService` (bounded 4-thread dynamic PG/MySQL/MariaDB/Redis scraper), `apm-synthetic-runner` (`pwuser`, `512m`, Playwright + HTTP), and `apm-alertmanager:v0.28.1`.
- **Architecture Policy Assessment (`docs/architecture-evolution-policy.md`):** Keeping `apm-control-plane` + `apm-storage` together in `apm-server` remains appropriate at current scale (`< 50k spans/s`). However, **query-path isolation** (rate-limiting/timeouts on heavy ClickHouse analytical queries) and **self-observability** need tightening before production.

---

## 5. Implementation and Feature Maturity Assessment

| Capability | Status Label | Key Evidence |
|---|---|---|
| Application, API Key, Agent Registry, ETag Config | `VERIFIED` | `V1`–`V2`, `ApplicationController`, `ApiKeyController`, `AgentController` |
| Java Agent (`balanced`/`minimal`/`full`, BT, JDBC, JVM, Tomcat) | `VERIFIED` *(with +2.54s startup qualification)* | `agent/`, `Phase9M1JvmAndPolyglotTest` |
| Polyglot OTel Onboarding (Node.js, Python, Go, .NET, Browser) | `VERIFIED` *(Node.js E2E verified; others config-only)* | `PolyglotOnboardingPanel.tsx`, `ApplicationDtos.java` |
| Envoy `ext_authz` + Two-Tier Tail Sampling + Rollups | `VERIFIED` | `envoy.yaml`, `otel-collector*.yaml`, `001`–`002` |
| Service Inventory, Trace Waterfall, Error Grouping, `/jvm` UI | `VERIFIED` | `ServicesPage`, `TracesPage`, `ErrorsPage`, `JvmDiagnosticsPage` |
| Dynamic Topology (`Cytoscape`), Dashboards, Safe Query Builder | `VERIFIED` | `003_phase6_topology.sql`, `V3`, `TopologyPage`, `DashboardsPage` |
| Threshold/Baseline Alerting, Alertmanager, Causal RCA | `PARTIALLY IMPLEMENTED` *(Alertmanager inbound sink auth gap)* | `V4`, `AlertsPage`, `RcaPage`, `alertmanager.yml:14` vs `SecurityConfig.java:165` |
| Infra (`hostmetrics`/`docker_stats`), Logs (`filelog`), Browser RUM | `VERIFIED` | `004_phase8_infra_logs_rum.sql`, `InfrastructurePage`, `LogsPage`, `RumPage` |
| Independent DBM (PG, MySQL, MariaDB, Redis) & Opt-In PG SQLCommenter | `VERIFIED` *(SQLCommenter unit-tested; live PG/MySQL/MariaDB/Redis verified)* | `V5`, `005`, `DbmTargetService`, `DatabasesPage`, `PostgresSqlCommenter` |
| Synthetic Monitoring (HTTP & Playwright) + SSRF + Alert Signals | `PARTIALLY IMPLEMENTED` *(Missing root OTLP span from runner)* | `V6`, `006`, `synthetic-runner/`, `SyntheticsPage`, `Phase9M3SyntheticsTest` |
| OIDC / SAML SSO, Multi-User Auth, Fine-Grained RBAC | `NOT IMPLEMENTED` | `SecurityConfig.java:54-68` (`InMemoryUserDetailsManager`) |
| Multi-Tenancy (Multi-Org Isolation) | `NOT IMPLEMENTED` *(Single-tenant `DEFAULT_TENANT_ID` enforced)* | `AuditService.DEFAULT_TENANT_ID` across all controllers |
| Automated Backups, DR, Load Testing, Self-Observability | `NOT IMPLEMENTED` | No backup scripts, no `k6`/`Gatling`, no `/actuator/prometheus` |
| eBPF (Beyla/OBI), Continuous Profiling, Oracle/MSSQL/MongoDB DBM, AI/LLM | `DEFERRED` | `docs/roadmap/unified-feature-inventory.md` |

---

## 6. Enterprise Security Assessment

### 6.1 Authentication
- **Current State (`VERIFIED`):** `SecurityConfig.java:54-68` uses `InMemoryUserDetailsManager` with a single `admin` user (`APM_ADMIN_PASSWORD`, generating an ephemeral random password if unset) and Spring session cookies (`IF_REQUIRED`) + `CookieCsrfTokenRepository`. Agent/RUM ingestion uses `X-APM-API-Key` SHA-256 hash lookup (`ApiKeyService`).
- **Gaps:**
  1. **Internal OTLP Auth Endpoint (`SecurityConfig.java:118-126`):** `/api/v1/internal/auth/otlp/**` is `permitAll()` with no shared internal token (`X-PulseTrace-Internal-Secret`) or IP allowlist, enabling unauthenticated key-oracle probing if exposed beyond `127.0.0.1`.
  2. **No Enterprise SSO / Multi-User Auth:** No OIDC (`spring-boot-starter-oauth2-client`) or SAML 2.0, no MFA, and no session-invalidation UI across multiple users.
- **Recommendation:** **P0:** Require a shared internal secret header between Envoy `ext_authz` and `/api/v1/internal/auth/otlp` + fix `/api/v1/alerts/internal/alertmanager-sink` auth. **P1:** Integrate **OIDC** first (covers Okta, Entra ID, Keycloak, Google Workspace via `spring-boot-starter-oauth2-client`); defer SAML 2.0 unless specifically demanded by an enterprise buyer.

### 6.2 Authorization and RBAC
- **Current State (`NOT IMPLEMENTED`):** Binary `ROLE_ADMIN` vs `ROLE_AGENT`. Every authenticated admin has full read/write/delete access to all applications, API keys, DB credentials, synthetic monitors, and dashboards (except `PRIVATE` dashboards scoped by `ownerUsername`).
- **OpenFGA vs. Built-in Role Matrix:** At PulseTrace's current single-tenant / small-org stage, introducing **OpenFGA** adds a separate database/service dependency and operational overhead without immediate necessity. **Recommendation:** Implement a clean **PostgreSQL-backed RBAC model (`users`, `roles`, `user_roles`, `application_memberships`)** with 4 standard roles (`ORG_ADMIN`, `OPERATOR`, `DEVELOPER`, `VIEWER`) enforced via Spring Security `@PreAuthorize` / method security in Phase 10, keeping an `AuthorizationService` abstraction so OpenFGA can be plugged in later only if cross-org hierarchical resource graphs demand ReBAC.

### 6.3 Audit and Compliance
- **Current State (`PARTIALLY IMPLEMENTED`):** `AuditService.record(...)` (`AuditEventEntity` in PostgreSQL) records `ENVIRONMENT_CREATED`, `API_KEY_CREATED`, `API_KEY_REVOKED`, `DASHBOARD_{CREATED,UPDATED,DELETED,DUPLICATED}`, `AGENT_CONFIG_UPDATED`, and `APPLICATION_{REGISTERED,UPDATED,ARCHIVED,ENVIRONMENT_ASSOCIATED}`.
- **Verified Gaps:** No audit records are emitted for:
  - Admin login success/failure or logout (`AdminAuthController`).
  - `DbmTargetService` (target creation, credential update, deletion).
  - `SyntheticMonitorService` (monitor creation, header update, deletion).
  - `AlertRuleAndLifecycleService` (rule CRUD, acknowledge/resolve/silence, notification channel changes).
  - Tamper-evidence (standard mutable JPA table; no append-only/hash-chain or external log sink) and no retention/GDPR deletion policy for `audit_events` or `rum_events` / `otel_logs`.
- **Recommendation (Technical Readiness, not certification):** Complete `AuditService.record(...)` across all remaining mutating services and auth events (`P0`), add an audit log viewer UI, and document data retention/deletion (ClickHouse TTLs + PostgreSQL purge jobs) for SOC 2 / ISO 27001 / GDPR readiness.

---

## 7. Multi-Tenancy and Data Isolation

- **Current State (`PARTIALLY IMPLEMENTED` — Single-Tenant):**
  - Ingestion (`envoy.yaml` + `otel-collector.yaml` `resource/pulsetrace_identity`) propagates `pulsetrace.{tenant,application,environment}.id` from `ApiKeyPrincipal`.
  - ClickHouse tables (`002`–`006`) lead `ORDER BY` with `tenant_id`.
  - **However:** All control-plane read/write endpoints hardcode `AuditService.DEFAULT_TENANT_ID`, `otel-collector.yaml` `resource/infra_defaults` hardcodes `00000000-0000-0000-0000-000000000001` for host/docker/filelog telemetry, and `ClickHouseJvmQueryService.java` uses `OR empty(ResourceAttributes['pulsetrace.tenant.id'])` fallback.
- **Staged Multi-Tenancy Path:** Do **not** rewrite the entire platform for multi-org SaaS before P0/P1 reliability and RBAC are solid. Stage 1 (Phase 10): introduce `TenantContext` resolved from the authenticated user's session/OIDC claim (`tenant_id`) instead of `DEFAULT_TENANT_ID`, remove `empty(ResourceAttributes['pulsetrace.tenant.id'])` query fallbacks, and gate host-level `/api/v1/infra/**` visibility to `ORG_ADMIN` or tenant-tagged collectors. Stage 2 (Phase 11+): per-tenant ClickHouse quotas, per-tenant retention, and per-tenant rate limits.

---

## 8. Reliability, Backup and Disaster Recovery

- **PostgreSQL (`V1`–`V6`):** Single `postgres:16-alpine` container (`infra/docker-compose.yml`) with `apm_pg_data` volume, no `mem_limit`, no automated `pg_dump`/WAL archiving (`pgBackRest`/`WAL-G`), and no restore test.
- **ClickHouse (`25.12.5`):** Single-node `MergeTree`/`AggregatingMergeTree` (`apm_ch_data`), no `clickhouse-backup`, no Keeper/replication (`ReplicatedMergeTree`), and no disk-watermark alert. TTLs: `otel_traces`/`otel_logs` (`168h` / 7d), `otel_service_red_1m` / `otel_metrics_*` / `rum_vitals_1m` / `otel_dbm_metrics_1m` / `synthetic_runs` (30d), `rum_events` / `otel_dbm_queries` (14d), `otel_dbm_sessions` (7d).
- **Ingestion Queueing:** `otel-collector` and `otel-collector-tail-{1,2}` use `file_storage` (`bbolt`, `512 MiB` `max_size`, `block_on_overflow: false`, `120s` retry). If ClickHouse is down `> 120s` or queue saturates, batches are dropped.
- **Deployment Progression:**
  1. *Local Dev:* Current Docker Compose (`127.0.0.1` bindings).
  2. *Self-Hosted Single-Node Prod:* Hardened Docker Compose + automated `pg_dump` + `clickhouse-backup` to object storage + `mem_limit` on all containers + reverse proxy TLS.
  3. *HA / Horizontal:* Managed PostgreSQL (RDS/Patroni), ClickHouse Keeper + 2-replica `ReplicatedMergeTree`, stateless `apm-server` x2 behind LB, stateless Tier-1 `otel-collector` xN + stateful Tier-2 tail ring.
- **Proposed Initial Targets (not existing capabilities):** Control-plane PostgreSQL **RPO <= 15 min** (WAL archiving) / **RTO <= 30 min**; ClickHouse telemetry **RPO <= 24 h** (daily incremental `clickhouse-backup`) / **RTO <= 2 h**; automated restore drill **monthly**.

---

## 9. Scalability and Capacity Assessment

| Scenario | Approx. Services | Key Expected Bottlenecks (Requiring Benchmark Validation) |
|---|---|---|
| **Small** | ~10 | Fits current single-node Compose (`apm-server` + 1x `otel-collector` + 2x tail + 1x ClickHouse). |
| **Medium** | ~100 | `otel-collector` `512 MiB` `mem_limit` (`384 MiB` `memory_limiter`) and single-node ClickHouse concurrent dashboard/alert queries; `DbmTargetService` 4-thread pool if >30 DBs. |
| **Large** | ~1,000 | Tier-2 `tail_sampling` (`num_traces: 10000`, `expected_new_traces_per_sec: 500`) will evict traces prematurely under high span rate; Envoy `ext_authz` + Control Plane needs horizontal scaling; synchronous HTTP queries in `apm-storage` risk Tomcat thread exhaustion. |
| **Enterprise** | ~10,000 | Requires Kafka durable ingestion buffer (`>50k spans/s` trigger per inventory), distributed ClickHouse cluster, horizontally scaled `otel-collector` + trace-ID-affine tail tier, and dedicated query read replicas. |

*(All capacity figures above are architectural hypotheses to be validated by load testing, not measured guarantees.)*

---

## 10. Performance Testing Strategy

- **Recommended Tooling:** **k6** (JavaScript/Go, native `xk6-otlp` / HTTP/gRPC support, lightweight CI execution) for OTLP ingestion, RUM burst, and REST API query concurrency; **Gatling** optional if JVM-native DSL is preferred.
- **Required Test Scenarios:**
  1. Sustained OTLP gRPC/HTTP ingestion (`1k`, `10k`, `25k` spans/s) measuring Envoy `ext_authz` latency, `otel-collector` RSS, and Tier-2 `tail_sampling` decision drops.
  2. ClickHouse unavailable failure-injection (`120s+`) verifying `bbolt` `file_storage` spooling and recovery.
  3. Concurrent UI/API query load (`/services`, `/traces`, `/topology`, `/dashboards`, `/logs`, `/databases`, `/synthetics`) verifying ClickHouse memory and Tomcat thread-pool saturation.
  4. `synthetic-runner` concurrency stress (`MAX_CONCURRENCY=2`, Chromium memory ceiling `512 MiB`).

---

## 11. Self-Observability Assessment

- **Current State (`PARTIALLY IMPLEMENTED`):**
  - Spring Boot `application.yml` exposes only `/actuator/health` (`SecurityConfig.java:165`); `prometheus` micrometer registry and `/actuator/metrics` are not exposed.
  - `envoy` exposes `:9901` admin stats, and Collectors expose `:13133` `health_check`, **but** none of the Collector configs enable `service.telemetry.metrics` scraping or internal queue-depth/drop alerts.
  - **Broken Internal Loop (`VERIFIED`):** `infra/alertmanager/alertmanager.yml:14` posts to `http://host.docker.internal:8080/api/v1/alerts/internal/alertmanager-sink`, which is **not** in `SecurityConfig.java`'s `permitAll()` or internal-auth filter chain, causing `401 Unauthorized` on Alertmanager callbacks.
- **Avoid Circular Dependency:** Self-observability metrics (Collector queue depth, ClickHouse disk usage, `apm-server` JVM/HikariCP, `synthetic-runner` active runs) should be scrapeable via `/actuator/prometheus` + Collector `:8888` by an external/independent Prometheus or health-probe script rather than relying solely on PulseTrace's own ClickHouse pipeline to alert on ClickHouse failure.

---

## 12. Advanced Observability Assessment

- **eBPF Zero-Code Tracing (Grafana Beyla / OTel OBI):** `DEFERRED` — Adds value for Go/C++/Rust/legacy Linux binaries without SDKs, but requires Linux kernel `>= 5.17` (for HTTP header propagation) and `CAP_BPF`, `CAP_PERFMON`, `CAP_SYS_PTRACE`, `CAP_NET_RAW`, `hostPID: true`. Defer to a dedicated Linux/Kubernetes deployment profile so self-hosted least-privilege defaults remain intact.
- **Continuous Profiling (Pyroscope / Parca / OTel Profiles):** `DEFERRED` — High engineering value for CPU/alloc/lock flamegraphs, but OTel `Profiles` is still alpha and storing dictionary-encoded profiles in ClickHouse vs. integrating Grafana Pyroscope/Parca is a major storage decision. Best scoped as its own future phase (Phase 11+).
- **Additional DBM (Oracle, SQL Server, MongoDB):** `DEFERRED` — Phase 9 established PG/MySQL/MariaDB/Redis DBM; Oracle requires Diagnostics Pack license gating and `DBMS_APPLICATION_INFO` validation, while MSSQL/MongoDB are secondary. Defer until Phase 9 DBM architecture is hardened (Section 14).
- **AI / LLM Observability:** `DEFERRED` — ClickHouse `otel_traces.SpanAttributes` (`Map`) already stores OpenTelemetry GenAI semantic conventions (`gen_ai.*`), so no schema blocker exists; defer dedicated LLM cost/token dashboards until user demand warrants it.
- **Deployment & Release Tracking + Change Correlation:** **High-Value P2 Candidate** — Lightweight PostgreSQL `deployments` table + `/api/v1/deployments` webhook + chart annotations on `ServicesPage`/`ErrorsPage`/`RcaPage` directly enhances incident triage with minimal complexity.

---

## 13. Phase 8R Security Remediation Validation

| Finding | Assessment | Residual Risk / Note |
|---|---|---|
| **F-01** (Pre-auth rate limit DoS) | `VERIFIED` | `UnauthenticatedIpRateLimitFilter` + post-auth `Bucket4jRateLimitFilter` (`principal.keyId()`). Residual: `/api/v1/internal/auth/otlp` (`@Order(0)`) bypasses Layer A rate limiting. |
| **F-02** (Docker socket proxy) | `VERIFIED` | `docker-socket-proxy:0.3.0` read-only allowlist; `otel-collector` & tail collectors hardened (`10001:10001`, `read_only`, `cap_drop: [ALL]`). |
| **F-03** (Tenant identity) | `VERIFIED` *(Single-tenant)* | Consistent `DEFAULT_TENANT_ID`; true multi-tenancy deferred to Phase 10+. |
| **F-04** (RUM `appName` binding) | `VERIFIED` | Resolved server-side via `ApplicationRepository`; archived/missing apps rejected (`403`). |
| **F-05** (`filelog` checkpoints/multiline) | `VERIFIED` | `storage: file_storage`, Java `multiline`, dual ISO-8601 `time_parser` verified live. |
| **F-06** (RUM limits, PII, CORS) | `VERIFIED` | `50` events / `256 KiB` cap, vital bounds, email/JWT/bearer scrubbing, non-wildcard CORS. |
| **F-07** (Infra counter deltas & `null`) | `VERIFIED` | `computeNonNegativeCounterDeltas`, nullable `processCount`, VM scope alert. |
| **F-08** (RUM TTL & low-sample UI) | `VERIFIED` | `14d`/`30d` TTLs verified; `< 30` low-sample tags in `RumPage.tsx`. |

---

## 14. Phase 9 DBM Architecture Review

- **Hybrid Design (`otel-collector-dbm` + `DbmTargetService`):**
  - *Strengths (`VERIFIED`):* `DbmTargetService` uses a bounded 4-thread `scrapeExecutor` with `5s` per-target timeouts, clean `@PreDestroy` shutdown, per-target `try/catch` isolation, AES-256-GCM encrypted credentials (`NotificationSecretCrypto`), masked endpoints (`targetMasked`), sanitized errors, and verified least-privilege accounts (`pg_monitor`, MySQL/MariaDB `PROCESS` + `SELECT ON performance_schema.*`, Redis ACL).
  - *Weaknesses / Overlap (`IMPLEMENTED — NOT FULLY VERIFIED`):*
    1. `otel-collector-dbm` scrapes static `postgres:5432` into `otel_metrics_*`, whereas `DbmTargetService` scrapes dynamic `db_targets` into `otel_dbm_*`—creating two separate DBM storage paths for PostgreSQL.
    2. `DbmTargetService.scheduledScrapeAll()` uses `CompletableFuture.allOf(...).join()` on a `@Scheduled(fixedDelay = 15000)` thread and reads `lastScrapeAt` from JPA without a distributed lock (fine for 1 `apm-server` instance, breaks if `apm-server` scales to 2+ replicas).
    3. No automated credential-rotation reminder or key-versioning on `NotificationSecretCrypto` (single static key).
  - **Recommendation:** Retain the dynamic `DbmTargetService` model for Phase 10 (avoiding OpAMP), add ShedLock / PostgreSQL advisory locks before running multiple `apm-server` replicas, and clarify/consolidate `otel-collector-dbm` vs `DbmTargetService` roles.

---

## 15. Phase 9 Synthetic Monitoring Security and Trace Correlation Review

- **SSRF Defense-in-Depth (`VERIFIED` in unit tests & Docker):**
  - Dual validation in `SyntheticUrlValidator.java` and `synthetic-runner/src/ssrf.mjs` blocks non-HTTP(S) schemes, embedded credentials, loopback, link-local/cloud metadata (`169.254.169.254`), RFC1918, IPv6 ULA, IPv4-mapped IPv6 (`::ffff:127.0.0.1`), and mixed public/private DNS.
  - Redirects use `redirect: 'manual'` (max 5 hops) with re-validation; Playwright intercepts all navigation/XHR/fetch/frame/subresource requests via `page.route('**/*', ...)`.
  - **Residual Risk (`PARTIALLY IMPLEMENTED`):**
    1. **DNS Rebinding TOCTOU:** `validateTargetUrl` resolves DNS via `dns.lookup` *before* `fetch` / Chromium connects; a 0-TTL malicious DNS server could theoretically return a public IP during validation and `127.0.0.1` milliseconds later during TCP connect (mitigated in part by network egress isolation, but requires custom `undici` lookup pinning or egress firewall rules for full enterprise hardening).
    2. **WebSocket (`ws://`/`wss://`) Subresources:** `page.route('**/*')` in Playwright intercepts HTTP(S) subresources, **not** raw WebSocket upgrades in all Chromium versions unless explicitly gated via `page.on('websocket')` or CSP/network policy.
- **W3C `traceparent` & End-to-End Trace Correlation (`PARTIALLY IMPLEMENTED`):**
  - `runner.mjs` generates `traceparent`, injects it into outbound HTTP/Playwright requests, and saves `traceId` in `synthetic_runs`, which `SyntheticsPage.tsx` links to `/traces?traceId=...`.
  - **Gap:** `runner.mjs` does **not** export a root synthetic span to Envoy OTLP (`:4318/v1/traces`). Consequently, if the monitored target is not instrumented by PulseTrace (or fails DNS/TLS before reaching the app), `/traces?traceId=...` has zero spans. Fixing this requires emitting a lightweight OTLP synthetic root span from `runner.mjs` (using an authenticated internal/synthetic API key) in Phase 10.

---

## 16. Frontend and Product Experience Assessment

- **Strengths (`VERIFIED`):** Consistent Ant Design 5 + ThemeProvider (`dark`/`light`/`system`), `prefers-reduced-motion` honored in `tokens.css`, `PageTransition.tsx`, and ReactBits components; lazy-loaded route splitting with `107.47 kB` main chunk (`35.22 kB` gzip); zero `UpcomingSectionPage` placeholders remaining.
- **Usability & Scale Gaps:**
  1. `vendor-antd` (`1,013 kB`) and `vendor-viz` (`678 kB`) remain large monolithic vendor chunks.
  2. Tables in `DatabasesPage`, `SyntheticsPage`, `AlertsPage`, and `InfrastructurePage` use client-side Ant Design pagination (`pageSize: 10–12`) over bounded API responses (`LIMIT 50–200`), which is fine now but will need server-side pagination/virtualization at 1,000+ targets/services.
  3. No **Global Time-Range / Environment Context** shared across pages (changing `Last 1h` on `/services` resets when navigating to `/traces` or `/jvm`), and no CSV/JSON trace or query export.

---

## 17. Open-Source Reuse Opportunities

| Area | Recommended OSS / Standard | Strategy | Justification |
|---|---|---|---|
| **SSO (OIDC)** | `spring-boot-starter-oauth2-client` | **Direct Reuse** | Native Spring Boot 4.2 integration; zero external sidecar needed. |
| **Multi-Instance Scheduler Lock** | **ShedLock** (`shedlock-provider-jdbc-template`) | **Integrate** | Prevents duplicate alert/DBM/synthetic runs across multiple `apm-server` replicas using existing PostgreSQL. |
| **Load Testing** | **Grafana k6** (`xk6-otlp`) | **Direct Reuse** | Scriptable OTLP + HTTP/API load tests without JVM overhead. |
| **Backups** | **pgBackRest** / `pg_dump` + **Altinity `clickhouse-backup`** | **Direct Reuse** | Standard, battle-tested backup/restore tools for PostgreSQL and ClickHouse. |
| **Self-Observability** | **Micrometer Prometheus** (`/actuator/prometheus`) + OTel Collector `prometheus` metrics | **Direct Reuse** | Standard scrapeable internal diagnostics without circular ClickHouse dependency. |

---

## 18. Competitive Capability Gap Assessment

Compared against **Datadog, Dynatrace, New Relic, Elastic Observability, SigNoz, and SkyWalking**:
- **Parity / Strong:** Distributed trace waterfall + flamegraph, service RED + day-before comparison, error grouping + culprit frames, dynamic topology, custom dashboards + safe query builder, threshold + statistical baseline alerting + causal RCA, host/container infra, log-trace correlation, Browser RUM, PG/MySQL/MariaDB/Redis DBM, HTTP + Playwright synthetics.
- **Key Enterprise Gaps:** Multi-user RBAC & OIDC SSO, multi-tenancy, backup/DR automation, HA deployment manifests, self-observability, continuous profiling, eBPF zero-code tracing, and deployment/release markers.

---

## 19. Risk Register

| ID | Severity | Area | Risk Description |
|---|---|---|---|
| **R-01** | **CRITICAL** | Security | Single shared `admin` account (`InMemoryUserDetailsManager`), no RBAC, no OIDC SSO. |
| **R-02** | **CRITICAL** | Security | `/api/v1/internal/auth/otlp/**` is `permitAll()` with no shared secret or rate limit. |
| **R-03** | **HIGH** | Availability | Zero automated backups, WAL archiving, or tested DR restore for PostgreSQL & ClickHouse. |
| **R-04** | **HIGH** | Security / Audit | `AuditService` omits DBM, Synthetics, Alerting, and Login/Logout events; Alertmanager sink hits `401` due to `SecurityConfig`. |
| **R-05** | **HIGH** | Scalability | No load/stress benchmarks; single-node ClickHouse & `512 MiB` Collector limits unvalidated under load. |
| **R-06** | **MEDIUM** | Multi-Tenancy | Hardcoded `DEFAULT_TENANT_ID` across control-plane reads prevents multi-org onboarding. |
| **R-07** | **MEDIUM** | Synthetics | Missing root OTLP span from `synthetic-runner`; WebSocket subresource & DNS-rebinding TOCTOU gaps. |
| **R-08** | **MEDIUM** | Reliability | `@Scheduled` jobs (Alerting, DBM, Synthetics) lack distributed locking (`ShedLock`) for multi-replica `apm-server`. |

---

## 20. Prioritized Phase 10+ Roadmap

### P0 — Essential Foundations (Recommended **Phase 10A**)
1. **Internal Auth & Alertmanager Sink Fix:** Require shared secret header on `/api/v1/internal/auth/otlp/**`; authenticate/allowlist `/api/v1/alerts/internal/alertmanager-sink`.
2. **Complete Audit Coverage & Audit Viewer:** Emit `AuditService.record(...)` for Login/Logout, DBM, Synthetics, and Alerting/Notification mutations; add `/audit` UI.
3. **Self-Observability & Container Limits:** Expose `/actuator/prometheus`, Collector `:8888` internal metrics, and `mem_limit` on `postgres`, `clickhouse`, and `envoy`; add health/queue-depth diagnostic checks.
4. **Backup & Disaster Recovery Automation:** Implement reproducible `pg_dump` / `clickhouse-backup` scripts, documented RPO/RTO runbooks, and automated restore verification tests.

### P1 — Enterprise Readiness (Recommended **Phase 10B**)
5. **Multi-User Authentication, RBAC & OIDC SSO:** PostgreSQL `users`/`roles`/`user_roles` (`ORG_ADMIN`, `OPERATOR`, `DEVELOPER`, `VIEWER`), Spring Security method-level RBAC, and `spring-boot-starter-oauth2-client` OIDC SSO.
6. **Multi-Replica Scheduler Safety & Tenant Context Foundation:** Add `ShedLock` for Alerting/DBM/Synthetics schedulers; replace hardcoded `DEFAULT_TENANT_ID` with `TenantContext` resolved from authenticated principal.
7. **Synthetic OTLP Root Span & Egress Hardening:** Emit root synthetic span from `synthetic-runner` to Envoy OTLP (using scoped synthetic API key) + block WebSocket upgrades in Playwright.
8. **k6 Load & Failure-Injection Suite:** Establish baseline OTLP throughput, ClickHouse query latency, and Collector outage recovery benchmarks.

### P2 — Advanced Observability (Future **Phase 11**)
9. **Deployment & Release Tracking + Global Time-Range Context** across UI pages.
10. **Continuous Profiling** (Pyroscope / Parca / OTel `Profiles`) & **Oracle / MSSQL / MongoDB DBM**.

### P3 — Differentiation & Scale Triggers (Future **Phase 12+**)
11. **eBPF Zero-Code Tracing (Grafana Beyla / OTel OBI)** for Linux/Kubernetes profiles.
12. **Kafka Durable Ingestion Buffer** (triggered only at `> 50k spans/s`), **AI/LLM Observability**, and **SAML 2.0 / OpenFGA** (only if enterprise customer deals require them).

---

## 21. Production Readiness Assessment

| Dimension | Status | Evidence & Key Gap |
|---|---|---|
| **Functional completeness** | **READY WITH QUALIFICATIONS** | Phases 1–9 core APM, DBM, Synthetics, Infra, Logs, RUM implemented (`39/39` backend, `26/26` frontend tests). |
| **Security** | **NOT READY** | Phase 8R F-01–F-08 verified, but `/api/v1/internal/auth/otlp` is `permitAll()`, Alertmanager sink lacks auth, and single shared admin password is used. |
| **Authentication & authorization** | **NOT READY** | Single `InMemoryUserDetailsManager` user; zero RBAC or OIDC SSO. |
| **Tenant isolation** | **NOT READY** *(multi-org)* | Single-tenant `DEFAULT_TENANT_ID` hardcoded across all read controllers. |
| **Reliability** | **PARTIAL** | `bbolt` persistent queues & isolated runners exist; lacks `ShedLock` for HA `apm-server`. |
| **Backup and disaster recovery** | **NOT READY** | Zero automated PostgreSQL/ClickHouse backups or tested restore procedures. |
| **Scalability & Performance** | **UNVERIFIED** | No `k6`/Gatling load-test baseline; single-node ClickHouse & `512m` Collector limits untested at scale. |
| **Storage and retention** | **PARTIAL** | ClickHouse TTLs (`7d`–`30d`) verified; PostgreSQL `audit_events`/`alert_history` lack purge/archival jobs. |
| **Deployment and upgrades** | **PARTIAL** | Reproducible Flyway (`V1`–`V6`) & ClickHouse (`001`–`006`) migrations; lacks prod TLS/HA deployment guide. |
| **Observability of PulseTrace itself** | **NOT READY** | Only `/actuator/health` exposed; no Prometheus metrics or Collector queue/drop alerts. |
| **Frontend usability** | **READY WITH QUALIFICATIONS** | Complete 14-route UI + theme + `107 kB` entry chunk; lacks shared global time-range state. |
| **Documentation & Supportability** | **PARTIAL** | Extensive phase reports exist; missing operator DR/backup/upgrade runbooks. |

**Overall Production-Readiness Disposition: `NOT READY`**  
Minimum requirements before production: complete **Phase 10A (P0)** and **Phase 10B (P1)** items above.

---

## 22. Acceptance Criteria for Recommended Future Phases

- **Phase 10A Exit Criteria:** `/api/v1/internal/auth/otlp` rejects unauthenticated/untrusted callers (`401/403`); Alertmanager webhook delivery succeeds (`200`); `audit_events` captures auth + DBM + Synthetics + Alerting mutations; `/actuator/prometheus` and Collector `:8888` expose internal metrics; automated PostgreSQL + ClickHouse backup and clean restore drill passes.
- **Phase 10B Exit Criteria:** Multi-user PostgreSQL RBAC (`4` roles) + OIDC SSO login verified with Spring Security integration tests; `ShedLock` prevents duplicate scheduled runs across 2 `apm-server` instances; `synthetic-runner` emits real OTLP root span visible in `/traces?traceId=...`; `k6` load test documents measured OTLP p95 ingestion & query latencies.

---

## 23. Deferred Capabilities and Rationale

- **eBPF (Beyla/OBI):** Requires kernel `>= 5.17` + `CAP_BPF`/`CAP_SYS_PTRACE`/`hostPID`; conflicts with self-hosted least-privilege container posture and macOS `linuxkit` scope.
- **Continuous Profiling (Pyroscope/Parca):** OTel `Profiles` signal is alpha and requires a separate profile store.
- **Oracle / SQL Server / MongoDB DBM:** Defer until Phase 10A/10B hardens the existing DBM pipeline.
- **Kafka, OpenFGA, SAML 2.0, AI/LLM:** Defer until scale (`> 50k spans/s`) or explicit enterprise deal triggers.

---

## 24. Final Recommendation

Approve **Phase 10A (P0 Security, Audit, Self-Observability & Backup/DR)** followed by **Phase 10B (P1 RBAC, OIDC SSO, ShedLock, Synthetic OTLP Span & k6 Benchmarking)** as the next implementation phases. Do not start Phase 10 implementation until explicitly authorized.

---

## 25. Verification Limitations

- No load/stress benchmarks, chaos/failure-injection runs, or container restarts were executed during this strictly read-only planning phase.
- Capacity scenarios (Section 9) and RPO/RTO targets (Section 8) are engineering estimates requiring empirical validation in Phase 10B.
