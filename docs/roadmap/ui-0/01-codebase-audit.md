# PulseTrace UI-0 (Part 1 of 3): Codebase Ground Truth, API Coverage & Frontend Readiness Audit

**Date:** 2026-12-23  
**Mode:** Strictly Read-Only Audit  
**Deliverable:** `docs/roadmap/ui-0/01-codebase-audit.md`

---

## 1. Repository and Architecture Inventory

### 1.1 Exact Technology & Dependency Versions (Verified from Source)
- **Backend (`backend/pom.xml`, `backend/apm-server/pom.xml`):**
  - Spring Boot `4.2.0` (`spring-boot-starter-parent`), Java `21`, Spring Security + OAuth2 Client + SAML2 SP (`OpenSAML` via `spring-security-saml2-service-provider`), Flyway (`V1`–`V14`), PostgreSQL `16-alpine` (control plane), ClickHouse `25.12.5` (telemetry storage, `001`–`007` migrations), Micrometer Prometheus + Actuator.
  - Modules: `apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`, `apm-server`.
- **Frontend (`frontend/package.json`):**
  - React `^18.3.1`, TypeScript `^5.6.3`, Vite `^5.4.11`, React Router `^6.28.0`.
  - UI & Viz: `antd` `^5.22.5`, `@ant-design/icons` `^5.5.1`, `uplot` `^1.6.32`, `cytoscape` `^3.35.1`, `react-grid-layout` `^3.0.0`, `motion` `^15.0.3`, `web-vitals` `^6.2.3`.
  - Data & Testing: `@tanstack/react-query` `^5.62.7`, `orval` `^7.3.0` (`orval.config.ts` configured, **unused**), `vitest` `^2.1.8`, `@testing-library/react` `^16.1.0`, `jsdom` `^25.0.1`.
- **Agents, Collectors & Supporting Services (`agent/pom.xml`, `pulsetrace-opamp-server/go.mod`, `synthetic-runner/package.json`, `infra/docker-compose.yml`):**
  - Java Agent: Java `11` target, `otel.javaagent.version` `2.34.0`, `otel.sdk.version` `1.68.0`.
  - OpAMP Server: Go `1.24`, `github.com/open-telemetry/opamp-go v0.19.0`, `gorilla/websocket v1.5.3`.
  - Synthetic Runner: Node ESM, `playwright` `1.50.0`, `@opentelemetry/sdk-trace-base ^1.30.1`.
  - Infrastructure (`infra/docker-compose.yml`): `envoyproxy/envoy:v1.31-latest`, `otel/opentelemetry-collector-contrib:0.167.0` (Gateway + 2x Tail Collectors + DBM Collector), `otel/ebpf-instrument:v1.0.0`, `grafana/pyroscope:2.1.2`, `prom/alertmanager:v0.28.1`, `tecnativa/docker-socket-proxy:0.3.0`, `clickhouse/clickhouse-server:25.12.5`, `postgres:16-alpine`.

### 1.2 Telemetry & Query Data Flow
- OTLP agents (Java, polyglot SDKs, OBI, RUM, Synthetics) → Envoy (`v1.31`) → Gateway Collector (`otel-collector.yaml`, runs `pulsetrace.spanmetrics` `15s` Delta + `loadbalancing` by `traceID`) → 2x Tail Collectors (`otel-collector-tail.yaml`, `5s` `decision_wait`: 100% errors, 100% `>=500ms`, 25% baseline) → ClickHouse (`otel_traces`, `otel_logs`, `otel_metrics_sum`, `otel_metrics_gauge`, `otel_metrics_histogram`, rollup MVs `002`–`007`).
- Continuous Profiling: Pyroscope `2.1.2` queried via `ProfilingController` (`/api/v1/profiling/*`).
- Real-Time Transport: **None** (`NO_WS_SSE_FOUND` across `backend/` and `frontend/`; UI relies on REST + React Query manual/interval refetching).

---

## 2. Backend Capability Inventory

