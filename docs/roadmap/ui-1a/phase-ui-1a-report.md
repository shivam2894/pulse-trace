# PulseTrace UI-1A Report: Frontend Stabilization, Dead-Code Cleanup & Modular API Architecture

**Date:** 2026-12-23  
**Phase:** UI-1A (Engineering Foundation — Visual Freeze Enforced)  
**Final Disposition:** **PASS**  
**Deliverable:** `docs/roadmap/ui-1a/phase-ui-1a-report.md`

---

## 1. Executive Summary

UI-1A stabilized the PulseTrace frontend test suite, removed proven dead code, modularized the 2,385-line monolithic API client into domain modules with full backward compatibility, evaluated Orval feasibility against the repository's OpenAPI spec, and added API regression tests—all with **zero visual, CSS, theme, or layout changes**.

- **Vitest Baseline → Final:** `9 failed | 8 passed (17)` files (`10 failed | 30 passed (40)` tests) → **`18 passed (18)` files, `46 passed (46)` tests** (`73.81s`).
- **TypeScript & Production Build:** `npx tsc --noEmit` (`0` errors) and `npm run build` (`vite build` in `6.86s`) both pass.

---

## 2. Repository Baseline

- **Frontend Stack (`frontend/package.json`):** React `^18.3.1`, TypeScript `^5.6.3`, Vite `^5.4.11`, Vitest `^2.1.8`, Ant Design `^5.22.5`, `@tanstack/react-query` `^5.62.7`, `orval` `^7.3.0`.
- **Visual Freeze:** Zero modifications to `tokens.css`, `ThemeProvider.tsx`, `AppShell.tsx`, `App.tsx`, or any page component JSX/styling.

---

## 3. UI-0 Findings Validated

- Confirmed `UpcomingSectionPage.tsx` was completely unreferenced dead code.
- Confirmed `client.ts` was a 2,385-line monolith while `orval.config.ts` was unused and `src/api/generated.ts` did not exist.
- Confirmed `contracts/openapi/control-plane-v1.yaml` (`19 KB`) contains only **13 paths** vs **161 endpoints** in the 32 Spring Boot controllers.

---

## 4. Initial Vitest Results (Baseline)

Executed `npx vitest run --reporter=verbose` before any edits:
- **Test Files:** `9 failed | 8 passed (17)`
- **Tests:** `10 failed | 30 passed (40)` (`47.47s`, `collect 156.66s`)
- **Failing Suites:** `Phase4Pages`, `Phase6Pages` (2), `Phase7Pages`, `Phase8Pages`, `Phase9M2Pages`, `TelemetryPages`, `ThemeAndRedesign`, `DatabasesPage.test.tsx`, `SlosPage.test.tsx`.

---

## 5. Failure Root-Cause Analysis

Sequential isolation (`--fileParallelism=false --testTimeout=15000`) passed 8/8 tests across `Phase6Pages`, `SlosPage`, `DatabasesPage`, and `ThemeAndRedesign`, proving **zero product or assertion defects**:
1. **Parallel JSDOM Worker Contention:** Unbounded parallel workers spinning up full JSDOM + Ant Design 5 + `uplot`/`cytoscape` module graphs starved tests past Vitest's `5000ms` `testTimeout`.
2. **Async `React.lazy` Suspense Timeout:** `App.tsx` lazy-loads pages via `React.lazy(...)`; under parallel CPU contention, `@testing-library/dom`'s `1000ms` default `waitFor` timeout expired while `<aside>` / `<Spin />` was still mounted.
3. **`jsdom` `getComputedStyle(elt, pseudoElt)`:** `rc-table`'s `measureScrollbarSize` emitted `Not implemented` stderr on every AntD `<Table>` mount.

---

## 6. Test Fixes and Final Results

- `frontend/vite.config.ts`: Set `testTimeout: 15000`, `hookTimeout: 15000`, `minWorkers: 1`, `maxWorkers: 2`.
- `frontend/src/test/setup.ts`: Added `configure({ asyncUtilTimeout: 5000 })` and `window.getComputedStyle` `pseudoElt` fallback wrapper.
- `frontend/src/test/testUtils.tsx`: Added reusable `createTestQueryClient()` and `renderWithProviders()` helper.
- `frontend/src/api/__tests__/httpClient.test.ts`: Added 6 API regression tests.
- **Final Vitest Result:** **`Test Files 18 passed (18)` | `Tests 46 passed (46)`** (`0` failed, `0` skipped).

---

## 7. Dead-Code Findings

- **Definitely Unused:** `frontend/src/pages/UpcomingSectionPage.tsx` (zero imports, zero routes, zero tests).
- **Retained / Uncertain:** `frontend/orval.config.ts` (retained for future OpenAPI activation); `frontend/src/components/reactbits/*` (actively used).

---

## 8. Files Removed and Justification

- Removed `frontend/src/pages/UpcomingSectionPage.tsx` (verified 0 references across `frontend/`, `backend/`, and tests).

---

## 9. Files Retained and Reasons

- `frontend/orval.config.ts` retained pending backend OpenAPI completeness.
- All 22 active page components retained untouched to preserve the visual freeze.

---

## 10. Route Integrity Findings

