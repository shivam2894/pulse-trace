# PulseTrace APM — Phase 12C Implementation Report
## Profiling Correlation, UI & RCA Integration

**Phase:** 12C — Profiling Correlation, UI & RCA Integration  
**Disposition:** **PASS**  
**Branch:** `main`  
**Base HEAD:** `b780b9d` *(all changes left uncommitted per project policy)*  

---

## 1. Executive Summary

Phase 12C connects the Phase 12A Grafana Pyroscope continuous profiling foundation and Phase 12B OpenTelemetry eBPF Instrumentation (OBI) onboarding into PulseTrace APM's user-facing investigation workflows, while preserving the `ProfilingQueryAdapter` abstraction, strict tenant isolation, RBAC enforcement, and non-causal RCA semantics.

---

## 2. Implemented Workstreams

1. **12C-1 Profiling Experience & Query API:** Extended `ProfilingQueryAdapter` and `ProfilingController` with `/api/v1/profiling/status`, `/api/v1/profiling/label-values`, `/api/v1/profiling/compare`, `/api/v1/profiling/trace-correlation`, and `/api/v1/profiling/deployment-comparison`.
2. **12C-2 `/profiling` UI:** Added lazy-loaded [ProfilingPage.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/ProfilingPage.tsx) and interactive [FlamegraphExplorer.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/components/FlamegraphExplorer.tsx) (symbol search, click-to-zoom, reset zoom, unit-aware tooltips, Compare Windows tab with explicit incomplete-coverage warnings), routed in [App.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/App.tsx) and [AppShell.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/components/AppShell.tsx).
3. **12C-3 Distributed Trace to Profiling Correlation:** Integrated `Continuous Profiling Correlation` into Span Details in [TracesPage.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/TracesPage.tsx), distinguishing `EXACT_SPAN`, `TEMPORAL_WINDOW`, and `UNAVAILABLE` with deep links to `/profiling` and a `"Back to Trace"` return button.
4. **12C-4 SLO & Deployment Regression Profiling Integration:** Integrated `Before vs After Deployment Profiling` into the Deployment Regression Drawer in [SlosPage.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/SlosPage.tsx) with temporal observation disclaimers and deep links to `/profiling?tab=compare`.
5. **12C-5 Profiling Evidence in Causal RCA:** Added [ProfilingEvidencePort.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/ProfilingEvidencePort.java) and [ProfilingEvidenceAdapter.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-server/src/main/java/com/apm/platform/profiling/ProfilingEvidenceAdapter.java), wired optionally into [RcaAnalysisService.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/RcaAnalysisService.java) and rendered in [RcaPage.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/RcaPage.tsx).
6. **12C-6 Java Profiling & eBPF Onboarding:** Updated [PolyglotOnboardingPanel.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/components/PolyglotOnboardingPanel.tsx) with an `eBPF Zero-Code (Linux/K8s)` onboarding tab and opt-in `-Dpulsetrace.profiling.enabled=true` instructions in the Java tab without exposing any secrets.

---

## 3. Architecture & Correlation Semantics

- **Module Boundary Preservation:** `apm-control-plane` (`RcaAnalysisService`) depends only on `ProfilingEvidencePort`, implemented by `ProfilingEvidenceAdapter` in `apm-server`, keeping `apm-control-plane` decoupled from Pyroscope.
- **Exact vs Temporal Correlation:**
  - `EXACT_SPAN`: returned **only** when Pyroscope returns `total > 0` for `span_id="<spanId>"`.
  - `TEMPORAL_WINDOW`: returned when `span_id` metadata is absent (`total == 0`) but service-level samples exist in `[from, to]`, explicitly labeled `"Temporal Service-Window Correlation"`.
  - `UNAVAILABLE`: returned gracefully when profiling is disabled, empty, or Pyroscope is unreachable.
- **Non-Causal RCA & Deployment Disclaimers:** Both deployment comparisons (`TEMPORAL_OBSERVATION`) and RCA profiling evidence (`TEMPORAL_ASSOCIATION`) explicitly state that profiling overlap requires trace/metric corroboration and does not independently prove causation.

---

## 4. Security & Tenant Isolation

- All `/api/v1/profiling/**` endpoints require `@PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")` and enforce `TenantContext.requireTenantId()` inside `ProfilingQueryAdapter`.
- `/api/v1/profiling/status` never exposes internal Pyroscope URLs, credentials, or tenant identifiers.
- Time windows are bounded (`<= 7 days`), `windowMinutes` is clamped (`5–360`), `labelName` and label values are regex-validated, and `maxResponseBytes` / `Semaphore` concurrency limits remain enforced.

---

## 5. Verification & Build Results

- **Backend Test Suite (`mvn test -pl apm-server -am`):** **72/72 passing** (`Tests run: 72, Failures: 0, Errors: 0, Skipped: 0`), including all **10/10** in `Phase12AProfilingIntegrationTest` and **4/4** in [Phase12CProfilingIntegrationTest.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-server/src/test/java/com/apm/platform/profiling/Phase12CProfilingIntegrationTest.java).
- **Frontend Test Suite (`npx vitest run --no-file-parallelism --testTimeout=15000`):** **14/14 test files passing, 36/36 tests passing**, including **4/4** in [ProfilingPage.test.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/ProfilingPage.test.tsx).
- **Frontend Production Build (`npm run build`):** `tsc -b && vite build` succeeded (`3553 modules transformed`), with `ProfilingPage` code-split as a lazy chunk.

---

## 6. Known Limitations & Phase 12D Scope

- Phase 12D items (live `kind`/Calico DaemonSet scheduling, bare-metal Linux OBI `<2%` overhead benchmarking, profiling-on startup/RSS optimization, multipart ingestion memory optimization, and production object-storage backup/retention) remain intentionally deferred.
