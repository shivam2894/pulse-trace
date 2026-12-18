# Phase 1 Planning & Dependency Assessment — Core APM Platform Foundation & Application Registration

**Phase:** Phase 1 (Core APM Platform Foundation & Application Registration)  
**Date:** December 16, 2026  
**Disposition:** **PASS** *(All Milestones M1–M5 Implemented & Verified)*  
**Authoritative Baseline:**
- [final-research-report.md](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/final-research-report.md)
- [phase-0-report.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/phase-0/phase-0-report.md)
- [unified-feature-inventory.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/unified-feature-inventory.md)

---

## 1. Phase 1 Objectives and Scope

Phase 1 delivers the **Core APM Control-Plane Foundation, Application/Environment Registration, API Key Security, Agent Instance Registry, Central Agent Configuration, and Frontend Console Shell** for **PulseTrace APM**.

### Confirmed In-Scope Capabilities
1. **Application & Environment Management:** Register, list, view details, update, and archive/delete applications; register environments and associate applications with environments; enforce `service_name` identity conventions.
2. **API Key Management:** Cryptographically secure key generation (`SecureRandom`), one-time plaintext display (`rawKey`), SHA-256 hash-only persistence, application + environment scoping, listing (masked by `keyPrefix`), revocation, and `X-APM-API-Key` authentication.
3. **Agent Instance Registry:** Upsert agent instance registration and heartbeat (`last_heartbeat_at`, `host_name`, `agent_version`, `runtime_version`), list instances per application/environment, and compute availability status (`ONLINE` / `STALE` / `OFFLINE`) to handle duplicate or stale registrations.
4. **Central Agent Configuration:** Store, validate, and update per-application/environment JSONB configurations with versioned `ETag`, conditional polling (`If-None-Match` → `304 Not Modified`), and `Cache-Control: max-age=30, must-revalidate`.
5. **Frontend Foundation (React 18 + TypeScript + Vite):** Scaffold the PulseTrace console shell with top-level navigation preserving the **4 first-class product sections** (*Application Service Inventory*, *Trace Investigation*, *Error Investigation*, *JVM & Pool Diagnostics*) as top-level routes (with Phase 2–4 observability views clearly marked as upcoming/empty states) and implement the **Applications / Onboarding / API Keys / Agent Instances / Agent Config** management workflows.

### Explicitly Out of Scope (Deferred to Phase 2+)
- Java `-javaagent` bytecode instrumentation and JVM metrics emission (Phase 2).
- Live OTLP trace/metric/log ingestion and processing pipelines (Phase 3–5).
- Alerting, anomaly detection, topology maps, and full enterprise OIDC/SAML RBAC (Phase 6–10).

---

## 2. Existing Phase 0 Foundation Assessment

Direct inspection of Phase 0 code, schemas, and contracts confirms:
- **Repository & Git Baseline:** Initialized on `main` (`b780b9d`), tracking `origin` at `https://github.com/shivam2894/pulse-trace.git`, working tree clean, 49 files.
- **Usable Without Modification:**
  - `backend/` 6-module Maven structure (`apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`, `apm-server`) compiling on Java 21 / Spring Boot 3.3.5.
  - `IngestionIsolationConfig` (`telemetryIngestionExecutor` isolated from Tomcat control-plane threads).
  - `infra/docker-compose.yml` (`postgres:16-alpine` + `clickhouse/clickhouse-server:25.12.5`) and `infra/clickhouse/migrations/001_init_telemetry.sql`.
  - `contracts/otlp/otlp-ingestion-contract.yaml`.
- **Gaps Identified in Phase 0 Deliverables (Require Extension in Phase 1):**
  1. **PostgreSQL `V1__init_control_plane.sql`:**
     - `api_keys` lacks `environment_id` (nullable/optional scoping), `revoked_at`, and `expires_at`.
     - `applications` lacks `status` (`ACTIVE` / `ARCHIVED`) for lifecycle management.
     - No seeded default `tenants` row (needed for single-tenant Phase 1 before Phase 10 multi-tenancy).
     - No `audit_events` table for recording sensitive control-plane mutations (key creation/revocation, config updates, app archival).
  2. **OpenAPI `contracts/openapi/control-plane-v1.yaml`:**
     - Missing `GET /applications/{applicationId}`, `PATCH /applications/{applicationId}`, `DELETE /applications/{applicationId}` (archive).
     - Missing `GET /environments` & `POST /environments` + `POST /applications/{applicationId}/environments`.
     - Missing `GET /applications/{applicationId}/api-keys` (masked listing) and `POST /api-keys/{keyId}/revoke`.
     - Missing `GET /applications/{applicationId}/agents` (instance list + `ONLINE`/`STALE`/`OFFLINE` status).
     - Missing `PUT /applications/{applicationId}/environments/{environment}/config` (operator config update).

