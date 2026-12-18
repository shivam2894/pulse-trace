# PulseTrace APM — Phase 6 Completion Report

**Phase:** Phase 6 — Dynamic Service Topology, Custom Dashboards & Safe Query Builder  
**Status:** **PASS**  
**Date:** 2026-12-16  
**Repository:** `/Users/shivam/Desktop/APM_Tool` (all changes left uncommitted in working tree per Phase 6 instructions)

---

## 1. Executive Summary

Phase 6 transforms PulseTrace from an application/trace investigation tool into a service-level observability platform by delivering:

1. **Phase 6A — Dynamic Service Topology Map:** Telemetry-derived dependency graph (`SERVICE`, `DATABASE`, `CACHE`, `MESSAGING`, `EXTERNAL`) backed by ClickHouse `otel_service_edges_1m` (`AggregatingMergeTree` + materialized view), `CLIENT`/`SERVER` edge deduplication, health thresholds (`HEALTHY`, `DEGRADED`, `ERROR`), depth & filter controls, and an interactive **Cytoscape.js** graph with a Node & Edge Inspector linking directly to `/traces?traceId=...`.
2. **Phase 6B — Custom Dashboards:** PostgreSQL-persisted dashboards (`V3__phase6_dashboards.sql`) with `PRIVATE` (owner-only) and `TENANT` (shared) visibility, full CRUD + duplicate endpoints, and a **react-grid-layout** (`ResponsiveGridLayout` v3.0.0) drag-and-drop/resize canvas supporting `KPI`, `LINE`, `AREA`, `BAR`, `TABLE`, and `TOP_N` panels with **uPlot** charts.
3. **Phase 6C — Safe Structured Query Builder:** Allowlisted, parameterized ClickHouse query execution (`SERVICE_RED`, `ERROR_COUNTS`, `JVM_METRICS`) with automatic rollup resolution (`1m` / `10m` / `1h`), tenant isolation, zero arbitrary SQL execution, and live preview with query explanation and `executionMs`.

---

## 2. Architecture Evolution Assessment

- **Storage & Query Split Preserved:** ClickHouse stores high-volume telemetry (`otel_service_edges_1m`, `otel_service_red_{1m,10m,1h}`, `otel_error_counts_{1m,1h}`, `otel_metrics_gauge`); PostgreSQL stores control-plane dashboard metadata (`dashboards` table with `config_json JSONB`).
- **Modular Monolith Retained:** Topology aggregation (`ClickHouseTopologyService`), Query Builder execution (`ClickHouseQueryBuilderService`), and Dashboard CRUD (`DashboardService`) fit cleanly into `apm-storage` and `apm-control-plane` without premature microservice extraction, while keeping ClickHouse and PostgreSQL query paths strictly separated.
- **Safety Boundary:** `ClickHouseQueryBuilderService` rejects any non-allowlisted `dataSource`, `metric`, `aggregation`, `groupBy`, or `filter.field` with HTTP `400 Bad Request` (`IllegalArgumentException` mapped by `GlobalExceptionHandler`), preventing SQL injection or unbounded table scans.

---

## 3. OSS Reuse & Dependencies Added

| Capability | Library / Component | Reuse Strategy | Location |
|---|---|---|---|
| Graph Visualization | `cytoscape` + `@types/cytoscape` | Direct Reuse | `frontend/package.json`, `TopologyPage.tsx` |
| Dashboard Grid Layout | `react-grid-layout` (`3.0.0`) + `@types/react-grid-layout` | Direct Reuse | `frontend/package.json`, `DashboardsPage.tsx` |
| Time-Series Panels | `uPlot` (`UPlotTimeSeriesChart.tsx`) | Existing OSS Reuse | `frontend/src/components/QueryBuilderPanel.tsx` |
| Edge Rollup Aggregation | ClickHouse `AggregatingMergeTree` + MV | Native Storage Engine | `infra/clickhouse/migrations/003_phase6_topology.sql` |

---

## 4. Database & Telemetry Schema Changes

