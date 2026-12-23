# PulseTrace UI-0 Master Report: Codebase Audit, UX Research, Information Architecture & Implementation Roadmap

**Date:** 2026-12-23  
**Mode:** Strictly Read-Only Research & Planning Blueprint  
**Companion Reports:** `docs/roadmap/ui-0/01-codebase-audit.md` (Part 1), `docs/roadmap/ui-0/02-ux-and-tech-research.md` (Part 2)  
**Deliverable:** `docs/roadmap/ui-0/phase-ui-0-report.md`

---

## Section 1 — Executive Summary

PulseTrace APM has completed Phases 0–13D, accumulating a rich **Spring Boot 4.2.0 + ClickHouse 25.12.5 + PostgreSQL 16 + Pyroscope 2.1.2 + OpAMP (`opamp-go v0.19.0`) + OBI (`v1.0.0`)** backend with **32 controllers and 161 REST endpoints**.

- **Backend Maturity:** **High / Production-Shaped** across core APM, distributed tracing, 6-engine DBM + lock/wait/safe-EXPLAIN, JVM/HikariCP, Infra, Logs, RUM, Synthetics, Alerting, SLOs, Releases, Causal RCA, Profiling, SAML 2.0/SCIM 2.0, and OpAMP Canary Rollouts. Four backend gaps block full enterprise UI polish: (1) WebSocket/SSE live streaming, (2) OBI/Collector pipeline management API, (3) persistent RCA incident history, and (4) cross-tenant org switcher API.
- **Frontend Maturity:** **Functional-to-Partial (`F3` 66.7%, `F2` 30.0%, `F0` 3.3%, `F4` 0.0%)**. All 22 active routes wire real APIs with zero hardcoded production mock data, **but** `vitest run` currently fails **10 of 17 test files (`11 failed | 29 passed` tests)**, `client.ts` is a 2,385-line monolith (ignoring `orval.config.ts`), pages are 600–870 lines each, there is **zero table virtualization**, and there is **no global time-range / environment bar or `⌘K` command palette**.
- **Recommended Direction:** Execute a bounded, phased UI modernization (**UI-1 through UI-12**) starting with **UI-1 (Design System, Global Context Bar, `orval`/Modular API Layer, Virtualized Primitives & Vitest Stabilization)** before resuming Phase 14 (AI/LLM Observability).

---

## Section 2 — Repository and Architecture Inventory

*(Full details in `01-codebase-audit.md` §1)*
- **Backend (`backend/pom.xml`):** Spring Boot `4.2.0`, Java `21`, 5 modules (`apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`, `apm-server`), Flyway `V1`–`V14` (PostgreSQL `16-alpine`), ClickHouse `25.12.5` (`001`–`007` SQL migrations).
- **Frontend (`frontend/package.json`):** React `18.3.1`, TypeScript `5.6.3`, Vite `5.4.11`, React Router `6.28.0`, Ant Design `5.22.5`, `@tanstack/react-query 5.62.7`, `uplot 1.6.32`, `cytoscape 3.35.1`, `react-grid-layout 3.0.0`, `motion 15.0.3`, `orval 7.3.0` (unused), `vitest 2.1.8`.
- **Agents & Collectors:** Java Agent (`otel.javaagent 2.34.0`), `pulsetrace-opamp-server` (Go `1.24`, `opamp-go v0.19.0`), `synthetic-runner` (`playwright 1.50.0`), `envoy v1.31-latest`, `otel-collector-contrib 0.167.0` (Gateway `spanmetrics` + 2x Tail Collectors + DBM Collector), `otel/ebpf-instrument:v1.0.0`, `grafana/pyroscope:2.1.2`, `prom/alertmanager:v0.28.1`.

---

## Section 3 — Backend Capability Inventory