---

## 3. Feature-by-Feature Implementation Plan

| Feature Area | Planned Behavior | Phase 0 Schema / Contract Impact |
|---|---|---|
| **A. Applications & Environments** | CRUD for applications (`name`, `serviceName`, `language`, `status`), environment creation (`default`, `staging`, `prod`), and M:N `application_environments` association. | Add `status` to `applications`; seed default tenant; add `/applications/{id}` and `/environments` endpoints. |
| **B. API Key Management** | Generate `pt_<8-char-prefix>_<32-byte-base64url>` using `java.security.SecureRandom`; store `SHA-256` hex in `api_keys.key_hash`; return `rawKey` once on creation; support `environment_id` scoping, listing by prefix, and revocation. | Add `environment_id`, `revoked_at`, `expires_at` to `api_keys`; add `GET .../api-keys` and `POST /api-keys/{id}/revoke`. |
| **C. Agent Instance Registry** | `POST /agents/heartbeat` authenticates via `X-APM-API-Key`, upserts `agent_instances` on `(application_id, environment_id, instance_id)` (`ON CONFLICT DO UPDATE`), updates `last_heartbeat_at`; `GET .../agents` computes `ONLINE` (<90s), `STALE` (90s–5m), `OFFLINE` (>5m). | Existing `agent_instances` unique constraint already prevents duplicate registrations; add `GET .../agents`. |
| **D. Central Agent Config** | `GET /agents/config?serviceName=...&environment=...` authenticates via `X-APM-API-Key`, returns `ETag: "<version_etag>"` and `Cache-Control: max-age=30, must-revalidate`, or `304 Not Modified` on `If-None-Match` match. `PUT` updates `config_json` and generates a new SHA-256 `version_etag`. | Existing `agent_configurations` table is sufficient; add `PUT` endpoint to OpenAPI contract. |
| **E. Frontend Console Shell** | Vite + React 18 + TypeScript + Ant Design 5 shell with persistent sidebar featuring the **4 first-class sections** + **Applications** management (create app, link environments, issue/revoke API keys, view agent instances, edit agent config JSON/form). | New `frontend/` Vite app (separate from `backend/`); consumes `/api/v1/*` via typed OpenAPI client. |

---

## 4. Open-Source Repository Investigation

We inspected our cloned repositories and evaluated Java 21 / Spring Boot 3.3.5 and React libraries:

1. **Spring Boot 3.3.5 / Spring Web MVC / Spring Data JPA / Flyway (Apache-2.0):**
   - Already present in `backend/pom.xml`. Spring Web MVC natively supports `ResponseEntity.ok().eTag(etag).cacheControl(...)` and `ServletWebRequest.checkNotModified(etag)` for `If-None-Match` → `304`.
2. **Spring Security 6 (`OncePerRequestFilter`, Apache-2.0):**
   - Standard servlet filter chain (`SecurityFilterChain`) for stateless `X-APM-API-Key` authentication on `/api/v1/agents/**`, isolating agent endpoints from future user/UI auth.
3. **API-Key Auth Reference — SigNoz (`signoz/pkg/identn/apikeyidentn/provider.go`, MIT):**
   - Inspected `provider.go`: uses `Pre()` header extraction, `GetIdentity()` resolution, and `singleflight.Group` in `Post()` to debounce `last_observed_at` DB writes so high-frequency requests do not saturate the metadata DB. We will adopt a debounced async `last_used_at` update pattern in Java.