### 4.1 ClickHouse Migration (`003_phase6_topology.sql`)
- File: `infra/clickhouse/migrations/003_phase6_topology.sql`
- Table: `apm_telemetry.otel_service_edges_1m` (`ENGINE = AggregatingMergeTree()`)
- Ordering Key: `ORDER BY (tenant_id, environment, source_service, target_node, dependency_type, bucket_1m)` (tenant-leading).
- Materialized View: `apm_telemetry.otel_service_edges_1m_mv` extracts `CLIENT` / `PRODUCER` / `INTERNAL` spans with `db.system`, `messaging.system`, `peer.service`, `server.address`, `http.host`, or `net.peer.name`, and uses `quantileState(0.95)(Duration / 1e6)` for accurate P95 latency merge states.
- Applied and backfilled against the live `apm-clickhouse` container.

### 4.2 PostgreSQL Flyway Migration (`V3__phase6_dashboards.sql`)
- File: `backend/apm-control-plane/src/main/resources/db/migration/V3__phase6_dashboards.sql`
- Table: `dashboards` (`id UUID PK`, `tenant_id`, `name`, `description`, `visibility IN ('PRIVATE', 'TENANT')`, `owner_username`, `config_json JSONB`, `created_at`, `updated_at`).

---

## 5. Backend Implementation Summary

### 5.1 Topology (`apm-storage` + `apm-control-plane`)
- `TopologyDtos.java`, `ClickHouseTopologyService.java`, `TopologyController.java`
- Endpoints:
  - `GET /api/v1/topology` — supports `from`, `to`, `environment`, `service`, `depth` (1–3), `dependencyType`, `health`, `search`; deduplicates `CLIENT`/`SERVER` spans, computes RPM, avg/P95 latency, error rate, and health (`ERROR >= 5% or P95 >= 2000ms`; `DEGRADED >= 1% or P95 >= 500ms`), and includes tail-sampling metadata (`TAIL_SAMPLED_TOPOLOGY`).
  - `GET /api/v1/topology/traces` — returns recent `traceId` links for a selected node or edge.

### 5.2 Custom Dashboards (`apm-control-plane`)
- `DashboardEntity.java`, `DashboardRepository.java`, `DashboardDtos.java`, `DashboardService.java`, `DashboardController.java`
- Endpoints (`/api/v1/dashboards`): `GET` list, `POST` create, `GET /{id}`, `PUT /{id}`, `DELETE /{id}`, `POST /{id}/duplicate`.
- Access control: `PRIVATE` dashboards are readable/modifiable/deletable only by `ownerUsername`; `TENANT` dashboards are shared across the tenant.

### 5.3 Safe Structured Query Builder (`apm-storage` + `apm-control-plane`)
- `QueryBuilderDtos.java`, `ClickHouseQueryBuilderService.java`, `QueryBuilderController.java`
- Endpoints:
  - `GET /api/v1/query-builder/metadata` — returns allowlisted data sources (`SERVICE_RED`, `ERROR_COUNTS`, `JVM_METRICS`), metrics, aggregations, dimensions, and discovered environments/services.
  - `POST /api/v1/query-builder/execute` — executes parameterized ClickHouse queries, selects `1m`/`10m`/`1h` resolution automatically (`AUTO`), and returns `series`, `rows`, `scalarValue`, `resolutionUsed`, `explanation`, and `executionMs`.

---

## 6. Frontend Implementation Summary

- **API Client:** `frontend/src/api/client.ts` extended with Topology, Dashboard, and Query Builder DTOs and methods.
- **Navigation & Routing:** `frontend/src/components/AppShell.tsx` and `frontend/src/App.tsx` wired with `/topology` (`Service Topology`) and `/dashboards` + `/dashboards/:dashboardId` (`Dashboards`).
- **Topology Page (`frontend/src/pages/TopologyPage.tsx`):** Cytoscape.js graph, `Tail-Sampled Topology` badge, KPI `MetricCard`s, depth/environment/service/type/health filters, Node & Edge Inspector with trace links (`/traces?traceId=...`), and permanently mounted Cytoscape container (`cyContainerRef` with overlay `<Spin>` / `<Empty>`) to prevent React/Cytoscape DOM reconciliation conflicts.
- **Dashboards & Query Builder (`frontend/src/pages/DashboardsPage.tsx`, `frontend/src/components/QueryBuilderPanel.tsx`):** Dashboard list, create/duplicate/delete, `ResponsiveGridLayout` (`useContainerWidth`) drag-and-drop/resize editor, `KPI`/`LINE`/`AREA`/`BAR`/`TABLE`/`TOP_N` visualizations, and Query Builder preview modal.

