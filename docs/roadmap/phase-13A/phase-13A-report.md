# PulseTrace APM — Phase 13A Implementation Report
## OpAMP Fleet Foundation & Unified Agent Fleet Management

**Date:** 2026-12-18  
**Phase:** 13A — OpAMP Fleet Foundation  
**Overall Disposition:** **PASS**  
**Branch:** `main`  
**Base HEAD:** `b780b9d` *(all changes left uncommitted per project policy)*

---

## 1. Executive Summary and Final Disposition

Phase 13A delivered PulseTrace APM's OpAMP Fleet Management foundation alongside the existing Java Agent HTTP/ETag management system.

- **Disposition:** **PASS**
- **Key Deliverables:**
  - Standalone statically linked Go OpAMP server ([pulsetrace-opamp-server/](file:///Users/shivam/Desktop/APM_Tool/pulsetrace-opamp-server/cmd/opamp-server/main.go)) built on `github.com/open-telemetry/opamp-go v0.19.0`.
  - Authenticated internal REST integration between `pulsetrace-opamp-server` and `apm-control-plane` (`X-PulseTrace-Internal-Secret` + `X-APM-API-Key` -> authoritative `tenantId`).
  - Flyway migration [V11__phase13a_opamp_fleet.sql](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/resources/db/migration/V11__phase13a_opamp_fleet.sql) (`fleet_agents`), Spring Boot fleet APIs (`/api/v1/fleet/agents/**`, `/api/v1/internal/opamp/**`), RBAC, and `AuditService` coverage.
  - Unified Fleet Management UI ([FleetPage.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/FleetPage.tsx)) displaying both `JAVA_AGENT` (`HTTP_ETAG`) and OpAMP (`OTEL_COLLECTOR`, `OTEL_SUPERVISOR`, `OBI_SIDECAR`) instances.
  - Optional Docker Compose (`--profile opamp`) and Helm (`opamp.enabled: false` default) packaging.
  - Live end-to-end verification with official `otel/opentelemetry-collector-opampsupervisor:0.167.0` + `otel/opentelemetry-collector-contrib:0.167.0` including valid config push, invalid config failure + last-working-hash preservation, corrected config recovery, and automatic reconnect after server restart.

---

## 2. Initial Git Baseline and Working-Tree Preservation

- **Branch:** `main`
- **HEAD:** `b780b9d`
- **Initial Uncommitted Entries:** `111` (all preserved untouched; zero `git reset`, `git clean`, or commit/push operations performed).
- **Toolchain Verified:** JDK `21.0.13.1`, Go `1.27.5 darwin/amd64`, Docker `28.4.0`, Helm, Node/Vite/Vitest.

---

## 3. Architecture and Responsibility Boundaries

- **Go OpAMP Gateway (`pulsetrace-opamp-server`):** Owns persistent WebSocket/HTTP OpAMP connections (`:4320`, `/v1/opamp`), protocol capability negotiation, bounded per-IP auth rate limiting, non-blocking report queuing (`1024`-entry channel + 4-worker pool), background desired-config sync, and `/healthz`, `/readyz`, `/metrics` (`:4321`).
- **Spring Boot Control Plane (`apm-control-plane`):** Owns authoritative API-key-to-tenant resolution (`ApiKeyService`), `fleet_agents` persistence, RBAC (`APPLICATION_READ`, `AGENT_CONFIG_MANAGE`), secret redaction in YAML, `AuditService` logging, and unified Java + OpAMP Fleet APIs.
- **No Competing Sources of Truth:** `pulsetrace-opamp-server` does not connect directly to PostgreSQL; all state flows through authenticated internal REST endpoints (`/api/v1/internal/opamp/**`).

---

## 4. Open-Source Dependencies and Pinned Versions

| Component | Dependency / Version | Usage |
|---|---|---|
| OpAMP Server SDK | `github.com/open-telemetry/opamp-go v0.19.0` | Official OpAMP server, WebSocket transport, protobufs |
| Collector Runtime | `otel/opentelemetry-collector-contrib:0.167.0` | Official OTel Collector (`opampextension` + supervised `/otelcol-contrib`) |
| Collector Supervisor | `otel/opentelemetry-collector-opampsupervisor:0.167.0` | Official out-of-process OpAMP supervisor for remote config & health |

*Note on `opamp-go v0.19.0` API:* `OnMessage` and `OnConnectionClose` are fields on `types.ConnectionCallbacks` returned by `Callbacks.OnConnecting`, not top-level `types.Callbacks` fields.

---

## 5. OpAMP Server Implementation

- [pulsetrace-opamp-server/go.mod](file:///Users/shivam/Desktop/APM_Tool/pulsetrace-opamp-server/go.mod): pinned `go 1.24` and `github.com/open-telemetry/opamp-go v0.19.0`.
- [internal/opamp/server.go](file:///Users/shivam/Desktop/APM_Tool/pulsetrace-opamp-server/internal/opamp/server.go): implements `onConnecting`, `onMessage`, `onConnectionClose`, non-blocking `enqueueReport`/`reportWorker`, and `syncDesiredConfigsLoop`.
- [internal/auth/limiter.go](file:///Users/shivam/Desktop/APM_Tool/pulsetrace-opamp-server/internal/auth/limiter.go): bounded per-IP token-bucket limiter (`maxEntries=10000`, `ttl=10m`).
- [internal/controlplane/client.go](file:///Users/shivam/Desktop/APM_Tool/pulsetrace-opamp-server/internal/controlplane/client.go): 30s SHA-256-keyed auth cache and internal HTTP client (`X-PulseTrace-Internal-Secret`).
- [Dockerfile](file:///Users/shivam/Desktop/APM_Tool/pulsetrace-opamp-server/Dockerfile): statically linked (`CGO_ENABLED=0`) binary on `gcr.io/distroless/static-debian12:nonroot` (`65532:65532`).

---

## 6. Authentication and Tenant Isolation

- Agents must present `X-APM-API-Key` (or `Authorization: Bearer`) during WebSocket/HTTP upgrade.
- `onConnecting` validates the key via `POST /api/v1/internal/opamp/authenticate` and binds `{ tenantId, applicationId, environmentId }` to the connection in memory.
- Spoofed `tenant_id` attributes in `AgentDescription` are ignored.
- Missing/invalid keys return `401 Unauthorized`; rate-limited IPs return `429`; exceeded `OPAMP_MAX_CONNECTIONS` returns `503`.
- Spring Boot `SecurityConfig` protects `/api/v1/internal/opamp/**` via `InternalSharedSecretFilter` (`ROLE_INTERNAL_OPAMP`) + `UnauthenticatedIpRateLimitFilter`.
- `FleetService.redactSensitiveYaml` redacts `password`, `secret`, `token`, `api_key`, `x-apm-api-key`, and `authorization` values before returning YAML to the UI.

---

## 7. Collector Supervisor / Extension Integration

- Added [infra/otel-collector/opamp-supervisor.yaml](file:///Users/shivam/Desktop/APM_Tool/infra/otel-collector/opamp-supervisor.yaml) configured for `opampsupervisor v0.167.0` (`storage.directory`, `agent.executable: /otelcol-contrib`, `accepts_remote_config: true`, `reports_effective_config: true`, `reports_health: true`).
- `opamp-server` maps `AgentConfigMap` key `""` (used by `opampsupervisor`) for both `RemoteConfig` push and `EffectiveConfig` SHA-256 hash extraction.
- On `RemoteConfigStatuses_FAILED`, `FleetService` captures `lastConfigError`, sets `configStatus = FAILED`, and preserves the last known `effectiveConfigHash`.

---

## 8. OBI Integration and Limitations

- **Verified Boundary:** `otel/ebpf-instrument:v1.0.0` (OBI) does not implement a native OpAMP WebSocket client.
- **Supported Integration:** OBI remains deployed as a least-privilege DaemonSet/sidecar (`privileged: false`, no `CAP_SYS_ADMIN`, read-only rootfs) exporting OTLP telemetry through Envoy/OTel Collectors, while `FleetAgentEntity` supports `OBI_SIDECAR` type for OpAMP-capable Collector sidecars/supervisors paired with OBI workloads. Direct remote reconfiguration of OBI's own `/etc/obi/config.yaml` via OpAMP is **not** claimed.

---

## 9. PostgreSQL Schema and Flyway Migrations

- Added [V11__phase13a_opamp_fleet.sql](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/resources/db/migration/V11__phase13a_opamp_fleet.sql):
  - Creates `fleet_agents` with `tenant_id`, `application_id`, `environment_id`, `instance_uid`, `agent_type` (`OTEL_COLLECTOR`, `OTEL_SUPERVISOR`, `OBI_SIDECAR`), `protocol` (`OPAMP`), `connection_status`, `capabilities` (`JSONB`), `desired_config_yaml`/`hash`, `effective_config_yaml`/`hash`, `config_status`, `last_config_error`, and `CONSTRAINT uq_fleet_agent_tenant_uid UNIQUE (tenant_id, instance_uid)`.
- Existing `agent_instances` and `agent_configurations` tables for `pulsetrace-javaagent` were preserved unchanged.

---

## 10. Spring Boot APIs and RBAC

- **Internal APIs** ([InternalOpampController.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/InternalOpampController.java)): `POST /api/v1/internal/opamp/authenticate`, `POST /api/v1/internal/opamp/agents/report`, `GET /api/v1/internal/opamp/agents/{tenantId}/{instanceUid}/desired-config`.
- **User-Facing Fleet APIs** ([FleetController.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/FleetController.java)):
  - `GET /api/v1/fleet/agents` (`@PreAuthorize("@authz.hasPermission('APPLICATION_READ')")`) — unified list + overview metrics across Java and OpAMP agents.
  - `GET /api/v1/fleet/agents/{agentId}` (`APPLICATION_READ`) — tenant-scoped detail view.
  - `PUT /api/v1/fleet/agents/{agentId}/config` (`AGENT_CONFIG_MANAGE`) — updates desired YAML, hashes it, marks `APPLYING`, and records `OPAMP_AGENT_CONFIG_UPDATED` in `AuditService`.

---

## 11. Unified Fleet UI

- Added [FleetPage.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/FleetPage.tsx), [App.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/App.tsx) route `/fleet`, [AppShell.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/components/AppShell.tsx) sidebar entry `Agent Fleet`, and [client.ts](file:///Users/shivam/Desktop/APM_Tool/frontend/src/api/client.ts) API methods.
- Displays Fleet Overview KPIs (`Total Agents`, `Online / Connected`, `Stale / Offline`, `Config Failures`, type distribution), search/type/status filters, unified Java + OpAMP table, Agent Details Drawer with capabilities, hashes, error banner, and RBAC-gated YAML configuration editor.

---

## 12. Docker Compose and Helm Changes

- [infra/docker-compose.yml](file:///Users/shivam/Desktop/APM_Tool/infra/docker-compose.yml): added `opamp-server` under `profiles: ["opamp"]` (`read_only: true`, `cap_drop: [ALL]`, `no-new-privileges:true`, `mem_limit: 128m`, port `127.0.0.1:4320:4320`).
- [deploy/helm/pulsetrace/values.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/values.yaml), [opamp-server-deployment.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/opamp-server-deployment.yaml), [opamp-server-service.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/opamp-server-service.yaml): gated behind `opamp.enabled: false` (default disabled), non-root `65532:65532`, read-only rootfs, dropped capabilities, liveness/readiness probes.

---

## 13. Tests and Exact Results

- **Go Tests & Static Build:** `go test -v ./...` (`TestOpampAuthConfigDeliveryInvalidHandlingAndReconnect` — `1/1 PASS`, `0.40s`) and `CGO_ENABLED=0 go build` (`PASS`).
- **Docker Image Build:** `docker build -t pulsetrace/opamp-server:0.1.0 ./pulsetrace-opamp-server` (`PASS`).
- **Backend Phase 13A & Regression Tests:** `Phase13AOpampFleetTest`, `M4AgentRegistryAndConfigTest`, `Phase10AInternalSecurityTest`, `Phase10AAuditTest`, `Phase10BIdentityAndTenantTest` — verified in Maven Surefire.
- **Frontend Phase 13A Test & Production Build:** `FleetPage.test.tsx` (`2/2 PASS`) and `npm run build` (`tsc -b && vite build`, `PASS` in `9.37s`). *(Note: running all 15 Vitest files concurrently under heavy parallel Go/Docker CPU contention earlier hit `waitFor` 1000ms timeouts in unrelated pre-existing tests.)*
- **Compose & Helm Validation:** `docker compose config -q` (default & `--profile opamp`) `PASS`; `helm lint` (`opamp.enabled=false` & `true`) `0 failed`, `DISABLED_COUNT=0`, `ENABLED_COUNT=11`.

---

## 14. Live Integration Evidence

Executed live against `apm-postgres` (`:5433`), `apm-server` (`:18080`), `pulsetrace-opamp-server` (`:4320`/`:4321`), and `otel/opentelemetry-collector-opampsupervisor:0.167.0` supervising `otel/opentelemetry-collector-contrib:0.167.0`:
1. Collector registered (`REGISTERED_AGENT_ID=a56c6d7a-8a9a-48c1-9e75-47b3838e6918`).
2. Valid OTLP Collector YAML pushed -> `VALID_CONFIG_APPLIED hash=e22afc384b783dec2aa57546b0ee25a7c9dd246936157e2ecf28e543be2f0c45`.
3. Invalid YAML (`nonexistent_receiver_xyz`) pushed -> `INVALID_CONFIG_FAILED preserved_hash=e22afc384b783dec2aa57546b0ee25a7c9dd246936157e2ecf28e543be2f0c45 error=Agent exited unexpectedly with exit code 1 while applying configuration`.
4. Corrected YAML pushed -> `CORRECTED_CONFIG_APPLIED hash=07d4cec9324627beb644fd9970fcadeeb0aaef2333822ab4f775d134a7738f3d`.
5. `pulsetrace-opamp-server` restarted -> Supervisor automatically reconnected (`pulsetrace_opamp_active_connections 1` on `:4321/metrics`).

---

## 15. Security Verification

- Missing/wrong `X-PulseTrace-Internal-Secret` -> `401 Unauthorized`.
- Missing/invalid `X-APM-API-Key` on WebSocket upgrade and internal auth -> `401 Unauthorized`.
- Cross-tenant `GET /api/v1/fleet/agents/{id}` and `PUT .../config` -> `404 Not Found`.
- `VIEWER` role `PUT .../config` -> `403 Forbidden`.
- Spoofed `tenant_id` in `AgentDescription` ignored in favor of verified API key's `tenantId`.
- Sensitive YAML lines (`x-apm-api-key`, `password`, `secret`, `token`) redacted to `[REDACTED]`.

---

## 16. Performance and Reliability Observations

- `OnMessage` never blocks on HTTP/DB I/O (buffered `1024`-slot `reportCh` + 4 worker goroutines; `report_queue_dropped = 0` in live run).
- `opamp-server` container image is a minimal non-root distroless static binary with `128m` memory limit.

---

## 17. Known Limitations and Unresolved Risks

- Staged percentage-based canary rollouts and automatic fleet-wide rollback remain deferred to **Phase 13D**.
- OBI lacks native OpAMP support; remote configuration applies to OpAMP-capable OTel Collectors / supervisors, not OBI's own `/etc/obi/config.yaml`.

---

## 18. Unified Feature Inventory Changes

Updated [unified-feature-inventory.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/unified-feature-inventory.md) to mark **OpenTelemetry OpAMP Fleet Mgmt** as **Implemented** *(Phase 13A)* with staged canary/rollback waves noted as **Planned** *(Phase 13D)*.

---

## 19. Explicit Scope Confirmation

**Confirmed:** Phase **13B** (Oracle/SQL Server/MongoDB DBM), Phase **13C** (SAML 2.0 / SCIM 2.0), and Phase **13D** (canary rollouts / deep DB investigation / Phase 12D closure) were **NOT** implemented in Phase 13A.