4. **Central Config & ETag Reference — Elastic APM Server (`elastic-apm-server/internal/beater/api/config/agent/handler.go`, Apache-2.0):**
   - Inspected `handler.go`: sets `Cache-Control: max-age=<N>, must-revalidate`, quotes `ETag`, authorizes `ActionAgentConfig` against the requested `serviceName`, and returns `max-age=300` on errors to enforce agent backoff. We will adopt this exact HTTP caching & authorization contract.
5. **OpenTelemetry OpAMP (`open-telemetry/opamp-java`, Apache-2.0):**
   - **Investigated & Rejected for Phase 1:** `open-telemetry/opamp-java` is **archived / read-only** due to lack of maintainers. Using an archived protocol library in our Spring Boot 3 control plane creates maintenance risk. REST + `ETag` polling is simpler, stateless, and proven by Elastic APM Server. (`opamp-go` remains an option in `Future` for OTel Collector fleets.)
6. **Rate Limiting — Bucket4j (`com.bucket4j:bucket4j_jdk17-core:8.19.0`, Apache-2.0):**
   - Actively maintained, Java 21 + Spring Boot 3 compatible token-bucket rate limiter. Ideal for protecting `/api/v1/agents/heartbeat` and `/api/v1/agents/config` per API key / IP without reinventing rate limiting.
7. **Frontend — React 18 + TypeScript + Vite + Ant Design (`antd` v5, MIT) + `@tanstack/react-query` (MIT) + `orval` (MIT):**
   - Matches SigNoz's proven stack (`antd` 5, `react-query`, `orval` OpenAPI-to-TypeScript client generation, `react-router-dom` v6+).

---

## 5. Reuse Decisions and License Assessments

| Capability | Selected Component | License | Strategy | Rationale |
|---|---|---|---|---|
| **Web / REST / Validation** | Spring Boot Web MVC + `spring-boot-starter-validation` | Apache-2.0 | **Direct Reuse** | Built-in Jakarta Bean Validation + RFC-compliant `ETag`/`If-None-Match` (`checkNotModified`). |
| **Persistence & Migrations** | Spring Data JPA + Flyway + PostgreSQL JDBC | Apache-2.0 / BSD-2 | **Direct Reuse** | Already wired in `apm-storage`; avoids raw JDBC boilerplate. |
| **API Key Auth Filter** | Spring Security (`OncePerRequestFilter`) | Apache-2.0 | **Extend** | Standard `SecurityFilterChain` + custom SHA-256 lookup filter (clean-room, inspired by SigNoz `apikeyidentn`). |
| **Secure Random Key Gen** | JDK `java.security.SecureRandom` + `MessageDigest` (`SHA-256`) | GPLv2+CE (JDK) | **Direct Reuse** | Standard Java crypto; zero external dependencies. |
| **Rate Limiting** | `com.bucket4j:bucket4j_jdk17-core:8.19.0` | Apache-2.0 | **Direct Reuse** | Mature token-bucket rate limiter; prevents reinventing sliding/token windows. |
| **Agent Config Polling** | Spring Web MVC `ETag` + JSONB | Apache-2.0 | **Custom Build** | `opamp-java` is archived; REST `ETag` matches Elastic APM Server and requires no WebSocket state. |
| **Frontend Shell & Client** | React 18 + Vite + `antd` 5 + `@tanstack/react-query` + `orval` | MIT | **Direct Reuse** + **Custom Build** (UI) | Generates typed hooks directly from `control-plane-v1.yaml`; builds PulseTrace's 4-section navigation. |

---

## 6. Required Architecture and Schema Changes

1. **New Flyway Migration (`V2__phase1_control_plane_extensions.sql`):**
   - Seed default tenant (`00000000-0000-0000-0000-000000000001`, slug `default`, name `Default Organization`) and default environment (`default`).
   - `ALTER TABLE applications ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE';`
   - `ALTER TABLE api_keys ADD COLUMN environment_id UUID REFERENCES environments(id) ON DELETE SET NULL, ADD COLUMN revoked_at TIMESTAMPTZ, ADD COLUMN expires_at TIMESTAMPTZ;`
   - `CREATE TABLE audit_events (id UUID PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id UUID NOT NULL, action VARCHAR(64) NOT NULL, resource_type VARCHAR(64) NOT NULL, resource_id UUID, actor VARCHAR(120) NOT NULL, details_json JSONB, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW());`