*(Full details in `01-codebase-audit.md` §2)*
- **Complete:** Service RED & Topology, Distributed Tracing & Error Grouping, 6-engine DBM + Locks/Waits/Safe EXPLAIN, JVM & HikariCP, Host/Container Infra, Alerting & Notification Channels, SLOs & Deployment Markers, On-demand Causal RCA, Java Agent & OpAMP Fleet + Canary Rollouts, Local/OIDC/SAML 2.0/SCIM 2.0/RBAC/Audit, Dashboards & Query Builder, Continuous Profiling, Logs, Browser RUM, Playwright Synthetics.
- **Missing:** WebSocket/SSE live telemetry streaming; OBI/Collector pipeline admin API; persistent RCA incident history; multi-tenant org switcher API.

---

## Section 4 — API and Data-Source Inventory

*(Full table in `01-codebase-audit.md` §3)*
- **32 Controllers, 161 REST Endpoints** (`30` in `apm-control-plane`, `2` in `apm-server`).
- **Uncalled UI-Relevant Endpoints:** `POST /api/v1/fleet/rollouts/{rolloutId}/evaluate`, `GET /api/v1/releases/services/{serviceId}/history`, `GET /api/v1/profiling/diff` (protocol-only endpoints like `/scim/v2/*`, `/agents/*`, `/internal/opamp/*`, `/alerts/internal/*`, `/rum/ingest` are intentionally non-UI).

---

## Section 5 — Frontend Page and Component Inventory

*(Full details in `01-codebase-audit.md` §4)*
- **23 routes** → **22 active pages** in `frontend/src/App.tsx`; **2-group sidebar** in `AppShell.tsx`.
- **Shared primitives:** `ThemeProvider`, `ThemeSwitcher`, `PageHeader`, `PageTransition`, `MetricCard`, `StatusBadge`, `UPlotTimeSeriesChart`, `FlamegraphExplorer`, `QueryBuilderPanel`, `PolyglotOnboardingPanel`, `reactbits/*`.
- **Dead/Monolithic artifacts:** Unused `UpcomingSectionPage.tsx`; unused `orval.config.ts`; 2,385-line `api/client.ts`; 600–870L page monoliths.

---

## Section 6 — Backend-to-Frontend Coverage Matrix (F0–F4)

*(Full 30-row matrix in `01-codebase-audit.md` §5)*

| Rating | Meaning | Count | Share |
|---|---|---:|---:|
| **F0** | Missing (no UI) | **1** | **3.3%** |
| **F1** | Placeholder (mock/static) | **0** | **0.0%** |
| **F2** | Partial (real API, missing key flows or failing tests) | **9** | **30.0%** |
| **F3** | Functional (real API, lacks enterprise polish/virtualization/live updates) | **20** | **66.7%** |
| **F4** | Product-Ready | **0** | **0.0%** |
| **Total** | | **30** | **100.0%** |

---

## Section 7 — Frontend Quality Assessment

1. **Test Failure:** `npm test` (`vitest run`) fails **10/17 test files (`11/40` tests)** (`TelemetryPages`, `Phase6`–`Phase9M3`, `SlosPage`, `DatabasesPage`, `ThemeAndRedesign` theme persistence); `npx tsc --noEmit` passes (`0` errors).
2. **Performance & Scale Gaps:** Zero table virtualization (`NO_VIRTUALIZATION`), DOM-based `FlamegraphExplorer` rendering all frames, no global time/environment state sharing, no WebSocket/SSE live updates.

---

## Section 8 — Competitive Research

*(Full comparative matrix & URLs in `02-ux-and-tech-research.md` §1)*
- **Datadog** (`docs.datadoghq.com`): Unified Service Hub + Trace Flame Graph **Focus Mode** + DBM span side panels; Reddit warns against nav churn.
- **Grafana Tempo & Loki** (`grafana.com`): Split Explore with bidirectional `traceID` pivoting; Reddit warns against PromQL/LogQL complexity.
- **Elastic Observability** (`elastic.co/guide/en/kibana/current/service-map.html`, `trace-sample-timeline.html`): Alert overlays on Service Map + color-coded span timelines.
- **Splunk Observability** (`docs.splunk.com/observability/en/apm/traces/view-traces.html`): Critical-path & error propagation cues.
- **New Relic & Dynatrace**: SQL-like query ergonomics and transparent automated RCA without opaque/heavy corporate chrome.

