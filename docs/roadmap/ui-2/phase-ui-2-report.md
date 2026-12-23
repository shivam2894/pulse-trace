# PulseTrace UI-2 — Main Overview Dashboard (UI-2A & UI-2B Master Report)

**Phase:** UI-2 (UI-2A Implementation + UI-2B Verification & Polish)  
**Final Disposition:** **PASS WITH QUALIFICATIONS** (live backend was not running locally during Playwright QA, so live-backend Playwright verification is marked Not Run; all mocked Vitest and Playwright checks passed after the final edit)  
**Branch / Baseline:** `main` (`2f9df5c`)  
**Scope:** Frontend-only Overview Dashboard, data orchestration, Vitest suite, Playwright visual/a11y/data-isolation QA, and defect remediation.

---

## 1. Executive Summary

UI-2 delivers PulseTrace's operational landing page (`OverviewPage` at `/` and `/overview`) on top of the Precision Telemetry Glass design system, five-domain `AppShell`, `GlobalContext`, and ReactBits/Cinematic UI foundations established in UI-1A through UI-1C.

---

## 2. Final Disposition

**PASS WITH QUALIFICATIONS**
- **Verified Passing:** TypeScript (`0` errors), Vite production build (`3,639` modules), Vitest (`21/21` files, `55/55` tests), Playwright mocked-API QA (`8/8` viewport/theme combinations, rapid-switch data isolation, partial-failure retry, reduced-motion, DOM/ARIA accessibility audit, zero console/page errors).
- **Qualification:** `LIVE_BACKEND=0` on `127.0.0.1:8080` during UI-2B QA, so live end-to-end backend Playwright verification was **Not Run** in this session.

---

## 3. Dashboard Architecture & Information Hierarchy

1. **Section A — Dashboard Header (`PageHeader`)**: `Overview` title, `Observe / Overview` breadcrumb, last-refreshed timestamp, `Off` / `30s` / `60s` auto-refresh `<Segmented>`, and scoped `Refresh` button (without duplicating `GlobalContextBar`).
2. **Section B — Platform Health Summary**: 4-column responsive KPI grid (`Monitored Services`, `Firing Alerts`, `Request Volume`, `Configured SLOs`).
3. **Section C — Golden Signals**: 2×2 responsive grid (`Request Throughput`, `Latency`, `Error Rate`, `Saturation (Host & JVM Pool)`).
4. **Sections D & E — Service Health Overview & Active Alerts**: Degraded-first service table alongside severity-prioritized firing alerts.
5. **Sections F & G — Infrastructure/Runtime Health & Telemetry Pipeline Health**: Hosts, JVM/HikariCP, Databases, Agent Fleet status, and explicit `Not Configured / Backend API Pending` notice for Collector/OBI ingestion metrics.
6. **Sections H & I — Recent Investigations & Quick Navigation**: Recent error groups, recent deployments, and permission-gated route shortcuts.

---

## 4. Backend Capability Inventory (for Overview)

- **Connected:** Service RED inventory, aggregated service time series, firing alert instances, SLO definitions, infra hosts, JVM/HikariCP overview, DB targets, OpAMP/Java fleet inventory, error groups, deployment markers.
- **Unavailable / Not Exposed:** Collector/OBI ingestion-rate & drop telemetry endpoint (explicitly marked `Not Configured / Backend API Pending`).

---

## 5. API-to-Widget Mapping Table