2. **OpenAPI Contract Expansion (`contracts/openapi/control-plane-v1.yaml`):**
   - Add `GET/PATCH/DELETE /applications/{applicationId}`, `GET/POST /environments`, `GET .../api-keys`, `POST /api-keys/{keyId}/revoke`, `GET .../agents`, and `PUT .../config`.
3. **Module Boundaries Preserved:**
   - All Phase 1 controllers, services, JPA entities, and security filters live inside `apm-control-plane` (with shared DTOs/exceptions in `apm-shared`). `apm-telemetry-ingestion` remains untouched and isolated.

---

## 7. API Design and Frontend Plan

### Backend API Design (`/api/v1`)
- **Management Endpoints** (used by Frontend Console): `/applications`, `/applications/{id}`, `/environments`, `/applications/{id}/api-keys`, `/api-keys/{keyId}/revoke`, `/applications/{id}/agents`, `/applications/{id}/environments/{env}/config`.
- **Agent Endpoints** (protected by `X-APM-API-Key` + Bucket4j): `POST /agents/heartbeat`, `GET /agents/config` (`If-None-Match` / `ETag`).
- **Global Error Handler:** `@RestControllerAdvice` returning `ApiErrorResponse` (`timestamp`, `status`, `error`, `code`, `message`, `path`, `fieldErrors`).

### Frontend Plan (`frontend/`)
- **Top-Level Navigation (Preserving the 4 First-Class Sections):**
  1. **Service Inventory** (`/services`) — Phase 1 shows registered applications + onboarding CTA; Phase 3+ adds live latency/throughput/error sparklines.
  2. **Trace Investigation** (`/traces`) — Shell route with Phase 3 placeholder state.
  3. **Error Investigation** (`/errors`) — Shell route with Phase 3 placeholder state.
  4. **JVM & Pool Diagnostics** (`/jvm`) — Shell route with Phase 2 placeholder state.
  5. **Applications & Settings** (`/applications`, `/applications/:id`) — **Fully implemented in Phase 1**: register/edit/archive apps, associate environments, generate & copy one-time API keys, revoke keys, inspect live/stale agent instances, and edit central agent configuration.

---

## 8. Security and Reliability Approach

1. **API Key Generation & Storage:** `256-bit` entropy via `SecureRandom`, prefixed `pt_<8-char>_<token>`. Plaintext `rawKey` is returned **only once** in `CreateApiKeyResponse` and never logged or persisted; PostgreSQL stores only `SHA-256` hex (`key_hash`).
2. **Authentication Boundary:** `ApiKeyAuthenticationFilter` (`OncePerRequestFilter`) validates `X-APM-API-Key` on `/api/v1/agents/**`, checking `status = 'ACTIVE'`, `revoked_at IS NULL`, and `expires_at IS NULL OR expires_at > NOW()`. Constant-time comparison or indexed `SHA-256` lookup; failures return `401 Unauthorized` with `ApiErrorResponse`.
3. **Scope Enforcement:** An API key bound to `application_id` (and optionally `environment_id`) can only submit heartbeats or fetch config for its own `serviceName`/`environment` (`403 Forbidden` on mismatch).
4. **Rate Limiting & Debouncing:** Bucket4j limits `/agents/heartbeat` and `/agents/config` per key/IP (`429 Too Many Requests` + `Retry-After`). `api_keys.last_used_at` updates are debounced (e.g., max once per 60s per key) to prevent write amplification.
5. **Auditability:** All key creations/revocations, app archives, and config updates write to `audit_events`.
6. **Deferred to Phase 10:** Full OIDC/SAML SSO, OpenFGA management zones, and multi-tenant billing isolation.

---

## 9. Milestone Sequence and Dependencies

