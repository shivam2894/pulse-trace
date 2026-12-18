# PulseTrace APM — Phase 13 Comprehensive Planning & Architecture Assessment
## Enterprise Capabilities, Agent Fleet Management & Extended Database Monitoring

**Date:** 2026-12-18  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / Base HEAD:** `main` @ `b780b9d` (`110` uncommitted working-tree entries preserved)  
**Phase:** 13 — Planning & Architecture Assessment Only  
**Authoritative Policy:** [architecture-evolution-policy.md](file:///Users/shivam/Desktop/APM_Tool/docs/architecture-evolution-policy.md)

---

## 1. Executive Summary

PulseTrace APM has completed Phases 0 through 12D, delivering core OTLP ingestion, distributed tracing, error investigation, JVM and connection-pool diagnostics, dynamic service topology, custom dashboards, intelligent alerting and causal RCA, host infrastructure monitoring, log correlation, browser RUM, synthetic monitoring, PostgreSQL/MySQL/MariaDB/Redis DBM, enterprise RBAC and OIDC SSO, SLOs/error budgets/deployment correlation, Kubernetes Helm packaging with ClickHouse HA, continuous profiling (Grafana Pyroscope), and eBPF zero-code instrumentation (OpenTelemetry eBPF Instrumentation — OBI).

Phase 13 targets the next tier of enterprise adoption blockers and competitive parity gaps:
1. **Milestone 13A — OpAMP & Agent Fleet Management Control Plane:** Introduce a lightweight Go OpAMP gateway (`open-telemetry/opamp-go`) alongside the existing Java `AgentService` REST/ETag protocol so PulseTrace can centrally manage OTel Collector (`opampsupervisor` / `opampextension`), OBI, and Java agent fleets with remote config push, capability negotiation, and fleet health telemetry.
2. **Milestone 13B — Extended Database Monitoring (Oracle, SQL Server, MongoDB) & Advanced DB Investigation:** Expand DBM beyond PostgreSQL/MySQL/MariaDB/Redis to Oracle (`oracledbreceiver` / `V_$SESSION` + `DBMS_APPLICATION_INFO` / `OCSID` correlation), SQL Server (`sqlserverreceiver` / DMVs), and MongoDB (`mongodbreceiver`), while fixing the single-tenant hardcoded `otel-collector-dbm` limitation and adding query-explain / wait-state / lock-chain correlation into RCA, SLOs, and traces.
3. **Milestone 13C — Enterprise Identity & Automated Provisioning (SAML 2.0 + SCIM 2.0):** Add `spring-security-saml2-service-provider` (OpenSAML 5) alongside `PulseTraceOidcUserService` and implement SCIM 2.0 (`/scim/v2/Users`, `/scim/v2/Groups`) mapped cleanly onto `UserEntity`, `RoleEntity`, `TenantContext`, and `AuditService`.
4. **Milestone 13D — Fleet Rollout Hardening, DB Investigation UX & Phase 12D Closure:** Complete staged fleet config rollouts, deep DBM/RCA/trace UI workflows, and close the three remaining Phase 12D operational qualifications (bare-metal Linux OBI benchmark, live Calico `NetworkPolicy` packet-drop probe, and live MinIO/S3 Pyroscope validation).

---

## 2. Current Repository & Runtime Baseline

| Dimension | Verified State |
|---|---|
| **Git Branch & Base Commit** | `main` @ `b780b9d` |
| **Working Tree State** | `110` uncommitted entries from Phases 5–12D (preserved untouched) |
| **Backend Stack** | Java `21`, Spring Boot `4.2.0` (`backend/pom.xml`, version `0.1.0-SNAPSHOT`), Spring Security, Flyway, ShedLock, PostgreSQL, ClickHouse HTTP client |
| **Frontend Stack** | React `18.3.1`, TypeScript `5.6.3`, Vite `5.4.11`, Ant Design `5.22.5`, `@tanstack/react-query` `5.62.7`, `uplot` `1.6.32`, `cytoscape` `3.35.1`, `react-grid-layout` `3.0.0` (`frontend/package.json`) |
| **Java Agent** | Byte Buddy + OpenTelemetry Java Agent extensions + `pyroscope-java` / `async-profiler` (`agent/` independent Maven build) |
| **Telemetry & Profiling Pipeline** | Envoy (`ext_authz`) -> OpenTelemetry Collector Contrib (two-tier head + tail sampling, `file_storage` bbolt persistence) -> ClickHouse; Grafana Pyroscope (`2.1.2`); OBI (`otel/ebpf-instrument:v1.0.0`) |
| **Packaging & Ops** | Docker Compose (`infra/`), Kubernetes Helm chart (`deploy/helm/pulsetrace/`), Prometheus Alertmanager, PostgreSQL/ClickHouse/Pyroscope backup & restore scripts |
| **Planning-Only Compliance** | Zero source, schema, Helm, Docker, or agent files modified during Phase 13 planning |

---

## 3. Summary of Completed PulseTrace Capabilities (Phases 0–12)

| Phase(s) | Capabilities Delivered |
|---|---|
| **0–1** | Architecture ADRs, OpenAPI/OTLP contracts, PostgreSQL control plane, Application/Environment registration, API key auth, Admin auth |
| **2** | Independent Java Agent (`pulsetrace-javaagent`), REST heartbeat & `ETag` dynamic config polling, JDBC/HikariCP/Tomcat instrumentation, JVM GC/Memory/Thread diagnostics, Spring Boot 4.x modernization |
| **3–4** | Envoy `ext_authz` + OTLP Gateway (`4317`/`4318`), ClickHouse spans/metrics tables, Trace Waterfall + Flame Graph, Error Grouping & Culprit Investigation, Service Inventory with Day-before comparison, App-only AppCDS guide |
| **5** | Two-tier hybrid sampling (agent head + Collector trace-ID-aware tail sampling), ClickHouse RED & error materialized rollups |
| **6–7** | Dynamic Service Topology (Cytoscape), Custom Dashboards & Query Builder (`uplot`, `react-grid-layout`), Threshold & Dynamic Baseline Alerting, Alertmanager routing, Causal RCA engine |
| **8–8R** | Host Infrastructure Monitoring, Log Ingestion & Trace Correlation, Browser RUM (`web-vitals`), Security Hardening (rate-limit bucket protection, non-root Collector, tenant isolation, RUM PII scrubbing) |
| **9** | First-class JVM Diagnostics UI, Polyglot OTel Onboarding, Independent DBM (PostgreSQL, MySQL, MariaDB, Redis) + opt-in PostgreSQL SQLCommenter, Synthetic Monitoring (HTTP/API & Playwright) with SSRF protection |
| **10A–10B** | Internal OTLP/Alertmanager shared-secret auth, Audit Viewer, Prometheus self-observability, Backup/Restore verification, Multi-user RBAC, OIDC SSO (`iss`+`sub`), `TenantContext`, ShedLock, Synthetic OTLP root spans, k6 & failure injection |
| **11A–11B** | Kubernetes Helm chart + ClickHouse HA (`ReplicatedReplacingMergeTree`), isolated analytical query pools, SLOs/SLIs, Error Budgets, multi-window burn-rate alerts, Deployment Markers & Release Regression Correlation |
| **12A–12D** | Grafana Pyroscope Continuous Profiling + `ProfilingQueryAdapter`, OBI eBPF zero-code instrumentation (`DaemonSet`, Docker, systemd), Trace/Deployment/SLO/RCA profiling correlation UI, `kind`+Calico & Java/OBI hardening |

---

## 4. Outstanding Phase 12D Qualifications & Operational Readiness Assessment

Per [phase-12D-report.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/phase-12D/phase-12D-report.md), Phase 12D closed with **PASS WITH QUALIFICATIONS**. The following three gaps remain open and must be tracked into Phase 13 closure:

1. **Native Bare-Metal / Cloud Linux OBI Performance Benchmark (`NOT VERIFIED`):**
   - *Gap:* Phase 12D benchmarks ran inside macOS Docker Desktop `6.10.14-linuxkit` VM (`4.68%` OBI CPU after excluding `dockerd`/`docker-proxy`/`containerd`, p95 `+12.3%`, RSS `653.9 MiB`). Formal `<2%` CPU / `<2%` p95 latency certification on bare-metal or cloud Linux has not been executed.
2. **Live Calico `NetworkPolicy` Packet-Drop Verification (`PASS WITH QUALIFICATIONS`):**
   - *Gap:* `pulsetrace-obi-isolation` applied cleanly in `kind` + Calico `v3.29.1`, and `helm lint` passed, but the ephemeral `obi-net-probe` pod timed out before executing `nc` egress/ingress block checks.
3. **Live S3 / MinIO Pyroscope Storage Integration (`PASS` on Helm/lint, live S3 run pending):**
   - *Gap:* Helm S3 secret wiring (`PYROSCOPE_S3_ACCESS_KEY_ID`, `PYROSCOPE_S3_SECRET_ACCESS_KEY`, `-config.expand-env=true`) is implemented and linted, and local `filesystem` backup/restore passed (`1s`), but live end-to-end execution against MinIO/S3 has not been recorded.

---

## 5. Competitive APM & Observability Gap Assessment

Comparison of PulseTrace (post-Phase 12D) against leading commercial and open-source platforms across 20 enterprise capabilities:

| Capability | PulseTrace (P12D) | Datadog | Dynatrace | New Relic | AppDynamics | Instana | Splunk Obs | Elastic APM | SkyWalking | SigNoz |
|---|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|
| OTLP Native Ingestion | Yes | Yes | Yes | Yes | Partial | Yes | Yes | Yes | Yes | Yes |
| Java Agent + Bytecode | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | OTel |
| eBPF Zero-Code (HTTP/gRPC/SQL) | Yes (OBI) | Yes | Yes | Yes | No | Partial | Partial | Partial | Yes (Rover) | No |
| Continuous Profiling | Yes (Pyroscope) | Yes | Yes | Yes | No | Yes | Yes | Yes | Yes | No |
| Tail Sampling + Trace Routing | Yes | Yes | Yes | Yes | No | Yes | Yes | Yes | Yes | Yes |
| Dynamic Service Topology | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes |
| SLOs / Error Budgets / Burn Rate | Yes | Yes | Yes | Yes | Partial | Yes | Yes | Yes | No | No |
| Deployment / Release Correlation | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Partial | Partial |
| Causal RCA Engine | Yes | Yes | Yes (Davis) | Yes | Yes | Yes | Yes | Partial | Partial | No |
| Synthetics (API + Browser) | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | No | No |
| Browser RUM + Web Vitals | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | No |
| DBM: PG / MySQL / Redis | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Partial | Yes | Partial |
| **DBM: Oracle / SQL Server / Mongo** | **No (P13)** | Yes | Yes | Yes | Yes | Yes | Yes | Partial | Partial | Partial |
| **DB Explain / Lock-Chain Correlation** | **Partial (P13)** | Yes | Yes | Yes | Yes | Yes | Partial | Partial | Partial | No |
| **OpAMP Fleet Management** | **No (P13)** | Fleet | OneAgent | Fleet | Controller | Agent | OTel | Fleet | OAP | **Yes (:4320)** |
| **SAML 2.0 Enterprise SSO** | **No (P13)** | Yes | Yes | Yes | Yes | Yes | Yes | Yes | No | Yes |
| **SCIM 2.0 User/Group Provisioning** | **No (P13)** | Yes | Yes | Yes | Yes | Yes | Yes | Partial | No | No |
| OIDC SSO + RBAC | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Partial | Yes |
| Kubernetes Helm + HA Storage | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes |
| Streaming / AI-LLM Observability | Deferred | Yes | Yes | Yes | Partial | Yes | Yes | Yes | Partial | Partial |

**Key Takeaway:** PulseTrace already matches or exceeds open-source peers (SigNoz, SkyWalking) on SLOs, synthetics, profiling correlation, and eBPF. The highest-leverage enterprise gaps remaining are **OpAMP fleet management**, **Oracle/SQL Server/MongoDB DBM**, and **SAML 2.0 + SCIM 2.0**.

---

## 6. OpAMP & Agent Fleet Management Architecture & Implementation Plan (13A / 13D)

### 6.1 Current State & Gap
Currently, [AgentService.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/AgentService.java) manages only `pulsetrace-javaagent` via HTTP REST heartbeats (`90s` online / `5m` stale threshold) and `ETag` / `If-None-Match` configuration polling (`AgentConfigurationEntity`). OpenTelemetry Collectors (gateway, tail, DBM) and OBI DaemonSets have no centralized fleet control plane, remote config push, or live capability/effective-config reporting.

### 6.2 Recommended Architecture (Per Architecture Evolution Policy)
There is no official Java OpAMP server SDK; the canonical upstream implementation is **`open-telemetry/opamp-go`**. Per [architecture-evolution-policy.md](file:///Users/shivam/Desktop/APM_Tool/docs/architecture-evolution-policy.md) ("do not lock every component into Java/Spring Boot"):

- **Introduce `pulsetrace-opamp-server` (Go service using `open-telemetry/opamp-go`):**
  - Exposes WebSocket + HTTP OpAMP endpoint (default `:4320`, behind Envoy/TLS + `X-APM-API-Key` / mTLS tenant attribution).
  - Manages **OTel Collectors** (via `opampsupervisor` for full config push, restart, and package/binary lifecycle, and `opampextension` for read-only status/effective-config/own-telemetry health) and **OBI** instances wrapped by `opampsupervisor` or OpAMP-capable OTel sidecars.
  - **Shared Control-Plane State:** Reads/writes fleet desired configs, config hashes, rollout status, and instance capabilities in PostgreSQL (`agent_instances`, `agent_configurations`, plus new `fleet_rollouts` / `opamp_agent_state` tables) or via authenticated internal REST calls to `apm-control-plane`.
- **Preserve REST/ETag for `pulsetrace-javaagent`:**
  - Keep existing zero-dependency HTTP `ETag` polling for `pulsetrace-javaagent` (already hot-reloading `samplingRate`, `slowRequestThresholdMs`, `sqlCommenterEnabled`) rather than adding a WebSocket client to the Java agent, while unifying both Java agents and OpAMP agents in the same Fleet Management UI and PostgreSQL inventory.
- **Fleet Rollout Safety (13D):**
  - Canary/percentage rollout waves (`10% -> 50% -> 100%`), schema validation before push, automatic rollback on Collector `opampsupervisor` health-check failure, and full `AuditService` logging on every config mutation.

---

## 7. Extended Database Monitoring (Oracle, SQL Server, MongoDB) Architecture & Implementation Plan (13B)

### 7.1 Current State & Architectural Defect
- [DbmTargetService.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/DbmTargetService.java) stores dynamic multi-tenant targets in PostgreSQL (`DbTargetEntity`) with AES-GCM encrypted credentials (`NotificationSecretCrypto`), executing ShedLock-coordinated scrapes on a 4-thread `apm-dbm-scraper` pool (`5s` timeout) into `ClickHouseDbmService`.
- Meanwhile, [otel-collector-dbm-configmap.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/otel-collector-dbm-configmap.yaml) runs a static single-tenant `postgresql` receiver hardcoded to `00000000-0000-0000-0000-000000000001`.

### 7.2 Dual-Path Extended DBM Design
1. **Dynamic Multi-Tenant Control-Plane Scraping (`DbmTargetService` extensions) + Optional OpAMP-Managed Collector Pipelines:**
   - **Oracle DB (`oracledbreceiver` / `ojdbc11`):**
     - Collect `V_$SESSION`, `V_$SYSSTAT`, `V_$RESOURCE_LIMIT`, `DBA_TABLESPACES`, `DBA_DATA_FILES`, and top wait events / `V_$SQLSTATS` (normalized via `DbmSqlNormalizer`).
     - **Oracle Trace Correlation:** Preserve the closed architecture decision—use **`DBMS_SESSION` / `DBMS_APPLICATION_INFO` (`CLIENT_IDENTIFIER`, `MODULE`, `ACTION`, `ECID` / `OCSID`)** in the Java agent rather than dynamic SQL comments, preserving Oracle shared-pool cursor caching.
   - **Microsoft SQL Server (`sqlserverreceiver` / `mssql-jdbc`):**
     - Requires least-privilege `VIEW SERVER STATE`, `VIEW ANY DATABASE`, `VIEW ANY DEFINITION`, `VIEW ANY PERFORMANCE` (or `VIEW SERVER PERFORMANCE STATE` on SQL 2022+).
     - Collect `sys.dm_exec_query_stats`, `sys.dm_os_wait_stats`, `sys.dm_tran_locks` / blocked processes, `sqlserver.database.io`, `sqlserver.database.latency`, `sqlserver.lock.wait.rate`, `sqlserver.processes.blocked`.
   - **MongoDB (`mongodbreceiver` / `mongodb-driver-sync`):**
     - Requires `clusterMonitor` + `readAnyDatabase`.
     - Collect `serverStatus` (opcounters, WiredTiger cache/tickets, connections), `dbStats`, `replSetGetStatus` (replication lag, member state), and `$currentOp` / `system.profile` slow operations (normalized by `DbmSqlNormalizer` with PII/literal redaction).
2. **Fix Single-Tenant `otel-collector-dbm` Limitation:**
   - Route `otel-collector-dbm` metrics through Envoy/OTLP tenant authentication (`X-APM-API-Key`) or OpAMP-provisioned per-tenant pipelines so Kubernetes Helm DBM deployments are genuinely multi-tenant rather than hardcoded to the default tenant UUID.
3. **Resource & Driver Isolation:**
   - Isolate DBM scraper thread pools per engine (`oracle`, `sqlserver`, `mongodb`) with strict `5s` query/connect timeouts and circuit breakers so a hung Oracle/SQL Server instance cannot starve PostgreSQL/Redis scrapes or control-plane threads.

---

## 8. Enterprise Identity & Provisioning (SAML 2.0 + SCIM 2.0) Architecture & Implementation Plan (13C)

### 8.1 Current State
[UserEntity.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/domain/UserEntity.java) already includes `tenantId`, `username`, `email`, `displayName`, `passwordHash`, `authProvider`, `externalIssuer`, `externalSubject`, `status`, `authVersion`, and `@ManyToMany Set<RoleEntity> roles`. OIDC SSO (`PulseTraceOidcUserService`) is live.

### 8.2 SAML 2.0 Service Provider Design
- **Library:** `org.springframework.security:spring-security-saml2-service-provider` (OpenSAML 5, native to Spring Security 7 / Spring Boot 4.2.0).
- **Capabilities:**
  - Per-tenant SAML IdP registration (`RelyingPartyRegistrationRepository` backed by PostgreSQL `saml_identity_providers` table: IdP entity ID, SSO URL, X.509 signing certificate, SP assertion consumer service URL, attribute mappings, optional SP signing/encryption keys).
  - Map SAML `NameID` + `issuer` onto `UserEntity.externalIssuer` + `externalSubject` (`authProvider = "SAML2"`), preventing cross-provider account takeover.
  - Group/role claim mapping to PulseTrace `RoleEntity` (`ADMIN`, `OPERATOR`, `VIEWER`), JIT user provisioning (configurable per tenant), and `AuditService` events for login, JIT creation, and signature/assertion failures.

### 8.3 SCIM 2.0 Provisioning Design
- **Library / Approach:** **Apache SCIMple** (`org.apache.directory.scimple:scim-spring-boot-starter`) or lightweight Spring MVC RFC 7643/7644 `/scim/v2/{Users,Groups,ServiceProviderConfig,Schemas}` adapter backed directly by `UserManagementService` & `RoleRepository`.
- **Security & Semantics:**
  - Dedicated tenant-scoped SCIM Bearer tokens (`scim_tokens` table, SHA-256 hashed at rest, rotatable in Admin UI, separate from user JWT/session and agent `X-APM-API-Key`).
  - Support `POST /scim/v2/Users`, `GET` (with `filter=userName eq ...`), `PUT`, `PATCH` (including `active: false` -> `UserEntity.status = DISABLED` + increment `authVersion` to immediately invalidate active sessions), and `Groups` -> `RoleEntity` membership sync.

---

## 9. Advanced Database Investigation & Query Correlation Plan (13B / 13D)

To match Datadog DBM and Dynatrace database diagnostics:
1. **Cross-Signal Correlation:** Link normalized SQL/command digests (`query_hash`) across ClickHouse `dbm_samples`, distributed `spans` (`db.statement`, `db.system`), `RcaAnalysisService`, `SloService`, and `DeploymentMarkerService` so users can jump from a slow endpoint span or deployment regression directly to the offending SQL digest, wait event, or blocking lock chain.
2. **Wait-State & Blocking-Session Graph:** Surface Oracle `V_$SESSION` blocking chains, SQL Server `sys.dm_tran_locks` / `blocked_by`, and PostgreSQL `pg_stat_activity` wait events in a unified DB Investigation UI view.
3. **Opt-In Safe Explain Plans:** Gate `EXPLAIN` (never `EXPLAIN ANALYZE` in production) behind an explicit per-target opt-in flag, `ADMIN`/`OPERATOR` RBAC permission, parameterized/normalized SQL validation, and `AuditService` logging.

---

## 10. Open-Source Reuse & Integration Strategy

| Capability | Selected Open-Source Project | Integration Strategy |
|---|---|---|
| **OpAMP Control Plane** | `open-telemetry/opamp-go` | Build lightweight Go `pulsetrace-opamp-server` using official `server` package + WebSocket/HTTP transport |
| **Collector Fleet Agent** | `opentelemetry-collector-contrib` (`opampsupervisor`, `opampextension`) | Standardize Collector/OBI fleet management on upstream supervisor & extension |
| **Oracle / SQL Server / MongoDB** | `opentelemetry-collector-contrib` (`oracledbreceiver`, `sqlserverreceiver`, `mongodbreceiver`) + official JDBC/Mongo drivers (`ojdbc11`, `mssql-jdbc`, `mongodb-driver-sync`) | Reuse receiver metric semantics/schemas and official drivers inside isolated `DbmTargetService` / Collector pipelines |
| **SAML 2.0** | `spring-security-saml2-service-provider` (OpenSAML 5) | Native Spring Security `saml2Login` + PostgreSQL `RelyingPartyRegistrationRepository` |
| **SCIM 2.0** | Apache SCIMple (`scim-spring-boot-starter`) or RFC 7643/7644 Spring MVC adapter | Reuse `UserEntity`, `RoleEntity`, `UserManagementService`, and `AuditService` |

---

## 11. Platform Scalability, Multi-Tenancy & Architecture Reassessment

1. **Multi-Language Control-Plane Split (`pulsetrace-opamp-server`):** Maintaining WebSocket connections for thousands of Collectors/OBI agents in Go (`opamp-go`) avoids JVM thread/heap pressure in `apm-control-plane` and aligns with `architecture-evolution-policy.md`.
2. **DBM Scraper Scaling:** As target count grows across PostgreSQL, MySQL, Redis, Oracle, SQL Server, and MongoDB, ShedLock-coordinated single-node scraping (`4` threads) will become a bottleneck. Phase 13B should partition DBM targets by engine/shard or delegate static/VPC-local scraping to OpAMP-managed `otel-collector-dbm` instances.
3. **Strict Tenant Isolation:** Every new OpAMP agent registration, DBM target/sample, SAML IdP config, and SCIM provisioning token must enforce `TenantContext` and ClickHouse `tenant_id` predicates—eliminating the remaining hardcoded default tenant in `otel-collector-dbm-configmap.yaml`.

---

## 12. Prioritized Phase 13 Milestones

| Milestone | Scope | Key Deliverables |
|---|---|---|
| **13A — OpAMP Fleet Foundation** | Go `pulsetrace-opamp-server`, PostgreSQL fleet state, `opampsupervisor`/`opampextension` wiring for OTel Collectors & OBI, unified Fleet UI | Live WebSocket OpAMP server, Collector remote config push, capability/health reporting, unified Java + OTel Fleet inventory |
| **13B — Extended DBM & Multi-Tenant Pipeline** | Oracle, SQL Server, MongoDB DBM (`DbmTargetService` + Collector receivers), Oracle `DBMS_SESSION` correlation, fix `otel-collector-dbm` single-tenant hardcoding | Multi-engine DBM UI, isolated connection pools, normalized SQL/command digests, ClickHouse DBM schema extensions |
| **13C — Enterprise Identity (SAML 2.0 & SCIM 2.0)** | `spring-security-saml2-service-provider`, per-tenant SAML IdP config UI, SCIM 2.0 `/scim/v2/Users` & `/Groups`, bearer token management | Live SAML SSO + JIT provisioning + SCIM lifecycle sync (`active=false` immediate session revocation) + audit coverage |
| **13D — Fleet Rollouts, Deep DB Investigation & 12D Closure** | Canary/rollback OpAMP config waves, DB wait/lock-chain & trace-to-SQL correlation UI, opt-in safe `EXPLAIN`, Phase 12D closure tests | Staged rollout engine, DB Investigation view, and verified bare-metal OBI / Calico / MinIO S3 evidence |

---

## 13. Cross-Milestone Dependency Map

- **13A -> 13D:** Fleet canary/rollback waves (`13D`) require `pulsetrace-opamp-server` (`13A`).
- **13A -> 13B (partial):** OpAMP-managed multi-tenant `otel-collector-dbm` pipelines (`13B`) benefit from `13A`, though `DbmTargetService` JDBC/driver extensions (`13B`) can proceed independently in parallel.
- **13C:** Independent of `13A`/`13B`; depends only on existing `UserEntity`, `RoleEntity`, `TenantContext`, and `AuditService`.
- **13B -> 13D:** Wait-state / lock-chain & trace-to-SQL correlation UI (`13D`) builds on `13B` Oracle/SQL Server/MongoDB telemetry schemas.

---

## 14. Acceptance Criteria & Verification Strategy

- **13A:** `opamp-go` unit/integration tests; live `otel-collector-contrib` (`opampsupervisor`) connecting to `pulsetrace-opamp-server`, receiving config update, reporting effective config hash, and surviving invalid config rollback; tenant isolation tests.
- **13B:** Testcontainers integration tests against Oracle Free (`gvenzl/oracle-free`), SQL Server (`mcr.microsoft.com/mssql/server`), and MongoDB (`mongo`); verify `DbmSqlNormalizer` literal redaction, `5s` timeout isolation, `OCSID`/`DBMS_SESSION` trace correlation, and multi-tenant ClickHouse isolation.
- **13C:** Live SAML 2.0 IdP verification (local Keycloak SAML realm) covering signature validation, `issuer+sub` binding, replay protection, and role mapping; SCIM 2.0 RFC 7643/7644 CRUD + `active=false` `authVersion` revocation tests.
- **13D:** Canary wave rollout + simulated Collector health-check rollback test; UI Playwright/Vitest verification for Fleet, SAML/SCIM Admin, and DB Investigation; full Phase 12D closure evidence.

---

## 15. Risks, Constraints & Unresolved Decisions

1. **Oracle JDBC / Instant Client Licensing & Container Footprint:** `gvenzl/oracle-free` requires ~2–3 GB RAM in CI/Docker; tests should run in a dedicated DBM integration profile.
2. **SAML XML / OpenSAML 5 Compatibility with Spring Boot 4.2.0:** Verify exact `spring-security-saml2-service-provider` transitive OpenSAML BOM alignment before 13C implementation.
3. **SCIM Implementation Choice:** Decide at 13C kickoff between Apache SCIMple (`scim-spring-boot-starter`, richer RFC compliance) vs. a minimal Spring MVC `/scim/v2` controller (zero extra JAX-RS/Jakarta dependencies on Spring Boot 4.2.0).
4. **Go Runtime Packaging:** Adding `pulsetrace-opamp-server` introduces a Go build stage in Docker/Helm; keep it small, statically linked (`CGO_ENABLED=0`), and optional via Helm `opamp.enabled`.

---

## 16. Deferred Roadmap Items Reassessment

| Item | Current Status | Phase 13 Reassessment |
|---|---|---|
| **OpAMP Agent Fleet Management** | Deferred | **Promote to Planned (Phase 13A/13D)** |
| **Oracle DBM** | Deferred | **Promote to Planned (Phase 13B)** |
| **SQL Server & MongoDB DBM** | Proposed Addition | **Promote to Planned (Phase 13B)** |
| **SAML 2.0 SSO** | Deferred | **Promote to Planned (Phase 13C)** |
| **SCIM 2.0 Provisioning** | New / Enterprise Gap | **Promote to Planned (Phase 13C)** |
| **Kafka Ingestion Buffering** | Deferred | **Keep Deferred (Phase 14+)** — current two-tier Collector + `file_storage` bbolt handles target dev/mid-scale throughput without Kafka operational overhead |
| **AI / LLM Observability (GenAI semantic conventions)** | Deferred | **Keep Deferred (Phase 14)** — prioritize enterprise identity, fleet management, and core DB parity first |
| **Serverless / AWS Lambda Extension** | Deferred | **Keep Deferred (Phase 14+)** |

---

## 17. Phase 12 Operational Closure Action Plan

Execute as part of **13D** (or pre-Phase 13 release gate):
1. **Bare-Metal / Cloud Linux OBI Benchmark:** Provision an x86_64 Linux VM/host (kernel `>= 5.15` with BTF), run the 3-run `go_app -> node_app` workload, and verify `<2%` OBI CPU and `<2%` p95 latency overhead.
2. **Calico `NetworkPolicy` Packet-Drop Probe:** Run a `kind` + Calico cluster with a pre-warmed `curl`/`nc` probe pod (`pulsetrace-obi-isolation`) and capture explicit connection-refused/timeout evidence for disallowed egress/ingress.
3. **Live MinIO/S3 Pyroscope Verification:** Start local MinIO in Docker Compose/Helm, configure `PYROSCOPE_S3_ACCESS_KEY_ID` / `PYROSCOPE_S3_SECRET_ACCESS_KEY`, ingest profiles, restart Pyroscope, and verify query continuity + S3 bucket backup/restore.

---

## 18. Final Readiness Recommendation

**Recommendation: APPROVE Phase 13 Planning Baseline and Authorize Sequential Execution (`13A -> 13B -> 13C -> 13D`).**

PulseTrace has a mature, well-tested Phase 0–12D foundation (`73/73` backend tests, `12/12` agent tests). Executing Phase 13 in four focused milestones—starting with OpAMP fleet control (`13A`), multi-tenant Oracle/SQL Server/MongoDB DBM (`13B`), SAML 2.0 + SCIM 2.0 (`13C`), and fleet rollouts/DB investigation/12D closure (`13D`)—closes the remaining enterprise adoption gaps without destabilizing the existing OTLP/ClickHouse/Pyroscope/OBI architecture.