---

## 7. Verification Evidence

### 7.1 Backend Integration & Unit Tests (`mvn test package`)
- Command: `mvn test package` (run against live PostgreSQL on `:5433` and ClickHouse on `:8123`).
- Result: **23/23 tests passed, 0 failures, BUILD SUCCESS**, including `Phase6TopologyDashboardsQueryBuilderTest` (3 integration tests covering topology deduplication/depth/tenant isolation, dashboard `PRIVATE`/`TENANT` access & CRUD, and query builder allowlist rejection & execution).

### 7.2 Frontend Unit & Integration Tests (`npm test && npm run build`)
- Command: `cd frontend && npm test && npm run build`
- Result: **5 test files passed, 14/14 tests passed** (including `Phase6Pages.test.tsx` with 4 tests covering `TopologyPage`, `TopologyPage` empty state, `DashboardsPage` list/create, and Safe Query Builder preview + save), `tsc -b && vite build` succeeded with 0 errors (`built in 8.41s`).

### 7.3 Live API & Performance Verification (`http://127.0.0.1:8080`)
- `GET /api/v1/topology?from=...&to=...&depth=2` (7d window): `200 OK` in **136.0 ms** (`29` nodes, `6` edges across `SERVICE`, `DATABASE`, `EXTERNAL`).
- `GET /api/v1/query-builder/metadata`: `200 OK` in **13.3 ms**.
- `POST /api/v1/query-builder/execute`:
  - `SERVICE_RED/request_count`: `200 OK` in **35.1 ms** (ClickHouse `15 ms`, `1h` rollup).
  - `ERROR_COUNTS/error_count`: `200 OK` in **18.3 ms** (ClickHouse `13 ms`, `1h` rollup).
  - `JVM_METRICS/jvm_memory_used_bytes`: `200 OK` in **17.0 ms** (ClickHouse `12 ms`, `1m` raw).
  - Invalid `dataSource: "DROP_TABLE"`: rejected with `400 Bad Request` in **5.5 ms**.
- Dashboard CRUD (`POST` 78.3 ms -> `GET` 121.8 ms -> `POST duplicate` 14.8 ms -> `DELETE` cleanup): **PASS**.

### 7.4 Live Chrome E2E Verification (`http://127.0.0.1:5173/`)
- **Desktop (`1440×900`) & Mobile (`390×844`):**
  - Sidebar navigation, Dark & Light themes, and mobile responsive layout (`scrollWidth === innerWidth === 390`, no horizontal overflow): **PASS**.
  - `/topology`: Initial Cytoscape graph, `Tail-Sampled Topology (1m)` badge, KPI cards, Node & Edge Inspector, and trace drilldown to `/traces?traceId=...`: **PASS**.
  - Initial browser test uncovered a React/Cytoscape DOM `NotFoundError` (`removeChild`) when toggling `7d` / `1 Hop` (`isLoading` unmounted `cyContainerRef`); fixed in `TopologyPage.tsx` by keeping `cyContainerRef` permanently mounted with overlay `<Spin>` / `<Empty>`, then re-verified `24h` -> `7d` -> `1h` -> `7d`, `2 Hops` -> `1 Hop` -> `2 Hops`, and `Database` filter in live Chrome with **0 console errors**: **PASS**.
  - `/dashboards`: Created dashboard, previewed and added `LINE` and `KPI` panels via Safe Query Builder (`13 ms` ClickHouse preview), saved, reloaded page to confirm PostgreSQL persistence, and deleted test dashboard: **PASS**.

---

## 8. Updated Feature Inventory

`docs/roadmap/unified-feature-inventory.md` updated to mark **Dynamic Service Topology Map** and **Custom Dashboards & Query Builder** as **Implemented** in Phase 6.
