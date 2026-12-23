# PulseTrace UI-0 (Part 2 of 3): Competitive UX Research, Visual Identity, Visualization Mapping & Frontend Tech Evaluation

**Date:** 2026-12-23  
**Mode:** Strictly Read-Only Research & Architecture Proposal  
**Grounded In:** `docs/roadmap/ui-0/01-codebase-audit.md`  
**Deliverable:** `docs/roadmap/ui-0/02-ux-and-tech-research.md`

---

## 1. Competitive Product Research & Comparative Matrix

We studied Datadog, New Relic, Elastic Observability, Grafana (Explore, Tempo, Loki, Prometheus), Dynatrace, Splunk Observability Cloud, and Pixie across official documentation and SRE/DevOps practitioner feedback (Reddit `r/sre`, `r/devops`, `r/Observability` — explicitly distinguished as user opinion below).

### Comparative Matrix

| Product | Feature / Workflow | UI Pattern | Why It Works | Applicable to PulseTrace |
|---|---|---|---|---|
| **Datadog** | Service Page & Trace View (`Flame Graph` + `Waterfall` + `Focus Mode`) | Single Service Hub with RED summary cards + tabbed Traces/Errors/Deployments/Profiling/DB; Trace View defaults to horizontal Flame Graph with **Focus** subtree zoom + DB span side panel (`docs.datadoghq.com`) | Eliminates tab-hopping during triage; Focus mode isolates noisy subtrees instantly | Adopt **Service Hub** (`ServicesPage` → tabs/split-view for Traces, Errors, JVM, Profiling, Releases) + **Focus Mode** in `TracesPage` |
| **Datadog** | Practitioner Pain Points *(Reddit user opinion)* | Feature bloat, shifting navigation menus, and "navigation traps" across pillars | Warns against deep nested menus and jarring full-page context switches | Keep PulseTrace's 2-group sidebar (`OBSERVABILITY` / `CONTROL PLANE`) stable; use **drawers & split panes** instead of full-page redirects |
| **Grafana (Tempo + Loki)** | Explore Split View & Bidirectional Correlation | Side-by-side Split Explore; `traceID` links inside Loki logs pivot directly to Tempo Trace View, and Tempo spans pivot back to Loki logs | Zero-friction Logs ↔ Traces ↔ Metrics pivoting without losing query context | Add **resizable split-pane** correlation (`LogsPage` ↔ `TracesPage` ↔ `ProfilingPage`) using `traceId` |
| **Grafana** | Practitioner Pain Points *(Reddit user opinion)* | "Stitched-together" pillar UX and steep PromQL/LogQL/TraceQL learning curve | Visual/guided query builders beat raw DSLs for everyday developers | Retain and polish PulseTrace's structured `QueryBuilderPanel` alongside visual filter chips |
| **New Relic** | NRQL Flexibility vs. UI Churn *(Docs + Reddit opinion)* | SQL-like query ergonomics praised; frequent UI layout overhauls and sluggish heavy panels criticized | Familiar tabular/SQL mental model speeds adoption; fast rendering matters more than chrome | Keep `uplot` Canvas charts and add table virtualization; avoid gratuitous nav/layout churn |
| **Elastic Observability** | Service Map & Trace Sample Timeline | Color-coded span types on timeline (`elastic.co/guide/en/kibana/current/trace-sample-timeline.html`) + alert/regression overlays on Service Map (`service-map.html`) | Immediately distinguishes HTTP, DB, and internal spans and surfaces firing alerts on topology nodes | Overlay active alert/SLO badges on `TopologyPage` Cytoscape nodes + color-code span kinds in `TracesPage` |
| **Dynatrace** | Smartscape Topology vs. Density *(Docs + Reddit opinion)* | Automated topology praised; overly dense, rigid enterprise UI criticized | Automation should explain *why* (transparent evidence), not act as an opaque black box | Keep `RcaPage` evidence-transparent (trace, DB lock, HikariCP, profiling links) without cluttered corporate chrome |
| **Splunk Observability** | Trace Waterfall & Service Map Bottleneck Cues | Chronological waterfall + visual red bottleneck/error propagation cues (`docs.splunk.com/observability/en/apm/traces/view-traces.html`) | Highlights critical path & error origin at a glance | Highlight critical-path spans and error-origin nodes in `TracesPage` & `TopologyPage` |

