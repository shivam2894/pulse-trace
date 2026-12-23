# PulseTrace UI-3 — Service Hub & Topology (UI-3A & UI-3B Master Report)

**Phase:** UI-3 (UI-3A Implementation + UI-3B Verification & Closure)  
**Final Disposition:** **PASS WITH QUALIFICATIONS** (mocked Vitest and Playwright QA passed; live-backend Playwright QA was **Not Run** because `127.0.0.1:8080` was offline)  
**Branch / Baseline:** `main` (`2f9df5c`)  
**Scope:** Frontend-only Service Hub (`ServicesPage`), dedicated telemetry Service Detail (`ServiceDetailPage`), `ApplicationDetailPage` preservation, interactive `TopologyPage` enhancements, Vitest suite, and Playwright QA.

---

## 1. Executive Summary

UI-3 transforms PulseTrace's service and dependency workflows into an integrated, `GlobalContext`-synchronized observability experience while preserving the strict architectural boundary between **Control Plane Applications** (`/applications/:applicationId`) and **Monitored Telemetry Services** (`/services/:serviceName`).

---

## 2. Final Disposition

**PASS WITH QUALIFICATIONS**
- **Verified Passing:** TypeScript (`0` errors), Vite production build (`3,641` modules), Vitest (`22/22` files, `58/58` tests), Playwright mocked-API QA (`32` viewport/theme/route checks across `1440×900`, `1280×800`, `768×1024`, `390×844` × dark/light, `ServiceDetailPage` rapid-switch isolation, 25-node `TopologyPage` interactions & `Dependencies Table`, reduced-motion, DOM/ARIA accessibility).
- **Qualifications:** Live-backend Playwright verification was **Not Run** (`LIVE_BACKEND=0` on `127.0.0.1:8080`); `axe-core` was not installed in the workspace so a Playwright DOM/ARIA audit was performed instead.

---

## 3. Scope & Prerequisites

- Verified UI-3A prerequisites (`tsc --noEmit` 0 errors, Vitest `22/22` files / `58/58` tests, Vite build clean) before UI-3B.
- Preserved all existing uncommitted work across phases and UI-0 through UI-2.

---

## 4. `ServicesPage` Architecture

- Integrated `useGlobalContext()` (`timeRange`, `fromIso`, `toIso`, `environment`) with URL query sync.
- Added `classifyServiceHealth()` (`frontend/src/utils/serviceHealth.ts`) + `StatusBadge` column + `Health` filter + degraded-first sorting (`CRITICAL` → `DEGRADED` → `NO_DATA` → `HEALTHY`).
- Preserved `Day-before` comparison toggle, `DeltaBadge`, `ThroughputSparkline`, `UPlotTimeSeriesChart`, `Deployment Markers`, and `sampling-population-badge`.

---

## 5. `ApplicationDetailPage` Architecture

- Preserved `/applications/:applicationId` (`ApplicationDetailPage.tsx`) completely untouched: application identity, API key management, environment association, Java Agent configuration, agent heartbeats, and polyglot onboarding remain intact.
- Dedicated telemetry Service Detail lives separately at `/services/:serviceName` (`ServiceDetailPage.tsx`).

---

## 6. `TopologyPage` Architecture

- Integrated `useGlobalContext()` and URL `?focusService=` support.
- Retained Cytoscape.js interactive graph (`breadthfirst` layout, health border colors, node/edge selection, `Zoom In`, `Zoom Out`, `Fit Graph`, `Reset View`, `1-Hop`/`2-Hop` depth, dependency type & health filters).
- Added client-side node search, Incoming & Outgoing dependency lists + `Open Service Detail` + `Focus 1-Hop` in the inspector, explicit `Topology Data Unavailable` empty state, and an accessible `Dependencies Table`.

---

## 7. Service Inventory Capability Summary

- Health counts (`healthy`, `degraded`, `critical`, `no data`), total requests, overall failed rate (`—` when zero traffic), peak P95 latency, search, sorting, health & environment filters, and direct links to `/services/:serviceName`, `/traces?service=...`, and `/topology?focusService=...`.

---

## 8. Service Detail & Application Detail Capability Summary

- **`ServiceDetailPage` (`/services/:serviceName`):** Service identity, health badge, environment, RED KPIs (explicitly noting `P50/P99 not exposed by summary DTO`), `UPlotTimeSeriesChart` trends with day-before overlay, 1-hop incoming/outgoing dependencies, recent errors, recent deployments, and investigation links (`Traces`, `Errors`, `Logs`, `Alerts`, `Profiling`, `JVM`, `Infrastructure`, `Databases`).
- **`ApplicationDetailPage` (`/applications/:applicationId`):** Unchanged Control Plane management.

---

## 9. Topology Capability Summary