| Widget | Endpoint | Method | Data Source (DTO/Response) | Context (Time/Env Support) | Status (Connected/Partial/Unavailable) | Limitation |
|---|---|---|---|---|---|---|
| Platform Health Summary & Service Health Overview | `/api/v1/telemetry/services` | `GET` | `ServiceSummaryItem[]` (`fetchTelemetryServices`) | `from`, `to`, `environment` | Connected | Classifies health from real `errorRate` / `requestCount`; no synthetic composite score. |
| Golden Signals — Throughput, Latency & Error Rate | `/api/v1/telemetry/services/timeseries` | `GET` | `ServiceTimeSeriesResponse` (`fetchTelemetryServiceTimeSeries`) | `from`, `to`, `environment` | Connected | Plots supported `requestCount`, `avgLatencyMs`, `p95LatencyMs`, `errorRate` (`p50`/`p99` not fabricated). |
| Golden Signals — Saturation & Infra Hosts | `/api/v1/infra/hosts` | `GET` | `HostSummaryItem[]` (`getInfraHosts`) | `from`, `to` | Connected | Host metrics endpoint has no `environment` query filter. |
| Golden Signals — Saturation & JVM / HikariCP | `/api/v1/jvm/overview` | `GET` | `JvmOverviewItem` (`getJvmOverview`) | `from`, `to`, `environment` | Connected | Requires JVM telemetry samples; displays `—` when `sampleCount === 0`. |
| Active Alerts & Incidents | `/api/v1/alerts/instances?state=FIRING` | `GET` | `AlertInstanceItem[]` (`listAlertInstances`) | Global (`state=FIRING`) | Connected | Endpoint does not filter by `from`/`to`/`environment`; sorted `CRITICAL` → `WARNING` → `INFO`. |
| Configured SLOs KPI | `/api/v1/slos` | `GET` | `SloItem[]` (`listSlos`) | Global | Partial | Displays configured SLO count + link to `/slos`; avoids N+1 `/slos/:id/status` calls. |
| Databases Health Summary | `/api/v1/dbm/targets` | `GET` | `DbTargetItem[]` (`listDbTargets`) | Global | Partial | Displays target count, `enabled`, and `lastScrapeStatus` failures; avoids N+1 `/overview` calls. |
| Telemetry Pipeline — Agent Fleet | `/api/v1/fleet/agents` | `GET` | `UnifiedFleetInventoryResponse` (`listFleetAgents`) | Global | Connected | Shows real `onlineAgents`, `staleAgents`, `offlineAgents` counts. |
| Telemetry Pipeline — Collector / OBI Ingestion | — | — | — | — | Unavailable | Explicitly renders `Not Configured / Backend API Pending` (no backend API). |
| Recent Errors | `/api/v1/telemetry/errors` | `GET` | `ErrorGroupSearchResponse` (`fetchTelemetryErrors`) | `from`, `to`, `environment`, `limit=5` | Connected | Links to `/errors` filtered by service. |
| Recent Deployments | `/api/v1/releases/deployments` | `GET` | `DeploymentMarkerItem[]` (`listDeployments`) | `environment`, `limit=5` | Connected | Endpoint filters by `environment` and `limit` (no `from`/`to` params). |

---

## 6. Actual Endpoints & DTOs Used

All requests route through `frontend/src/api/core/httpClient.ts` (`/api/v1` base) and typed DTOs in `frontend/src/api/types.ts`:
`ServiceSummaryItem`, `ServiceTimeSeriesResponse`, `ServiceTimeSeriesPoint`, `AlertInstanceItem`, `SloItem`, `HostSummaryItem`, `JvmOverviewItem`, `DbTargetItem`, `UnifiedFleetInventoryResponse`, `ErrorGroupSearchResponse`, `DeploymentMarkerItem`.

---

## 7. Widget Implementation Summary

- `useOverviewData.ts` centralizes all 10 Overview TanStack Query hooks (`['overview', ...]`), sharing `servicesQuery`, `hostsQuery`, `jvmQuery`, and `alertsQuery` across multiple widgets to eliminate duplicate requests and N+1 calls.
- Each section renders independent `TelemetrySkeleton` loading states, isolated `Alert` + `Retry` error states, calm `Empty` states, and defensive optional chaining (`?.summary?.`, `?.overview?.`) so malformed or empty payloads never crash the page.

---

## 8. Verification & Real-Data Integration Evidence

| Verification Tier | Scope | Result | What It Proves |
|---|---|---|---|
| **Vitest with mocked APIs** | `OverviewPage.test.tsx` + 20 existing suites (`55` tests) | **Passed (21/21 files, 55/55 tests)** | Component behavior, `GlobalContext` propagation, partial failure isolation, loading skeletons, scoped refresh, permission gating. |
| **Playwright with mocked APIs** | `vite preview` + Chrome headless across 8 viewport/theme pairs + rapid switching + partial failure + reduced motion | **Passed (8/8 viewports, 0 console/page errors)** | Responsive layout, dark/light contrast, unclipped chart axes, stale-response protection, isolated retry, DOM/ARIA accessibility. |
| **Playwright with live backend** | Full-stack browser run against `127.0.0.1:8080` | **Not Run (`LIVE_BACKEND=0`)** | Actual Spring Boot + ClickHouse + PostgreSQL end-to-end integration was not active in this session. |

---

## 9. Missing or Unavailable Backend Capabilities

- Collector/OBI ingestion throughput, queue depth, and drop-rate metrics have no backend REST endpoint and are rendered explicitly as `Not Configured / Backend API Pending`.

---

## 10. GlobalContext Integration & Data-Isolation Verification

- **Query Key Scoping:** `contextKey = { range, from, to, env }` ensures TanStack Query isolates responses per context.
- **Playwright Rapid-Switching Test:** With `environment=prod` delayed by `450 ms`, switching immediately to `staging` resulted in `stagingVisible: true`, `lateProdOverwroteStaging: false`, and `urlSyncedToStaging: true`.

---

## 11. Chart & Metric Visualization Implementation

- Uses `UPlotTimeSeriesChart` + `CHART_PALETTE` for Request Throughput (`rpm`), Latency (`avgLatencyMs` & `p95LatencyMs`), and Error Rate (`%`).
- **UI-2B Visual Defect Found & Fixed:** Initial `dark-desktop-overview.png` showed Y-axis labels (`100 rpm`, `100 ms`) clipped on the left edge under uPlot's default 50px axis width. Fixed in `UPlotTimeSeriesChart.tsx` (`size: unit ? 64 : 52`) and re-verified visually in `dark-desktop-overview-fixed.png`.