---

## Section 9 — PulseTrace Visual Identity Proposal

*(Full token & motion spec in `02-ux-and-tech-research.md` §2)*
- **"Precision Telemetry Glass"**: Dark-first `#0b0e14` canvas, `#121722` → `#181f2e` layered surfaces, `1px` hairline borders, first-class Light mode (`#f5f7fb` / `#ffffff`), `Inter` (`tabular-nums`) + `JetBrains Mono`, Emil Kowalski `transform`/`opacity` motion (`--pt-ease-out`, `prefers-reduced-motion`, no chart re-animation on polling), Global Context Bar (Time-Range Picker, Environment Selector, `⌘K` Command Palette).

---

## Section 10 — Navigation and Information Architecture

Replace the flat 20-item sidebar with **5 logical collapsible domains** + **Global Context Bar**:
1. **Command Center:** `Overview` (new main landing), `Dashboards` (`/dashboards`), `Alerts & Incidents` (`/alerts`), `Root-Cause Analysis` (`/rca`)
2. **APM & Services:** `Services` (`/services`), `Service Topology` (`/topology`), `Traces` (`/traces`), `Errors` (`/errors`), `Continuous Profiling` (`/profiling`)
3. **Data & Infrastructure:** `Databases` (`/databases`), `JVM & Pools` (`/jvm`), `Infrastructure` (`/infrastructure`)
4. **Logs, Digital Experience & Reliability:** `Logs` (`/logs`), `Browser RUM` (`/rum`), `Synthetics` (`/synthetics`), `SLOs & Releases` (`/slos`)
5. **Fleet & Administration:** `Applications` (`/applications`), `Agent Fleet & Rollouts` (`/fleet`), `Telemetry Pipeline (F0 → UI-10)` (`/pipeline`), `Users & RBAC` (`/users`), `Enterprise Identity` (`/identity`), `Audit Log` (`/audit`)

---

## Section 11 — Screen-by-Screen Specifications