---

## 2. Target PulseTrace Visual Identity Proposal

### 2.1 Overall Design Language ("Precision Telemetry Glass")
- **Aesthetic Direction:** High-craft dark-first observability workspace (inspired by Datadog's cohesion + Linear/Grafana's restraint), avoiding neon/gaming glow bloat and generic SaaS card grids.
- **Surfaces & Depth:** Deep charcoal canvas (`#0b0e14`), layered neutral surfaces (`#121722` → `#181f2e`), crisp `1px` hairline borders (`rgba(148, 163, 184, 0.14)`), restrained elevation shadows, and subtle translucent sticky header (`backdrop-filter: blur(12px)`).
- **Typography:** `Inter` UI sans (`tabular-nums` enforced on all KPIs, latency percentiles, and table columns) + `JetBrains Mono` for Trace IDs, SQL fingerprints, log payloads, and YAML configs.

### 2.2 First-Class Dark & Light Mode Token System (Extending `frontend/src/styles/tokens.css`)
- **Dark Mode:** Canvas `#0b0e14`, Sider `#0e121b`, Surface `#121722`, Elevated `#181f2e`, Hover `#1e273a`, Text Primary `#f1f5f9`, Secondary `#94a3b8`, Muted `#64748b`.
- **Light Mode:** Canvas `#f5f7fb`, Sider `#ffffff`, Surface `#ffffff`, Elevated `#f1f5f9`, Hover `#e8edf5`, Text Primary `#0f172a`, Secondary `#475569`, Muted `#64748b`.
- **Semantic & Chart Palette (Colorblind-Safe):**
  - Primary Accent: `#6366f1` (Indigo) / Secondary `#06b6d4` (Cyan)
  - Status: Healthy `#10b981`, Warning `#f59e0b`, Critical `#ef4444`, Info `#3b82f6`
  - Multi-series Chart Palette (6-stop): `#6366f1`, `#06b6d4`, `#10b981`, `#f59e0b`, `#ec4899`, `#8b5cf6`
- **Persistence:** `localStorage` (`pulsetrace.theme`: `dark` | `light` | `system`) + `prefers-color-scheme` listener (already in `ThemeProvider.tsx`, needs Vitest fix).

### 2.3 Motion & Interaction Language (Aligned with `emil-design-eng`)
- **Curves & Timing:** `--pt-ease-out: cubic-bezier(0.23, 1, 0.32, 1)` (`140ms–200ms` hover/press/popover), `--pt-ease-drawer: cubic-bezier(0.32, 0.72, 0, 1)` (`240ms` drawers/modals).
- **Rules:** Animate only `transform` and `opacity` (never `width`/`height`/`all`); respect `prefers-reduced-motion` via `<MotionConfig reducedMotion="user">`; **do not** re-animate charts or `CountUp` KPIs on background data refreshes (causes visual noise during incident triage).
- **Live Indicators:** Subtle `6px` pulsing status dot on active auto-refresh/live-tail controls only.

### 2.4 Enterprise Interaction Patterns
- **Global Top Bar (Missing Today):** Unified **Time-Range Picker** (`15m`, `1h`, `6h`, `24h`, `7d`, custom + `Live / Pause`), **Environment Selector**, and **`⌘K` / `Ctrl+K` Command Palette** (jump to any service, trace ID, dashboard, DB target, or page).
- **Investigation Workspaces:** Resizable split panes (e.g., Trace Waterfall left + Span Attributes/Logs/Profiling right; DB Top SQL left + Explain/Locks right), contextual slide-over drawers, and URL-synced filter state for shareable incident links.

---

## 3. Visualization Specifications (Mapped Strictly to Part 1 APIs & Data)