- Directional service/database/cache/messaging/external dependency visualization, node/edge inspection, related traces drill-down, accessible `Dependencies Table`, and honest `Topology Data Unavailable` state when no edges exist.

---

## 10. API-to-UI Mapping

| Page / Widget | Endpoint | HTTP Method | DTO / Response | Time Filter | Environment Filter | Status | Limitation |
|---|---|---|---|---|---|---|---|
| `ServicesPage` Inventory & KPIs | `/api/v1/telemetry/services` | `GET` | `ServiceSummaryItem[]` | Yes (`from`, `to`) | Yes (`environment`) | Connected | No technology/ownership metadata; no `P50`/`P99`. |
| `ServicesPage` & `ServiceDetailPage` Trends | `/api/v1/telemetry/services/timeseries` | `GET` | `ServiceTimeSeriesResponse` | Yes (`from`, `to`) | Yes (`environment`) | Connected | Exposes `avgLatencyMs` and `p95LatencyMs` only. |
| `ServiceDetailPage` 1-Hop Dependencies | `/api/v1/topology` | `GET` | `TopologyGraphResponse` | Yes (`from`, `to`) | Yes (`environment`) | Connected | Tail-sampled trace-derived edges. |
| `ServiceDetailPage` Recent Errors | `/api/v1/telemetry/errors` | `GET` | `ErrorGroupSearchResponse` | Yes (`from`, `to`) | Yes (`environment`) | Connected | Scoped by `service` and `limit=5`. |
| `ServiceDetailPage` Deployments | `/api/v1/releases/deployments` | `GET` | `DeploymentMarkerItem[]` | No | Yes (`environment`) | Partial | Supports `serviceName`, `environment`, `limit` (no `from`/`to`). |
| `TopologyPage` Graph & Dependencies Table | `/api/v1/topology` | `GET` | `TopologyGraphResponse` | Yes (`from`, `to`) | Yes (`environment`) | Connected | Explicit `Topology Data Unavailable` when `nodes` is empty. |
| `TopologyPage` Related Traces | `/api/v1/topology/traces` | `GET` | `TraceSummaryItem[]` | Yes (`from`, `to`) | Yes (`environment`) | Connected | Loaded on node/edge selection (`limit=8`). |
| `ApplicationDetailPage` | `/api/v1/applications/:id` (+ keys, agents, config) | `GET`/`POST`/`PUT` | `ApplicationDetail`, `ApiKeySummary[]`, etc. | N/A | Per-config | Connected | Control Plane entity, preserved untouched. |

---

## 11. Actual Endpoints & DTOs

- `/api/v1/telemetry/services` (`ServiceSummaryItem[]`)
- `/api/v1/telemetry/services/timeseries` (`ServiceTimeSeriesResponse`)
- `/api/v1/telemetry/errors` (`ErrorGroupSearchResponse`)
- `/api/v1/releases/deployments` (`DeploymentMarkerItem[]`)
- `/api/v1/topology` (`TopologyGraphResponse`)
- `/api/v1/topology/traces` (`TraceSummaryItem[]`)

---

## 12. Real-Data Integration Evidence

| Verification Tier | Scope | Result | Notes |
|---|---|---|---|
| **Vitest with mocked APIs** | `Ui3aServiceHubAndTopology.test.tsx`, `Phase4Pages.test.tsx`, `Phase6Pages.test.tsx`, `AppConsole.test.tsx` + all 18 other suites | **Passed (22/22 files, 58/58 tests)** | Verifies health classification, navigation, empty/error states, and existing Control Plane regression. |
| **Playwright with mocked APIs** | `vite preview` + Chrome headless across 4 routes × 4 viewports × 2 themes + 25-node topology + stale-switch isolation + reduced motion | **Passed (32/32 viewport checks, `0` page errors)** | Verifies layout, Cytoscape & uPlot rendering, interactions, accessibility, and stale-data prevention. |
| **Playwright with live backend** | Live Spring Boot + ClickHouse on `127.0.0.1:8080` | **Not Run (`LIVE_BACKEND=0`)** | Live backend was not running during QA. |

---

## 13. GlobalContext Integration

- `ServicesPage`, `ServiceDetailPage`, and `TopologyPage` all read and synchronize `timeRange`, `fromIso`, `toIso`, and `environment` via `useGlobalContext()`, keeping URL query parameters (`range`, `from`, `to`, `env`) consistent across navigation.

---

## 14. Data Isolation Verification

- **Rapid Service Switch Test (Playwright):** Delayed `/api/v1/telemetry/services?search=checkout-service` by `400 ms` and navigated immediately to `/services/auth-service`. Verified `authHeadingVisible: true` and `staleCheckoutNotShown: true`.

---

## 15. Graph Data Integrity