| Screen | Purpose & Workflows | Layout & Widgets | Exact APIs (Part 1) | Filters, Drawers & Drill-Down | Empty / Loading / Error |
|---|---|---|---|---|---|
| **Main Overview** *(New Hub)* | Executive/on-call triage landing | 4 KPI cards (Active Services, Error Rate, Firing Alerts, SLO Breaches) + Top Degraded Services table + Active Incidents + Recent Deployments | `/telemetry/services`, `/alerts/instances`, `/slos`, `/releases/deployments` | Global time/env bar → click service/alert/SLO opens target workspace | Skeleton cards; partial-failure isolation per widget |
| **Service Hub & Detail** | Golden signals, day-before regression, dependencies | Service table + Detail workspace tabs: `Overview`, `Traces`, `Errors`, `JVM`, `Profiling`, `Releases` | `/telemetry/services`, `/services/timeseries`, `/topology`, `/jvm/overview`, `/profiling/flamegraph`, `/releases/deployments` | Search, env, day-before toggle; Sampling badge (`PRE_TAIL_SAMPLED`) → Trace/Error drawer | Empty service CTA → `/applications` onboarding |
| **Service Topology** | Dependency health & edge bottlenecks | Full-bleed Cytoscape graph + node/edge inspector drawer | `/topology`, `/topology/traces` | Env, focus service, dependency type, health → Edge click opens trace drawer | Empty graph state + fit/reset |
| **Trace Investigation** | Search, waterfall, Focus Mode, cross-pillar pivot | Virtualized trace table + Resizable Split Waterfall & Span Inspector (`Attributes`, `Logs`, `Profiling`) | `/telemetry/traces`, `/telemetry/traces/{traceId}`, `/logs/by-trace/{traceId}`, `/profiling/trace-correlation` | Service, env, status, minDuration, search → Span click pivots to DB/Logs/Profiling | Virtualized skeleton; missing-parent badge |
| **Error Investigation** | Error grouping, culprit frames, regressions | Fingerprint table + Detail drawer (stack trace, affected traces, release correlation) | `/telemetry/errors`, `/telemetry/errors/{fingerprint}` | Service, env, exception type → Click sample trace opens `/traces` | Empty zero-error celebration state |
| **Database Monitoring** | Multi-engine health, top SQL, locks, waits, safe EXPLAIN | Target selector + tabs: `Overview`, `Top Queries`, `Sessions`, `Locks & Waits`, `Trace Links`, `Safe EXPLAIN` | `/dbm/targets*`, `/overview`, `/queries`, `/sessions`, `/dbm/investigation/targets/{id}/*` | Engine filter, sort, explain opt-in toggle → Trace link opens `/traces/{traceId}` | `PARTIAL` permission banner; engine capability badge |
| **Infrastructure & JVM** | Host/container saturation + JVM heap/GC/HikariCP | Host/container utilization grids + JVM stacked memory, GC pause, HikariCP active/idle/pending charts | `/infra/hosts*`, `/infra/containers*`, `/infra/topology`, `/jvm/services`, `/jvm/overview` | Host, container, service, env → Host-to-service drilldown | Empty agent/metric prompt |
| **Alerts & Incidents** | Firing instances, rules, dynamic baselines, channels | Tabs: `Firing Instances`, `Rules`, `History`, `Notification Channels` + Baseline Preview drawer | `/alerts/instances*`, `/alerts/rules*`, `/alerts/signals`, `/alerts/baseline-preview`, `/notifications/*` | Severity, status, rule search; Ack/Resolve/Silence modals | Empty healthy state; inline channel test result |
| **SLOs & Releases** | Error budgets, multi-window burn, deployment regressions | SLO cards + burn-rate charts + Deployment markers table + Profiling diff drawer | `/slos*`, `/releases/deployments*`, `/releases/services/{id}/history`, `/profiling/deployment-comparison` | Service, env, window → Regression link opens Profiling compare | `INSUFFICIENT_DATA` badge |
| **Causal RCA** | Correlated service/trace/DB/infra/profiling evidence | Service/time selector + Evidence timeline + Culprit summary *(Missing: saved RCA history)* | `/rca/analyze` *(Future: RCA history API)* | Service, env, window → Evidence links jump to Traces/DB/Infra/Profiling | Insufficient evidence guidance |
| **Telemetry & OpAMP Fleet** | Unified Java + OpAMP agents, canary rollouts, OBI pipeline | Tabs: `Agent Inventory`, `Canary Rollouts` (10%→50%→100% + evaluate), `OBI & Pipeline` *(F0 backend gap)* | `/fleet/agents*`, `/fleet/rollouts*`, `/applications/{id}/agents` *(Missing: OBI/Collector config API)* | Status, type, rollout wave controls + YAML config drawer | Empty fleet onboarding CTA |
| **Enterprise Admin** | Apps/API keys, Users/RBAC, SAML/SCIM, Audit | Dedicated workspaces for `/applications`, `/users`, `/identity`, `/audit` *(Missing: Org switcher API)* | `/applications*`, `/api-keys*`, `/users*`, `/identity/saml/*`, `/identity/scim/*`, `/audit` | Role/permission gates (`AUDIT_READ`, `USER_MANAGE`) | Access-denied `Result` fallback |

---

## Section 12 — Visualization Specifications