| Visualization | Source API (Part 1) | Source Metric / Model | Unit & Aggregation | Dimensions / Filters | Tooltip & Drill-Down | Empty / Loading / Error |
|---|---|---|---|---|---|---|
| **Service RED & Day-Before Sparklines / Trends** | `GET /api/v1/telemetry/services`, `/services/timeseries` | `pulsetrace.spanmetrics.calls` (`otel_metrics_sum`) + `otel_traces` rollups | reqs, `%` err, `ms` (avg, P95); `1m`/`5m` buckets | `serviceName`, `environment`, `search`, `compareDayBefore` | Exact reqs, err%, avg/P95, day-before delta → Drill into Service Detail / Traces / Errors | Skeleton cards; `SamplingMetadataDto` badge (`PRE_TAIL_SAMPLED` vs `TAIL_SAMPLED_ROLLUP`); inline Alert |
| **Interactive Service Dependency Graph** | `GET /api/v1/topology`, `/topology/traces` | `TopologyGraphResponse` (`003_phase6_topology.sql`) | call count, error rate `%`, P95 `ms` | `environment`, `serviceName`, `dependencyType`, `health` | Edge reqs/err/P95 + node health → Click edge/node opens drawer with `/topology/traces` | Empty graph illustration; Cytoscape fit/zoom controls |
| **Trace Waterfall & Critical Path** | `GET /api/v1/telemetry/traces/{traceId}` | `TraceDetail` (`otel_traces`) | `ms` offset & duration; parent-child tree | `traceId`, span `kind`, `statusCode`, service | Span attrs, SQL/HTTP tags, events → Pivot to `/logs/by-trace/{traceId}` & `/profiling/trace-correlation` | Span skeleton rows; graceful missing-parent orphan handling |
| **JVM Heap / GC / HikariCP Timelines** | `GET /api/v1/jvm/overview` | `jvm.memory.*`, `jvm.gc.duration`, `jvm.thread.count`, `db.client.connections.*` | `MiB`, `ms`, `threads`, `connections` | `serviceName`, `environment`, time window | Active/idle/pending HikariCP + GC pause → Link to Alerts & RCA | Empty state if no JVM metrics ingested |
| **DBM Query Table, Locks & Safe EXPLAIN** | `GET /api/v1/dbm/targets/{id}/overview`, `/queries`, `/sessions`, `/investigation/*` | `DbmOverviewItem`, `DbmQuerySummaryItem`, `DbLockAndWaitInvestigationResponse` | calls, total/mean `ms`, wait count | `targetId`, `engine` (PG/MySQL/Redis/Oracle/MSSQL/Mongo), `sort` | Full normalized SQL, wait state, blocking chain graph → Link to `/traces/{traceId}` | Explicit `PARTIAL` permission/capability warning banner |
| **Infra Host & Container Utilization Grids** | `GET /api/v1/infra/hosts`, `/containers`, `/metrics`, `/topology` | `system.*`, `container.*` (`004_phase8_infra_logs_rum.sql`) | `%` CPU, `%` Mem, bytes/s | `hostName`, `containerName`, `environment` | Per-core/container breakdown → Pivot to hosted services | Empty/error alert per endpoint |
| **SLO Error Budget & Multi-Window Burn Rate** | `GET /api/v1/slos/{id}/status`, `/error-budget`, `/burn-rate`, `/history` | `SloStatusItem`, `SloHistoryItem` (`V10`) | `%` attainment, budget remaining `%`, burn multiplier | `sloId`, `serviceName`, `environment`, `window` | `5m/1h` fast burn vs `6h/24h` slow burn → Pivot to `/releases/deployments` & `/profiling/deployment-comparison` | Explicit `INSUFFICIENT_DATA` state |
| **Continuous Profiling Flamegraph & Diff** | `GET /api/v1/profiling/flamegraph`, `/compare`, `/deployment-comparison` | `PyroscopeFlamegraphResponse` | `ns`/`ms` (CPU), `KiB`/`MiB` (alloc) | `serviceName`, `profileType`, `from`/`to`, `traceId` | Self vs total %, delta % vs baseline → Focus/zoom frame + search highlight | Unavailable Pyroscope status banner via `/profiling/status` |
| **Unsupported / Future Visualizations** | **Missing Backend** | Real-time streaming tail (WS/SSE), OBI profile switcher, persisted RCA history | N/A | N/A | Marked **Future Work** (do not mock) | N/A |