- Every Cytoscape node and edge renders strictly from `TopologyGraphResponse.nodes` and `TopologyGraphResponse.edges`.
- Zero synthetic edges or inferred metrics are generated; empty graphs render `"Topology Data Unavailable — No topology nodes or edges discovered for the selected window."`.

---

## 16. Responsive & Theme QA

- Verified `overflowX: false` across all 32 combinations (`1440×900`, `1280×800`, `768×1024`, `390×844` × `dark`/`light` × `/services`, `/services/checkout-service`, `/applications/app-1`, `/topology`), with `uplotCount: 3` on `/services` and `/services/checkout-service`, and `cyCanvasRendered: true` on `/topology`.

---

## 17. Accessibility Results

- `axe-core` is **not installed** in the workspace (no dependency added per guardrail).
- Playwright DOM/ARIA audit on `/topology` (1440×900 dark): `hasMain: true`, `hasHeader: true`, `unlabeledButtons: 0`, `hasTableAlternative: true` (`Dependencies Table (24)`).
- `StatusBadge` pairs color with semantic glyphs and text labels on all service and topology health indicators.

---

## 18. Reduced-Motion Results

- Playwright `reducedMotion: 'reduce'` (`1440×900` dark on `/services`): `reducedMediaMatches: true`, `cardTransitionDuration: "0.12s"`.

---

## 19. Performance Methodology & Measurements

- **Methodology:** Headless Chrome against `vite preview` (`1440×900` dark) with mocked `/api/v1/**` responses (measures frontend rendering/graph initialization, NOT production backend latency).
- **25-Node / 24-Edge Topology (`TopologyPage`):**
  - `topo25LoadMs`: `1368 ms`
  - `apiRequestsOnMount`: `5`
  - `nodes25Rendered`: `true` (`Dependencies Table (24)` visible)

---

## 20. Playwright Browser QA Results

- Screenshots captured under `/tmp/ui3b-qa-screenshots/` (`dark-desktop-_services.png`, `dark-desktop-_services_checkout-service.png`, `dark-desktop-topology-25.png`, `dark-mobile-_topology.png`) and visually inspected.
- Zero `pageErrors` across all runs; `consoleErrors: []` on `/services`, `/services/checkout-service`, and `/topology`.

---

## 21. Vitest, TypeScript & Build Results

- `cd frontend && npx tsc --noEmit`: **0 errors**
- `cd frontend && npm test`: **Test Files 22 passed (22) | Tests 58 passed (58)** (`Duration 99.21s`, 0 failures, 0 skipped)
- `cd frontend && npm run build`: **Passed** (`3,641` modules, `ServiceDetailPage-D9-TPx7T.js` `10.34 kB`, `TopologyPage-DIqxtQdU.js` `12.24 kB`)

---

## 22. Defects Found & Fixed

- No code defects surfaced in `ServicesPage`, `ServiceDetailPage`, or `TopologyPage` during UI-3B browser QA.
- In UI-3A verification, preserved `Phase6Pages.test.tsx`'s expected empty-topology phrasing (`"No topology nodes or edges discovered"`) alongside the explicit `"Topology Data Unavailable"` prefix.

---

## 23. Files Created, Modified & Removed (UI-3A + UI-3B)

- **Created:**
  - `frontend/src/utils/serviceHealth.ts`
  - `frontend/src/pages/ServiceDetailPage.tsx`
  - `frontend/src/__tests__/Ui3aServiceHubAndTopology.test.tsx`
  - `docs/roadmap/ui-3/phase-ui-3-report.md`
- **Modified:**
  - `frontend/src/App.tsx`
  - `frontend/src/components/AppShell.tsx`
  - `frontend/src/pages/ServicesPage.tsx`
  - `frontend/src/pages/TopologyPage.tsx`
- **Removed:** None.

---

## 24. Dependency Changes

- **None.** Existing Cytoscape (`^3.35.1`), uPlot (`^1.6.32`), Ant Design (`^5.22.5`), TanStack Query (`^5.62.7`), and Motion (`^15.0.3`) packages were reused.

---

## 25. Known Limitations & Missing Backend Capabilities

- `ServiceSummaryItem` does not expose service technology/runtime, ownership, `P50`, or `P99` percentiles.
- Live-backend Playwright verification was not run (`LIVE_BACKEND=0`).
- `axe-core` automated scanning was not run because `axe-core` is not installed.

---

## 26. Confirmation of Untouched Non-Frontend Areas

Confirmed: zero backend Java code, REST contracts, database schemas, Flyway/ClickHouse migrations, collectors, or infrastructure files were modified, and no git commit/push/PR/workflow dispatch was executed.

---

## 27. Recommendation for UI-4

Proceed to **UI-4 — Distributed Tracing, Error Investigation & Log Explorer Modernization** when authorized.