*(Mapped to real PulseTrace APIs in `02-ux-and-tech-research.md` §3)*
- **`uplot` Canvas Time-Series:** Service RED trends, JVM heap/GC/HikariCP, Infra CPU/Memory/Net, Log histogram, RUM Web Vitals, SLO burn rate.
- **`cytoscape`:** Service Topology + DB Lock-Chain graphs.
- **Custom Virtualized Waterfall / Canvas Flamegraph:** `TracesPage` span waterfall + `FlamegraphExplorer` (upgraded to cull `<1px` frames / Canvas).
- **Explicitly Unsupported Today:** Live WebSocket log/alert tailing and OBI profile toggles (marked **Future Work**, not mocked).

---

## Section 13 — Frontend Technology Evaluation

*(Full matrix in `02-ux-and-tech-research.md` §4)*
- **Retain:** `react 18.3.1`, `antd 5.22.5`, `@tanstack/react-query 5.62.7`, `uplot 1.6.32`, `cytoscape 3.35.1`, `react-grid-layout 3.0.0`, `motion 15.0.3`, `vitest 2.1.8`.
- **Activate:** `orval 7.3.0` (split/replace 2,385-line `api/client.ts`).
- **Add:** `@tanstack/react-table` + `@tanstack/react-virtual`, `cmdk` (`⌘K`), `react-resizable-panels`, and optionally `echarts` only for heatmaps/treemaps.
- **Reject:** `recharts`, `framer-motion`, `shadcn`/`radix` wholesale.

---

## Section 14 — Frontend Architecture Proposal

- Feature-based layout (`src/features/<domain>/`), modular domain API clients generated via `orval`, shared `GlobalContextContext` (URL-synced time range + environment + tenant), `RouteErrorBoundary`, `ThemeProvider` (`dark`/`light`/`system`), and removal of dead `UpcomingSectionPage.tsx`.

---

## Section 15 — UI/UX Implementation Roadmap (12 Bounded Phases)

| Phase | Scope & Screens | Key Components / APIs | Dependencies | Acceptance Criteria |
|---|---|---|---|---|
| **UI-1** | **Design System, AppShell, Global Context Bar, API Split & Vitest Fix** | `tokens.css`, `ThemeProvider`, `AppShell` 5-group nav, `cmdk` (`⌘K`), split `client.ts` / `orval`, `@tanstack/react-virtual`, fix all 10 failing Vitest files | None | **100% Vitest pass** (`17/17` files), `tsc --noEmit` 0 errors, `⌘K` + Dark/Light + Global Time/Env bar working |
| **UI-2** | **Main Overview Dashboard** | `OverviewPage.tsx`, KPI cards, Degraded Services, Active Incidents (`/telemetry/services`, `/alerts/instances`, `/slos`, `/releases/deployments`) | UI-1 | Real data across all widgets, `<500ms` cached load |
| **UI-3** | **Service Inventory & Service Hub** | `ServicesPage.tsx`, `ApplicationDetailPage` unified Service Hub tabs, `uplot` RED trends, `TopologyPage` alert overlays | UI-1 | Day-before comparison, `SamplingMetadataDto` badge, tab drill-downs |
| **UI-4** | **Distributed Tracing & Error Investigation** | `TracesPage.tsx` (`react-resizable-panels` waterfall + Focus Mode + span inspector), `ErrorsPage.tsx` virtualized table | UI-1, UI-3 | Bidirectional Logs/Profiling/DB pivots, virtualized 10k-row scroll `<16ms` |
| **UI-5** | **Database Monitoring** | `DatabasesPage.tsx` (6-engine parity, lock-chain graph, safe EXPLAIN UX, fix `DatabasesPage.test.tsx`) | UI-1, UI-4 | All DBM tests passing, Trace-to-SQL deep links |
| **UI-6** | **Infrastructure & JVM Monitoring** | `InfrastructurePage.tsx`, `JvmDiagnosticsPage.tsx` (stacked heap/GC/HikariCP `uplot` charts, host-to-service drilldown) | UI-1 | `Phase8Pages` & `Phase9M1Pages` tests passing |
| **UI-7** | **Alerts & Incidents** | `AlertsPage.tsx` (Ack/Resolve/Silence drawer, Baseline Preview, Notification channel test) | UI-1 | `Phase7Pages` passing; polling/live-indicator UX |
| **UI-8** | **SLOs & Deployment Correlation** | `SlosPage.tsx` (burn-rate charts, wire `/releases/services/{id}/history`, profiling diff drawer) | UI-1, UI-3 | `SlosPage.test.tsx` passing, `INSUFFICIENT_DATA` state |
| **UI-9** | **Causal Root-Cause Analysis** | `RcaPage.tsx` (correlated evidence timeline across traces/DB/infra/profiling) | UI-4, UI-5, UI-6 | Deep links to every evidence pillar *(persisted history awaits backend)* |
| **UI-10** | **Telemetry & OpAMP Fleet Admin** | `FleetPage.tsx` (wire `/fleet/rollouts/{id}/evaluate`, YAML diff) + OBI/Pipeline screen *(awaits backend API)* | UI-1 | `FleetPage.test.tsx` passing |
| **UI-11** | **Enterprise Administration** | `ApplicationsPage`, `UsersPage`, `IdentityPage`, `AuditPage` (SAML metadata helper, audit export, org switcher if backend added) | UI-1 | All admin/RBAC tests passing |
| **UI-12** | **Logs, RUM, Dashboards, Profiling & Synthetics Polish** | Virtualized `LogsPage`, `RumPage`, `DashboardsPage`, Canvas `FlamegraphExplorer`, `SyntheticsPage` (`Phase9M3` test fix) | UI-1 | `100%` Vitest + Playwright E2E green |