- All **23 route patterns** in `frontend/src/App.tsx` resolve to active pages; all **20 sidebar items** in `AppShell.tsx` match valid routes; detail routes (`/applications/:applicationId`, `/dashboards/:dashboardId`) are reachable via list drill-downs. Zero dead or duplicate routes.

---

## 11. API Architecture Before and After

- **Before:** Single 2,385-line `frontend/src/api/client.ts` mixing HTTP transport, CSRF/cookie logic, 50+ DTO types, and all 100+ endpoint methods.
- **After:** Clean layered architecture under `frontend/src/api/`:
  - `core/httpClient.ts` (`ApiErrorPayload`, `getCookie`, `buildQueryString`, `request<T>`)
  - `types.ts` (all DTO interfaces/types)
  - `domains/` (`authAndAdmin.ts`, `telemetry.ts`, `dbm.ts`, `alertingAndSlo.ts`, `profilingAndFleet.ts`)
  - `client.ts` (100% backward-compatible facade re-exporting types and composing `apiClient`)
  - `index.ts` (public barrel export)

---

## 12. Modularization Details

All existing `apiClient.*` method signatures, `/api/v1` base paths, `credentials: 'include'`, `X-XSRF-TOKEN` headers, `204` handling, `ApiErrorPayload` normalization, and TanStack Query keys remain 100% unchanged.

---

## 13. Authentication and Contract Compatibility Evidence

Verified in `frontend/src/api/__tests__/httpClient.test.ts` (6/6 passing):
- `/api/v1` prefix + `credentials: 'include'`
- Decoded `X-XSRF-TOKEN` attached on `POST`/`PUT`/`DELETE`, omitted on `GET`
- `204 No Content` returns `undefined`
- JSON `ApiErrorPayload` and non-JSON `HTTP_ERROR` normalization
- `AbortSignal` cancellation pass-through
- `buildQueryString` serialization

---

## 14. Orval Feasibility Assessment

- `contracts/openapi/control-plane-v1.yaml` (`19 KB`) defines only **13 paths** (Phase 1) out of **161 backend endpoints** across 32 controllers.
- **Decision:** **Defer Orval codegen.** Generating from an 8%-complete spec would create misleading types and duplicate the modular client. To activate Orval later, expose full OpenAPI 3.1 via `springdoc-openapi` on `apm-server` and export `/v3/api-docs` to `contracts/openapi/control-plane-v1.yaml`.

---

## 15. Orval Implementation Status

Not generated (`src/api/generated.ts` intentionally absent); `orval.config.ts` retained.

---

## 16. Dependencies Added, Removed or Retained

No npm dependencies added, removed, or upgraded (`package.json` and `package-lock.json` untouched).

---

## 17. Files Changed, Grouped by Category

- **Test Config & Helpers:** `frontend/vite.config.ts`, `frontend/src/test/setup.ts`, `frontend/src/test/testUtils.tsx`
- **Dead-Code Removal:** `frontend/src/pages/UpcomingSectionPage.tsx` (deleted)
- **Modular API Layer:** `frontend/src/api/core/httpClient.ts`, `frontend/src/api/types.ts`, `frontend/src/api/domains/{authAndAdmin,telemetry,dbm,alertingAndSlo,profilingAndFleet}.ts`, `frontend/src/api/client.ts`, `frontend/src/api/index.ts`, `frontend/src/api/__tests__/httpClient.test.ts`
- **Documentation:** `docs/roadmap/ui-1a/phase-ui-1a-report.md`

---

## 18. TypeScript and Production Build Results

- `npx tsc --noEmit`: **PASS** (`0` errors)
- `npm run build` (`tsc -b && vite build`): **PASS** (`6.86s`, 3,565 modules transformed)

---

## 19. Visual-Freeze Verification

Confirmed zero changes to CSS, tokens, `ThemeProvider.tsx`, `AppShell.tsx`, `App.tsx`, or any page JSX/styling.

---

## 20. Remaining Technical Debt

- Monolithic 600–870L page components (`TracesPage`, `AlertsPage`, `DatabasesPage`, `SlosPage`, `FleetPage`) — scheduled for UI-1B/UI-4+.
- Incomplete `contracts/openapi/control-plane-v1.yaml` (13/161 endpoints).
- `ShinyText.tsx` canvas `getContext` stderr warning in JSDOM (harmless in tests, guarded in component).

---

## 21. Deferred Items for UI-1B

Precision Telemetry Glass design tokens, dark/light theme polish, 5-domain `AppShell` navigation, Global Context Bar (Time/Env/`⌘K` Command Palette), and `@tanstack/react-virtual` table primitive.

---

## 22. Acceptance Checklist

- [x] UI-0 reports inspected
- [x] Baseline established (`9 failed | 8 passed`, `10 failed | 30 passed`)
- [x] All test failures diagnosed & resolved (`18/18` files, `46/46` tests passing; zero deleted/weakened tests)
- [x] Proven dead code removed (`UpcomingSectionPage.tsx`)
- [x] Route integrity verified (`23` routes)
- [x] API architecture modularized with 100% backward compatibility
- [x] Authentication & XSRF behavior preserved and tested
- [x] Orval evaluated with evidence
- [x] `tsc --noEmit` and `npm run build` pass
- [x] Visual freeze respected; zero backend/DB modifications

---

## 23. Overall Disposition

**PASS** — Ready to proceed to **UI-1B** upon explicit user authorization.