| Milestone | Scope | Modules | Dependencies | Acceptance Criteria |
|---|---|---|---|---|
| **M1: Schema & Domain Foundation** | `V2` Flyway migration, JPA entities, repositories, global `ApiErrorResponse` handler, updated OpenAPI YAML. | `apm-control-plane`, `apm-shared`, `contracts/` | Phase 0 | Flyway migrates cleanly on PostgreSQL 16; repository CRUD tests pass. |
| **M2: Application & Environment APIs** | `POST/GET/PATCH/DELETE /applications`, `GET/POST /environments`, environment association, `audit_events` logging. | `apm-control-plane` | M1 | Duplicate `serviceName` returns `409`; invalid inputs return `400` with `fieldErrors`. |
| **M3: API Key Security & Rate Limiting** | `POST/GET .../api-keys`, `POST /api-keys/{id}/revoke`, `ApiKeyAuthenticationFilter`, Bucket4j interceptor. | `apm-control-plane`, `apm-server` | M2 | `rawKey` returned once; revoked/expired keys return `401`; rate-limit triggers `429`. |
| **M4: Agent Registry & Central Config** | `POST /agents/heartbeat` (upsert), `GET .../agents` (status calculation), `GET /agents/config` (`ETag` / `304`), `PUT .../config`. | `apm-control-plane` | M3 | Duplicate heartbeats upsert cleanly; `If-None-Match` matching returns `304`; scope mismatch returns `403`. |
| **M5: Frontend Console Shell & App Mgmt UI** | Vite + React 18 + `antd` 5 shell with 4 first-class nav sections + Applications/Keys/Agents/Config pages *(can run in parallel with M3–M4 once M1 OpenAPI is finalized)*. | `frontend/` | M1 | End-to-end UI flow: register app → issue key → view agent → update config; component tests pass. |

---

## 10. Testing Strategy and Acceptance Criteria

- **Unit Tests (JUnit 5 + Mockito):** API key prefix/hash generation, `ETag` calculation, heartbeat `ONLINE`/`STALE`/`OFFLINE` status computation, URL/config validation.
- **PostgreSQL Repository & Migration Tests (`@DataJpaTest` / Docker PostgreSQL):** Verify `V1` + `V2` Flyway migrations, unique constraints (`uq_app_tenant_service`, `uq_agent_app_env_inst`), and `ON CONFLICT` heartbeat upserts.
- **Spring Boot Integration & Contract Tests (`@SpringBootTest` + `MockMvc`):**
  - Application CRUD, `409` duplicate `serviceName`, `400` Bean Validation `ApiErrorResponse`.
  - API key one-time `rawKey` display, `GET` masked list, revocation → immediate `401`, cross-app `serviceName` spoof → `403`.
  - `GET /agents/config` returns `200` + `ETag` → repeat with `If-None-Match` returns `304` → `PUT .../config` rotates `ETag` → next poll returns `200`.
  - Bucket4j burst test triggers `429 Too Many Requests`.
- **Frontend Tests (Vitest + React Testing Library):** Navigation renders all 4 first-class sections; App registration form validation; one-time API key modal copy/warning; config editor save.

---

## 11. Risks and Unresolved Decisions

1. **UI Authentication in Phase 1:** Phase 1 focuses on agent API-key auth and local/internal console usage. Should Phase 1 include a minimal local admin login or run unauthenticated on localhost until Phase 10 OIDC/SAML? *(Recommendation: keep UI unauthenticated on localhost in Phase 1 with a clearly documented Phase 10 SSO milestone, or add optional HTTP Basic via env var.)*
2. **Testcontainers vs. Docker Compose PostgreSQL on macOS:** Ensure `@SpringBootTest` integration tests work seamlessly against `infra/docker-compose.yml` (port `5433` when `5432` is occupied) or Testcontainers.
3. **`orval` API Client Generation vs. Hand-Written Fetcher:** Decide at M5 start whether to generate `frontend/src/api/` with `orval` from `control-plane-v1.yaml` (recommended, matches SigNoz).

---

## 12. Phase 1 Definition of Done

- All 5 milestones (M1–M5) implemented and merged on `main` (or feature branch per workflow).
- Flyway `V1` + `V2` migrations pass on a clean PostgreSQL 16 container.
- All backend unit, integration, security, ETag, and rate-limit tests pass (`mvn test`).
- All frontend unit/component tests pass (`npm test` / `npm run build`).
- OpenAPI spec (`control-plane-v1.yaml`) matches implemented endpoints 1:1.
- No Phase 2+ agent bytecode instrumentation or live OTLP trace processing prematurely added.

---

## 13. Final Implementation Disposition & Verification Results