---

## 12. Responsive & Theme Support

- Verified in Playwright across `1440×900`, `1280×800`, `768×1024`, and `390×844` in both Dark (`#0b0e14` / `#121722`) and Light (`#f5f7fb` / `#ffffff`) themes with `overflowX: false` on all 8 combinations.

---

## 13. ReactBits & Cinematic UI Usage

- Reused `MetricCard` (`SpotlightCard` + `CountUp`), `StatusBadge` (semantic glyphs + live pulse dot), `TelemetrySkeleton`, `PageHeader`, and `--pt-ambient-glow` canvas depth from UI-1B/UI-1C.

---

## 14. Accessibility & Reduced-Motion Verification

- **Tooling Note:** `axe-core` is not installed in `frontend/node_modules` or `synthetic-runner/node_modules` (no new dependency added per guardrail).
- **Playwright DOM & ARIA Audit:**
  - Dark & Light: `hasMainLandmark: true`, `hasBannerLandmark: true`, `hasNavLandmark: true`, `hasContextRegion: true`, `unlabeledButtons: 0`, `statusBadgesWithTextAndGlyph: 6`.
- **Reduced Motion (`reducedMotion: 'reduce'`):** `reducedMediaMatches: true`, `cardTransitionDuration: "0.12s"`.

---

## 15. Performance Measurements & Methodology

- **Methodology:** Measured in headless Chrome against `vite preview` (`1440×900` dark) with mocked `/api/v1/**` responses (reflects frontend bundle/render performance, NOT production backend latency).
- **Observed Results (Mocked APIs):**
  - `initialLoadAndIdleMs`: `1417 ms`
  - `totalApiRequestsOnMount`: `12`
  - `duplicateEndpointsOnMount`: `[]` (`0` duplicates)
  - `uplotCanvasesRendered`: `3`
- **Production Bundle Sizes (`vite build` after final edit):**
  - `dist/index.html`: `1.74 kB` (`gzip: 0.69 kB`)
  - `dist/assets/index-CpNrAVxL.css`: `17.30 kB` (`gzip: 4.83 kB`)
  - `dist/assets/OverviewPage-Q2BhnC0m.js`: `22.82 kB` (`gzip: 6.29 kB`)
  - `dist/assets/index-BFdNo4Lh.js`: `196.75 kB` (`gzip: 63.67 kB`)

---

## 16. Files Created, Modified, and Removed

- **Created:**
  - `frontend/src/hooks/useOverviewData.ts`
  - `frontend/src/pages/OverviewPage.tsx`
  - `frontend/src/pages/OverviewPage.test.tsx`
  - `docs/roadmap/ui-2/phase-ui-2-report.md`
- **Modified:**
  - `frontend/src/App.tsx`
  - `frontend/src/components/AppShell.tsx`
  - `frontend/src/components/CommandPalette.tsx`
  - `frontend/src/components/UPlotTimeSeriesChart.tsx`
- **Removed:** None.

---

## 17. Dependency Changes & Rationale

- **None.** All UI-2 capabilities were built using existing verified dependencies.

---

## 18. Test Results

- `cd frontend && npx tsc --noEmit`: **0 errors**
- `cd frontend && npm test`: **Test Files 21 passed (21) | Tests 55 passed (55)** (`Duration 97.96s`, 0 failures, 0 skipped)
- `cd frontend && npm run build`: **Passed** (`3,639` modules transformed)

---

## 19. Browser QA Results

- **8 Viewport × Theme Combinations:** All 8 passed (`overflowX: false`, `uplotCanvases: 3`, `hasOverviewHeading: true`, `0` console errors, `0` page errors).
- **Empty/Malformed Payload Resilience Fix:** Testing empty `[]` fallbacks caught missing optional chaining on `jvmQuery.data?.summary?.memoryUtilizationPct` and `fleetQuery.data?.overview?.onlineAgents`. Both were fixed in `OverviewPage.tsx` and re-verified with `0` page errors.

---

## 20. Known Limitations

- Live-backend Playwright verification was not run because `127.0.0.1:8080` was offline during this session.
- `axe-core` automated WCAG scanning was not run because `axe-core` is not installed in the workspace.

---

## 21. Confirmation of Untouched Non-Frontend Areas

Confirmed: zero backend Java code, REST contracts, database schemas, Flyway/ClickHouse migrations, collectors, or infrastructure files were modified, and no git commit/push/PR/workflow dispatch was executed.

---

## 22. Recommendation for Next Roadmap Phase

Proceed to **UI-3 — Service Hub & Topology** (`ServicesPage`, `TopologyPage`, `ApplicationDetailPage` modernization) when ready.