- **Complete (Backend Implemented):** Control-plane auth/RBAC (`Local`, `OIDC`, `SAML 2.0`, `SCIM 2.0`, API keys, Audit log), Applications/Environments, Java Agent heartbeat/config, OpAMP Fleet inventory + Canary Rollouts (`10%→50%→100%`), Telemetry Queries (Services, Timeseries, Traces, Errors, Topology, Logs, RUM, JVM/HikariCP, Infra/Containers), Custom Dashboards & Query Builder, Alerting (Rules, Instances, Baselines, Notification channels, Alertmanager sink) & Causal RCA, SLOs & Deployment Markers, Independent DBM (PG, MySQL/MariaDB, Redis, Oracle, SQL Server, MongoDB) + Locks/Waits/Safe EXPLAIN, Synthetic Monitors (HTTP & Playwright), Continuous Profiling (Pyroscope flamegraphs, compare, trace & deployment correlation).
- **Partial / Missing Backend Capabilities:**
  1. **Real-Time Streaming (WebSocket / SSE):** Missing across all backend controllers; live tailing of traces, logs, and alerts relies on REST polling.
  2. **OBI / eBPF Host Profile & Collector Pipeline Management API:** Missing; no dedicated control-plane API to inspect or toggle OBI profiles (`canonical` vs `high-throughput`) or Collector `spanmetrics`/tail-sampling settings outside raw OpAMP YAML.
  3. **Persistent RCA Incident History:** `GET /api/v1/rca/analyze` runs on-demand analysis only; no stored RCA investigation history endpoints exist.
  4. **Multi-Tenant Organization Switcher / Cross-Tenant Admin API:** Tenant context is bound per session/API key; no tenant management/switching API exists.

---

## 3. API and Data-Source Inventory (32 Controllers, 161 Endpoints)

| Controller (`Module`) | Endpoints | Base Path | Primary Storage / Engine | Frontend `client.ts` Coverage |
|---|---:|---|---|---|
| `AdminAgentController` (`cp`) | 3 | `/api/v1/applications/{applicationId}` | PostgreSQL | 3/3 |
| `AgentController` (`cp`) | 2 | `/api/v1/agents` | PostgreSQL | 0/2 (Agent-only) |
| `AlertingAndRcaController` (`cp`) | 19 | `/api/v1` | PostgreSQL + ClickHouse | 19/19 |
| `AlertmanagerSinkController` (`cp`) | 1 | `/api/v1/alerts/internal` | PostgreSQL | 0/1 (Internal webhook) |
| `ApiKeyController` (`cp`) | 3 | `/api/v1` | PostgreSQL | 3/3 |
| `ApplicationController` (`cp`) | 6 | `/api/v1/applications` | PostgreSQL | 6/6 |
| `AuditController` (`cp`) | 1 | `/api/v1/audit` | PostgreSQL | 1/1 |
| `AuthController` (`cp`) | 4 | `/api/v1/auth` | PostgreSQL / OIDC / SAML | 4/4 |
| `DashboardController` (`cp`) | 6 | `/api/v1/dashboards` | PostgreSQL | 6/6 |
| `DbInvestigationController` (`cp`) | 4 | `/api/v1/dbm/investigation` | PG + Target DB + CH | 4/4 |
| `DbmController` (`cp`) | 9 | `/api/v1/dbm` | PostgreSQL + ClickHouse | 9/9 |
| `EnvironmentController` (`cp`) | 2 | `/api/v1/environments` | PostgreSQL | 2/2 |
| `FleetController` (`cp`) | 3 | `/api/v1/fleet/agents` | PostgreSQL | 3/3 |
| `FleetRolloutController` (`cp`) | 9 | `/api/v1/fleet/rollouts` | PostgreSQL + ShedLock | 8/9 (`/evaluate` uncalled) |
| `InfraController` (`cp`) | 5 | `/api/v1/infra` | ClickHouse | 5/5 |
| `InternalOpampController` (`cp`) | 3 | `/api/v1/internal/opamp` | PostgreSQL | 0/3 (OpAMP internal) |
| `InternalOtlpAuthController` (`cp`) | 0 | `/` | — | Filter/auth support |
| `JvmController` (`cp`) | 2 | `/api/v1/jvm` | ClickHouse | 2/2 |
| `LogController` (`cp`) | 3 | `/api/v1/logs` | ClickHouse | 3/3 |
| `QueryBuilderController` (`cp`) | 2 | `/api/v1/query-builder` | ClickHouse | 2/2 |
| `ReleaseController` (`cp`) | 6 | `/api/v1` | PostgreSQL + ClickHouse | 4/6 (`/agents/releases/deployments`, `/releases/services/{serviceId}/history` uncalled) |
| `RumController` (`cp`) | 4 | `/api/v1/rum` | ClickHouse | 3/4 (`/ingest` is RUM SDK) |
| `SamlAdminController` (`cp`) | 5 | `/api/v1/identity/saml/providers` | PostgreSQL | 5/5 |
| `ScimAdminController` (`cp`) | 4 | `/api/v1/identity/scim/tokens` | PostgreSQL | 4/4 |
| `ScimController` (`cp`) | 14 | `/scim/v2` | PostgreSQL | 0/14 (IdP SCIM protocol) |
| `SloController` (`cp`) | 10 | `/api/v1/slos` | PostgreSQL + ClickHouse | 10/10 |
| `SyntheticsController` (`cp`) | 6 | `/api/v1/synthetics` | PG + Playwright + CH | 6/6 |
| `TelemetryQueryController` (`cp`) | 6 | `/api/v1/telemetry` | ClickHouse | 6/6 |
| `TopologyController` (`cp`) | 2 | `/api/v1/topology` | ClickHouse | 2/2 |
| `UserManagementController` (`cp`) | 7 | `/api/v1/users` | PostgreSQL | 7/7 |
| `ProfilingController` (`server`) | 9 | `/api/v1/profiling` | Pyroscope + ClickHouse | 8/9 (`/diff` uncalled; uses `/compare`) |
| `ProfilingIngestController` (`server`) | 1 | `/api/v1/agents/profiling` | Pyroscope | 0/1 (Agent ingest) |