---

## Section 16 — Backend Gaps Discovered During Audit

1. **WebSocket / SSE Streaming:** Needed for live log tailing, alert stream, and rollout wave progress.
2. **OBI / Telemetry Pipeline Admin API:** Needed before the `F0` OBI/Collector pipeline screen can be functional.
3. **Persistent RCA Incident History API:** Needed for historical incident review in `RcaPage`.
4. **Multi-Tenant Organization Switcher API:** Needed for cross-tenant platform admins.

---

## Section 17 — Testing and Quality Strategy

1. **Unit & Component (`vitest` + `@testing-library/react`):** Restore `17/17` passing files in `UI-1` and maintain >=80% component coverage per phase.
2. **API Contract Sync:** `orval` codegen against `contracts/openapi/control-plane-v1.yaml` prevents frontend/backend drift.
3. **E2E Workflows (`Playwright`):** Login → Service Hub → Trace Waterfall → DB Lock/Log/Profile pivot → Alert Ack.
4. **Visual, Theme & Accessibility:** Automated `dark`/`light` contrast (`>= 4.5:1`), `axe-core` keyboard/ARIA checks, `1440px`/`1024px`/`390px` responsive checks.
5. **Performance & Real-Data Verification:** 10k-row scroll benchmark (`<16ms`), `uplot` 2k-point render (`<20ms`), verified against live Docker Compose ClickHouse + PostgreSQL + OBI stack.

---

## Section 18 — Final Recommendations and Next Steps

1. **Do NOT begin Phase 14 (AI/LLM Observability) until UI-1 stabilizes the frontend foundation.**
2. **Execute UI-1 first** (Design tokens, 5-domain `AppShell`, Global Time/Env Bar, `⌘K` Command Palette, `orval`/modular API client, `@tanstack/react-virtual`, and fixing all 10 failing Vitest files).
3. Proceed sequentially through **UI-2 → UI-12** while scheduling the 4 small backend gaps (WS/SSE, OBI Pipeline API, RCA History, Tenant Switcher) in parallel or prior to UI-9/UI-10/UI-11.