---

## 4. Frontend Technology & Library Evaluation

| Library | Status | Recommendation | Rationale |
|---|---|---|---|
| `react 18.3.1`, `react-router-dom 6.28.0`, `@tanstack/react-query 5.62.7` | Installed | **RETAIN** | Modern, stable, already powers all 22 routes and server-state caching |
| `antd 5.22.5` + `@ant-design/icons` | Installed | **RETAIN** | Deep enterprise form/table/modal coverage; avoid adding competing UI kits (`shadcn`/`radix`) that fracture theming |
| `uplot 1.6.32` | Installed | **RETAIN (Primary Time-Series)** | Canvas-based, handles 100k+ points in `<5ms`; far faster than SVG libraries (`recharts`, `visx`) |
| `cytoscape 3.35.1`, `react-grid-layout 3.0.0`, `motion 15.0.3` | Installed | **RETAIN** | Proven for topology graphs, custom dashboards, and Emil Kowalski motion primitives |
| `orval 7.3.0` | Installed (Unused) | **ACTIVATE / REPLACE manual `client.ts`** | Generate typed hooks/models from `contracts/openapi/control-plane-v1.yaml` and split the 2,385-line `client.ts` |
| `@tanstack/react-table` + `@tanstack/react-virtual` | Missing | **ADD** | Essential for virtualizing 10k+ row Logs, Traces, Errors, and Top SQL tables without DOM lag |
| `cmdk` | Missing | **ADD** | Lightweight (`~4 KB`), accessible `⌘K` Command Palette (`Apache`/`MIT`, zero AntD conflict) |
| `react-resizable-panels` | Missing | **ADD** | Accessible split-pane investigation workspaces (Trace Waterfall + Span Details, Logs + Trace) |
| `echarts` | Missing | **EVALUATE / OPTIONAL ADD** | Only if latency heatmaps, stacked bar-line burn-rate, or treemaps are needed beyond `uplot` |
| `recharts` / `framer-motion` / `shadcn` | Not Installed | **REJECT** | SVG `recharts` lags on telemetry; `framer-motion` duplicates `motion`; `shadcn` conflicts with `antd` |

---

## 5. Frontend Performance Strategy & Targets

- **Current Bottlenecks:** `NO_VIRTUALIZATION` on Logs/Traces/Errors tables; DOM-based `FlamegraphExplorer` rendering every frame node; 2,385-line monolithic `client.ts`; no shared query time-window cache key.
- **Mitigations:**
  1. Virtualize Logs, Traces, Errors, and DB Query tables via `@tanstack/react-virtual` (target `<16ms` scroll frame time at 10,000 rows).
  2. Cap/virtualize or Canvas-render `FlamegraphExplorer` frames below `1px` width threshold.
  3. Keep `uplot` Canvas charts with backend time-bucketing (`ClickHouse` rollups `002`–`007`); enforce max 1,000–2,000 points per chart.
  4. Preserve route-level `React.lazy` code splitting + fix the 10 failing Vitest files as Priority 0.
- **Targets:** Route transition `<150ms` (cached) / `<500ms` (API); P95 table scroll frame `<16ms`; zero memory growth across 30-min polling sessions; `100%` Vitest pass rate.

---

## 6. Frontend Architecture Proposal

1. **Application Shell:** Retain `AppShell` 2-group sidebar + add **Global Context Bar** (Time-Range Picker, Environment selector, `⌘K` Command Palette trigger, Theme Switcher).
2. **Feature-Based Structure:** Refactor monolithic 600–870L page files into `src/features/<domain>/` (`components/`, `hooks/`, `types/`, `Page.tsx`), removing dead `UpcomingSectionPage.tsx`.
3. **API & State Layer:** Split `src/api/client.ts` into domain modules (or `orval` generated client from `contracts/openapi/control-plane-v1.yaml`) + URL search-param synchronization for global time/environment/filter state.
4. **Testing Architecture:** Stabilize all 17 Vitest suites (`10` currently failing due to `Suspense`/AntD async timing), enforce deterministic `waitFor`/mocked lazy resolution, and add Playwright E2E smoke coverage for core triage flows.