---

## 4. Frontend Page and Component Inventory

- **Routing (`frontend/src/App.tsx`):** 23 active route patterns mapping to 22 lazy/eager page components (`LoginPage`, `ServicesPage`, `TopologyPage`, `TracesPage`, `ErrorsPage`, `DashboardsPage`, `AlertsPage`, `SlosPage`, `RcaPage`, `ProfilingPage`, `InfrastructurePage`, `LogsPage`, `RumPage`, `JvmDiagnosticsPage`, `DatabasesPage`, `SyntheticsPage`, `ApplicationsPage`, `ApplicationDetailPage`, `FleetPage`, `AuditPage`, `UsersPage`, `IdentityPage`).
- **Navigation (`frontend/src/components/AppShell.tsx`):** Two groups (`OBSERVABILITY`: 15 items; `CONTROL PLANE`: 5 items gated by `AUDIT_READ` / `USER_MANAGE` permissions).
- **Shared Components (`frontend/src/components/`):** `AppShell.tsx`, `ThemeSwitcher.tsx`, `PageHeader.tsx`, `PageTransition.tsx`, `MetricCard.tsx`, `StatusBadge.tsx`, `UPlotTimeSeriesChart.tsx`, `FlamegraphExplorer.tsx`, `QueryBuilderPanel.tsx`, `PolyglotOnboardingPanel.tsx`, plus `reactbits/` (`CountUp`, `DotGrid`, `ShinyText`, `SpotlightCard`).
- **Design System (`frontend/src/styles/tokens.css`, `ThemeProvider.tsx`):** CSS custom properties (`--pt-*`) supporting `dark`, `light`, and `system` themes, Ant Design `5.22.5` dark/light algorithms, `Inter` + `JetBrains Mono`, and Emil Kowalski cubic-bezier motion tokens (`--pt-ease-out`, `--pt-ease-drawer`).
- **Dead / Disconnected Code:**
  - `frontend/src/pages/UpcomingSectionPage.tsx` (44 lines) is **not imported or routed anywhere**.
  - `frontend/orval.config.ts` targets `src/api/generated.ts`, which **does not exist**; instead `frontend/src/api/client.ts` is a monolithic **2,385-line hand-written file**.
  - No hardcoded mock data in production pages (pages wire to real `apiClient` calls).

---

## 5. Backend-to-Frontend Coverage Matrix (30 Audited Capabilities)