**Final Disposition:** **PASS**

### Milestone Completion Status
| Milestone | Status | Verification Evidence |
|---|---|---|
| **M1: Schema & Domain Foundation** | **PASS** | `V2__phase1_control_plane_extensions.sql` validated by Flyway on PostgreSQL 16.16 (`ddl-auto: validate` passed across 8 JPA entities); `control-plane-v1.yaml` (`1.1.0`) YAML validated; `M1SchemaAndRepositoryTest` (2/2 passed). |
| **M2: Application & Environment APIs** | **PASS** | `AuditService`, `EnvironmentService`/`Controller`, `ApplicationService`/`Controller` implemented; `M2ApplicationEnvironmentTest` (1/1 end-to-end lifecycle test covering CRUD, `409` duplicate `serviceName`, `400` validation `fieldErrors`, environment association, archival, and `audit_events` passed). |
| **M3: API Key Security & Rate Limiting** | **PASS** | Dual `SecurityFilterChain`s (stateless `X-APM-API-Key` for `/api/v1/agents/**` + session/CSRF `CookieCsrfTokenRepository` for admin `/api/v1/**`), `SecureRandom` 256-bit `pt_` keys with `SHA-256` hash-only storage, debounced `last_used_at`, and `Bucket4j` (`8.19.0`) rate limiting; `M3SecurityAndApiKeyTest` (3/3 passed). |
| **M4: Agent Registry & Central Config** | **PASS** | `AgentService` (`ON CONFLICT` idempotent heartbeat upsert, `ONLINE`/`STALE`/`OFFLINE` thresholds), `AgentController` (`ETag` + `If-None-Match` → `304`, `Cache-Control: max-age=30, must-revalidate`, `403` scope enforcement), `AdminAgentController`; `M4AgentRegistryAndConfigTest` (2/2 passed). |
| **M5: Frontend Console & Tests** | **PASS** | React 18 + TypeScript + Vite + Ant Design 5 + TanStack React Query console (`frontend/`) with Admin Login/Logout, the **4 first-class observability routes** (`Service Inventory`, `Trace Investigation`, `Error Investigation`, `JVM & Pool Diagnostics` with honest upcoming-feature states), and full Applications/Environments/API Keys/Agent Instances/Central Config UI; `vitest run` (**3/3 passed**) + `tsc -b && vite build` (**succeeded in 5.46s**). |

### Commands Executed & Actual Results
1. `cd infra && cp -n .env.example .env` (set `POSTGRES_PORT=5433` for local coexistence with host Postgres on `5432`)
2. `cd backend && mvn test` (JDK `21.0.13.1`, `pgtest` profile against `postgres:16-alpine`): **Tests run: 11, Failures: 0, Errors: 0, Skipped: 0** (`Phase0FoundationTest`: 3, `M1SchemaAndRepositoryTest`: 2, `M2ApplicationEnvironmentTest`: 1, `M3SecurityAndApiKeyTest`: 3, `M4AgentRegistryAndConfigTest`: 2) — **BUILD SUCCESS**.
3. `cd frontend && npm test`: **Test Files 1 passed (1), Tests 3 passed (3)** (`AppConsole.test.tsx`).
4. `cd frontend && npm run build`: `tsc -b && vite build` — **3044 modules transformed, built in 5.46s**.

### Administrator Authentication Design & Limitations
- **Design:** Session-based Spring Security `InMemoryUserDetailsManager` backed by `BCryptPasswordEncoder` and environment-configured `APM_ADMIN_USERNAME` / `APM_ADMIN_PASSWORD` (`AdminAuthProperties`). If `APM_ADMIN_PASSWORD` is omitted, an ephemeral 24-char random password is generated at startup (never hardcoded in source). State-changing management requests are protected by `CookieCsrfTokenRepository.withHttpOnlyFalse()`.
- **Limitations:** Single local administrator account only; multi-user IAM, OIDC/SAML SSO, OpenFGA management zones, and multi-tenant isolation remain deferred to **Phase 10**.

### Scope Confirmation
- **No Phase 2+ implementation started:** `apm-telemetry-ingestion` and ClickHouse schemas remain untouched; no Java bytecode agent, live OTLP trace processing, alerting, or dashboards were added.