| # | Capability | Backend Module | Backend Status | Frontend Screen | Frontend Status | Required Work |
|---:|---|---|---|---|---|---|
| 1 | Service inventory, RED & day-before comparison | `apm-control-plane` / `storage` | Complete | `ServicesPage.tsx` | **F3** | Add virtualization & live refresh controls |
| 2 | Service time-series trends | `apm-control-plane` / `storage` | Complete | `ServicesPage.tsx` + `UPlotTimeSeriesChart` | **F3** | Improve responsiveness & shared timepicker |
| 3 | Dynamic service topology & traces | `apm-control-plane` / `storage` | Complete | `TopologyPage.tsx` | **F3** | Large-graph performance & layout polish |
| 4 | Trace search & explorer | `apm-control-plane` / `storage` | Complete | `TracesPage.tsx` | **F3** | Virtualize large trace lists, fix Vitest |
| 5 | Trace waterfall, attributes & correlation | `apm-control-plane` / `storage` | Complete | `TracesPage.tsx` | **F3** | Keyboard nav, flame/span search polish |
| 6 | Error grouping & culprit investigation | `apm-control-plane` / `storage` | Complete | `ErrorsPage.tsx` | **F3** | Fix Vitest, add trend charts |
| 7 | DBM target inventory & connection lifecycle | `apm-control-plane` | Complete | `DatabasesPage.tsx` | **F2** | Fix failing `DatabasesPage.test.tsx` & `Phase9M2Pages.test.tsx` |
| 8 | DBM overview, top SQL & sessions | `apm-control-plane` / `storage` | Complete | `DatabasesPage.tsx` | **F2** | Engine-specific parity polish & tests |
| 9 | Advanced DB locks, waits, trace-links & EXPLAIN | `apm-control-plane` / `storage` | Complete | `DatabasesPage.tsx` | **F2** | Fix failing tests, polish lock-chain UX |
| 10 | JVM diagnostics & HikariCP pools | `apm-control-plane` / `storage` | Complete | `JvmDiagnosticsPage.tsx` | **F3** | Fix Vitest (`Phase9M1Pages`), add pool alerts link |
| 11 | Host & container infra monitoring | `apm-control-plane` / `storage` | Complete | `InfrastructurePage.tsx` | **F3** | Fix `Phase8Pages.test.tsx`, add host-service drilldown |
| 12 | Alert rules, signals & baseline preview | `apm-control-plane` / `storage` | Complete | `AlertsPage.tsx` | **F3** | Fix `Phase7Pages.test.tsx` |
| 13 | Alert instance lifecycle (ack/resolve/silence) | `apm-control-plane` | Complete | `AlertsPage.tsx` | **F3** | Add WS/SSE live updates instead of polling |
| 14 | Notification channels & delivery audit | `apm-control-plane` | Complete | `AlertsPage.tsx` | **F3** | Inline test-delivery feedback polish |
| 15 | SLOs, error budgets & multi-window burn rate | `apm-control-plane` / `storage` | Complete | `SlosPage.tsx` | **F2** | Fix failing `SlosPage.test.tsx`, burn-rate charts |
| 16 | Deployment markers & regression correlation | `apm-control-plane` / `storage` | Complete | `SlosPage.tsx` | **F2** | Wire `/releases/services/{id}/history`, CI guide |
| 17 | Causal Root-Cause Analysis (RCA) | `apm-control-plane` / `storage` | Complete | `RcaPage.tsx` | **F2** | Add backend RCA history + richer timeline UI |
| 18 | Java agent heartbeat, config & polyglot onboarding | `apm-control-plane` | Complete | `ApplicationsPage` / `ApplicationDetailPage` | **F3** | Unify onboarding & agent status UX |
| 19 | OpAMP fleet inventory & remote config push | `opamp-server` + `cp` | Complete | `FleetPage.tsx` | **F3** | Add structured YAML diff & validation |
| 20 | Fleet canary rollouts (`10%→50%→100%`) | `apm-control-plane` | Complete | `FleetPage.tsx` | **F2** | Wire `/fleet/rollouts/{id}/evaluate` |
| 21 | OBI / eBPF & Collector pipeline admin UI | **Missing** | Missing | None | **F0** | Build backend OBI/pipeline API + UI screen |
| 22 | Local/OIDC auth & user RBAC management | `apm-control-plane` | Complete | `LoginPage.tsx`, `UsersPage.tsx` | **F3** | Add session/profile settings polish |
| 23 | Enterprise Identity (SAML 2.0 & SCIM 2.0) | `apm-control-plane` | Complete | `IdentityPage.tsx` | **F3** | Add SAML metadata XML import helper |
| 24 | Orgs/Tenants, Apps, Environments & API keys | `apm-control-plane` | Complete | `ApplicationsPage` / `ApplicationDetailPage` | **F2** | Add multi-tenant org switcher API + UI |
| 25 | Audit log viewer | `apm-control-plane` | Complete | `AuditPage.tsx` | **F3** | CSV/JSON export & saved filters |
| 26 | Custom dashboards & Query Builder | `apm-control-plane` / `storage` | Complete | `DashboardsPage.tsx`, `QueryBuilderPanel` | **F3** | Fix `Phase6Pages.test.tsx`, polish grid editing |
| 27 | Continuous profiling (Pyroscope flamegraphs) | `apm-server` | Complete | `ProfilingPage.tsx`, `FlamegraphExplorer` | **F3** | Optionally wire `/profiling/diff` |
| 28 | Log explorer & trace-to-log correlation | `apm-control-plane` / `storage` | Complete | `LogsPage.tsx` | **F3** | Virtualize high-volume log table, live tail |
| 29 | Browser RUM & Web Vitals | `apm-control-plane` / `storage` | Complete | `RumPage.tsx` | **F3** | Fix `Phase8Pages.test.tsx`, add session waterfall |
| 30 | Synthetic monitoring (HTTP & Playwright) | `apm-control-plane` + `runner` | Complete | `SyntheticsPage.tsx` | **F2** | Fix failing `Phase9M3Pages.test.tsx`, add screenshots |

### F0–F4 Summary Distribution (30 Capabilities)
- **F0 (Missing):** **1** (**3.3%**)
- **F1 (Placeholder):** **0** (**0.0%**)
- **F2 (Partial):** **9** (**30.0%**)
- **F3 (Functional):** **20** (**66.7%**)
- **F4 (Product-Ready):** **0** (**0.0%**)

---

## 6. Frontend Quality Assessment

1. **Test Suite Health (Critical Finding):** Running `npm test` (`vitest run`) yielded **`10 failed | 7 passed (17)` test files** and **`11 failed | 29 passed (40)` tests** (e.g., `TelemetryPages.test.tsx`, `Phase9M2Pages.test.tsx`, `Phase9M3Pages.test.tsx`, `SlosPage.test.tsx`, `DatabasesPage.test.tsx`, `ThemeAndRedesign.test.tsx` theme-switch test). `npx tsc --noEmit` passed with 0 errors.
2. **Maintainability & API Coupling:** `frontend/src/api/client.ts` is **2,385 lines** of hand-maintained types/fetchers, while `orval.config.ts` is unused. Large page components (`TracesPage.tsx` 869L, `AlertsPage.tsx` 813L, `DatabasesPage.tsx` 795L, `SlosPage.tsx` 786L, `FleetPage.tsx` 699L) mix state, queries, modals, and rendering in single files.
3. **Large-Dataset & Live Telemetry Readiness:** **Zero virtualization** (`NO_VIRTUALIZATION` across `src/` and `package.json`) for high-volume Logs, Traces, and Errors tables; **zero WebSocket/SSE** live streaming.
4. **Global UX Gaps:** No global time-range / environment / tenant header bar shared across pages (each page manages its own local filters independently).

---

## 7. Backend Gaps Discovered

1. **No WebSocket / SSE Streaming:** Live alert feed, live log tail, and live rollout progress require REST polling.
2. **No OBI / Telemetry Pipeline Admin API:** Cannot inspect or switch OBI profiles (`canonical` vs `high-throughput`) or Collector pipeline settings from a dedicated control-plane API.
3. **No Persistent RCA History Storage:** `/api/v1/rca/analyze` is stateless/on-demand; cannot list past RCA investigations.
4. **No Tenant / Org Management API:** Multi-tenant switching for platform admins is not exposed.

---

## 8. Installed UI/UX Skills and Design References Inventory

Verified directly on disk in this environment:
1. **`emil-design-eng`** (`/Users/shivam/.agents/skills/emil-design-eng/SKILL.md`): Emil Kowalski design-engineering rules (exact `transform`/`opacity` transitions, `--pt-ease-out`/`--pt-ease-drawer`, origin-aware popovers, press/hover micro-interactions).
2. **`improve-ui`** (`/Users/shivam/.gemini/config/skills/improve-ui/SKILL.md`): Read-only surface audit against local design tokens/owners.
3. **`improve-react`** (`/Users/shivam/.gemini/config/skills/improve-react/SKILL.md`): Read-only React architecture/performance audit & self-contained fix plans.
4. **`improve-animations`** (`/Users/shivam/.gemini/config/skills/improve-animations/SKILL.md`): Read-only motion/animation audit.
5. **`ui-ux-pro-max`** (`/Users/shivam/.gemini/config/skills/ui-ux-pro-max/SKILL.md`): Searchable local design intelligence (80 styles, 194 palettes, 74 font pairings, 141 UX/a11y guidelines, 25 chart types).
6. **`cinematic-ui`** (`/Users/shivam/.gemini/config/skills/cinematic-ui/SKILL.md`) & **`design-taste-frontend`** (`/Users/shivam/.gemini/config/skills/design-taste-frontend/SKILL.md`): High-craft visual/SaaS archetype references.
7. **`reactbits`** (`/Users/shivam/.gemini/config/skills/reactbits/SKILL.md`): ReactBits component catalog (already partially used via `CountUp`, `DotGrid`, `ShinyText`, `SpotlightCard`).
8. **`ui-constructor`** (`/Users/shivam/.gemini/config/skills/ui-constructor/SKILL.md`) & **`generative_ui`** (`/Users/shivam/.gemini/antigravity/builtin/skills/generative_ui/SKILL.md`): UI construction & inline HTML widget tooling.
