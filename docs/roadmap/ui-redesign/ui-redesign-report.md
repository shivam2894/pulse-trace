# PulseTrace APM — UI/UX Redesign & Design System Report

**Project:** PulseTrace APM  
**Date:** 2026-12-16  
**Disposition:** **PASS**  

---

## 1. Installed Skills Discovered

Inspected local Antigravity skill directories:
- `/Users/shivam/.gemini/config/skills/reactbits/SKILL.md` (`reactbits`)
- `/Users/shivam/.agents/skills/emil-design-eng/SKILL.md` (`emil-design-eng`)
- `/Users/shivam/.gemini/antigravity/builtin/skills/generative_ui/SKILL.md`
- `/Users/shivam/.gemini/antigravity/builtin/skills/ui-plugin-navigation/SKILL.md`

---

## 2. Skills and References Read

- Read `/Users/shivam/.gemini/config/skills/reactbits/SKILL.md` in full (component categories, TypeScript + CSS integration workflow, `ts-default` source structure).
- Read `/Users/shivam/.agents/skills/emil-design-eng/SKILL.md` in full (custom easing curves `--ease-out`, durations under 300ms, `:active` scale `0.97`, `@media (hover: hover) and (pointer: fine)` hover gating, `prefers-reduced-motion` support, and review checklist).
- Note: The `reactbits` MCP server was not attached to this session's MCP tool list, so official ReactBits `src/ts-default` TypeScript + CSS components were fetched directly from `https://github.com/DavidHDev/react-bits`.

---

## 3. How ReactBits Was Used

Four ReactBits `ts-default` components were integrated into `frontend/src/components/reactbits/`:
1. **`SpotlightCard` (`Components/SpotlightCard`)**: Used inside `MetricCard.tsx` (for KPI cards across Service Inventory, Error Investigation, and Applications) and `LoginPage.tsx` (`pt-login-card`), dynamically adapting `theme={resolvedTheme}` (`dark` / `light`) and indigo/semantic spotlight tints.
2. **`ShinyText` (`TextAnimations/ShinyText`)**: Used on the `PulseTrace APM` brand heading on `LoginPage.tsx`.
3. **`CountUp` (`TextAnimations/CountUp`)**: Used inside `MetricCard.tsx` for smooth numeric KPI entrance on initial load (`useReducedMotion`-aware, tabular numerals).
4. **`DotGrid` (`Backgrounds/DotGrid`)**: Used as a restrained, low-opacity WebGL2 technical grid backdrop on `LoginPage.tsx` (gracefully no-oping when WebGL2 is unavailable).

---

## 4. Initial Frontend Assessment

- The previous UI used default Ant Design 5 light-mode styling (`#fff` headers, `#f5f7fa` canvas, `#0f172a` login background), hardcoded light-mode hex colors (`#fafafa`, `#e6f4ff`, `#fffbe6`, `#f0f0f0`) in `TracesPage.tsx` and `ErrorsPage.tsx`, no dark/light theme switcher or persistence, a non-collapsible dark `Sider`, and no responsive mobile drawer or table scroll containment.

---

## 5. New Design Philosophy and Visual Identity

- **Visual Direction**: Deep graphite surfaces (`#0b0e14` canvas, `#121722` elevated surface) in Dark Mode; crisp neutral surfaces (`#f5f7fb` canvas, `#ffffff` surface) in Light Mode; unified Indigo-Violet primary accent (`#6366f1`) paired with Cyan secondary accent (`#06b6d4`) and restrained semantic status colors (`#10b981`, `#f59e0b`, `#ef4444`, `#3b82f6`).
- **Typography**: `Inter` for UI/headings and `JetBrains Mono` for trace IDs, span IDs, SQL statements, stack frames, and API keys (loaded in `frontend/index.html`), with `font-variant-numeric: tabular-nums` (`.pt-num`) across KPI and table metrics.

---

## 6. Design Tokens and Component System

- **`frontend/src/styles/tokens.css`**: Defines CSS custom properties for typography, radii, easing (`--pt-ease-out`, `--pt-ease-in-out`), durations (`--pt-dur-fast: 140ms`, `--pt-dur-base: 200ms`), surface elevations, borders, chart axes/grids, culprit highlights, scrollbars, `:focus-visible`, tactile `.ant-btn:active` scale (`0.97`), and `@media (prefers-reduced-motion: reduce)`.
- **Shared Components (`frontend/src/components/`)**:
  - `MetricCard.tsx` (ReactBits `SpotlightCard` + `CountUp`)
  - `PageHeader.tsx` (unified title, subtitle, badge, action bar, and filter strip)
  - `StatusBadge.tsx` (semantic status pills for `ACTIVE`, `ARCHIVED`, `ONLINE`, `STALE`, `OFFLINE`, `IDENTIFIED`, `INFERRED`, `UNAVAILABLE`, `ERROR`, `HEALTHY`, `DEGRADED`)
  - `PageTransition.tsx` (`motion/react` route transitions respecting `useReducedMotion`)
  - `ThemeSwitcher.tsx` (`Light` / `Dark` / `System` segmented control)

---

## 7. Sidebar and Navigation Redesign

- Redesigned `frontend/src/components/AppShell.tsx` with:
  - Custom PulseTrace SVG pulse/trace logo mark and grouped navigation (`OBSERVABILITY`: `/services`, `/traces`, `/errors`, `/jvm`; `CONTROL PLANE`: `/applications`).
  - Collapsible desktop `Sider` (`244px` <-> `68px` icon-only with tooltips).
  - Responsive mobile `Drawer` triggered from the header hamburger button below the `lg` breakpoint.
  - Sticky blurred top header (`backdrop-filter: blur(10px)`) with breadcrumb (`PulseTrace / <Section>`), `ThemeSwitcher`, signed-in user indicator, and `Logout`.

---

## 8. Component Redesign

- Upgraded buttons (tactile `:active` scale `0.97`, restrained heights), KPI cards (`SpotlightCard` + `CountUp`), dense enterprise tables (uppercase muted headers, tabular numerals, `scroll={{ x: 'max-content' }}`), and `UPlotTimeSeriesChart.tsx` (reads active `resolvedTheme` for axis and grid stroke colors).

---

## 9. Dark/Light Theme Architecture

- `frontend/src/theme/ThemeProvider.tsx` manages `ThemePreference` (`'dark' | 'light' | 'system'`), syncs `document.documentElement.dataset.theme` and `colorScheme`, listens to `prefers-color-scheme` changes when `system` is selected, and configures Ant Design 5 `ConfigProvider` (`darkAlgorithm` / `defaultAlgorithm` + custom tokens) and Framer Motion `<MotionConfig reducedMotion="user">`.
- Replaced all hardcoded light-mode colors in `TracesPage.tsx` (Flame Graph, Waterfall rows, duration bars) and `ErrorsPage.tsx` (Culprit banner, library/app stack frames, raw stack trace `<pre>`) with `--pt-*` tokens.

---

## 10. Theme Persistence

- Theme preference is stored in `localStorage` under `pulsetrace.theme`.
- An inline blocking `<script>` in `frontend/index.html` `<head>` applies `data-theme` and `colorScheme` **before** React mounts, preventing any flash of the wrong theme across refreshes and sessions.

---

## 11. Animation and Motion Implementation

- Applied `emil-design-eng` principles: `cubic-bezier(0.23, 1, 0.32, 1)` ease-out, fast 140–200ms micro-interactions, `scale(0.97)` button press feedback, hover elevation gated behind `@media (hover: hover) and (pointer: fine)`, `PageTransition` subtle `6px` Y fade (`180ms`), and full `prefers-reduced-motion` compliance via CSS and `MotionConfig reducedMotion="user"`.

---

## 12. Responsive Design

- Desktop (`1440×900`): Full collapsible `244px` sidebar, `1560px` max-width content container, responsive Ant Design `Row`/`Col` grids (`xs`/`sm`/`md`/`lg`).
- Mobile (`390×844`): Sidebar collapses into an on-demand `Drawer`, `minWidth: 0` on layout/content flex containers, and `scroll={{ x: 'max-content' }}` on data tables to prevent horizontal page overflow.

---

## 13. Accessibility Improvements

- Semantic `<header>`, `<aside>`, `<main>`, `<button>` elements; `aria-label` attributes on theme selector, sidebar collapse/expand controls, sparklines, and switches; `:focus-visible` `2px` indigo focus rings; WCAG-aligned contrast across both Dark and Light themes; `prefers-reduced-motion` respected globally.

---

## 14. Routes and Screens Redesigned

1. `/login` (`LoginPage.tsx`) — ReactBits `DotGrid`, `SpotlightCard`, `ShinyText`, and `ThemeSwitcher`.
2. `/services` (`ServicesPage.tsx`) — `PageHeader`, `MetricCard` KPIs, Day-before comparison, theme-aware `uPlot` charts, dense table.
3. `/traces` (`TracesPage.tsx`) — `PageHeader`, theme-tokenized Flame Graph, Span Timeline Waterfall, and Span Details.
4. `/errors` (`ErrorsPage.tsx`) — `PageHeader`, `MetricCard` KPIs, theme-tokenized Culprit Highlighting, collapsible library frames, trace links.
5. `/applications` & `/applications/:applicationId` (`ApplicationsPage.tsx`, `ApplicationDetailPage.tsx`) — `PageHeader`, `MetricCard` KPIs, `StatusBadge`, API keys, agent registry, central config.
6. `/jvm` (`UpcomingSectionPage.tsx`) — Redesigned planned workspace card.

---

## 15. Dependencies Added or Removed

- **Added:** `motion` (`motion/react`) for ReactBits `CountUp`, `PageTransition`, and `<MotionConfig reducedMotion="user">`.
- **Retained:** `antd` (5.22.5), `uplot` (1.6.x), `@tanstack/react-query`, `react-router-dom`.
- **Removed:** None.

---

## 16. Test and Build Results

- **Frontend Unit/Integration Tests (`cd frontend && npm test`):** **4 test files, 10/10 tests passed** (`AppConsole.test.tsx`, `TelemetryPages.test.tsx`, `Phase4Pages.test.tsx`, `ThemeAndRedesign.test.tsx`).
- **TypeScript & Production Build (`npm run build`):** `tsc -b && vite build` succeeded with 0 errors.
- **Backend:** Unchanged during this UI redesign; all backend APIs and contracts remain intact.

---

## 17. Browser Verification Evidence

Verified live in Chrome (`http://localhost:5173`) against `apm-server` (`:8080`) and ClickHouse (`:8123`):
- **Login (`1440×900`):** Verified `DotGrid` canvas, `SpotlightCard`, `ShinyText`, and Dark/Light toggle before login.
- **Dark Mode (`1440×900`):** Verified `/services` (`MetricCard`s, Day-before deltas, 3 `uPlot` `<canvas>` charts), `/traces` (Flame Graph + Waterfall + Span Details), `/errors` (Culprit frame + 51 collapsed library frames), `/applications`, `/applications/:id`, and `/jvm`.
- **Light Mode & Persistence (`1440×900`):** Switched to Light Mode, reloaded `/services`, confirmed `data-theme="light"` persisted via `localStorage` without flash, and verified `/traces` and `/errors` in Light Mode.
- **Desktop Sidebar & Mobile (`390×844`):** Verified desktop sidebar collapse/expand, mobile `Drawer` navigation, and confirmed mobile horizontal table overflow fix (`scroll={{ x: 'max-content' }}` + `minWidth: 0`).

---

## 18. Known Limitations

1. **Ant Design `useForm` Console Warning:** `ApplicationDetailPage.tsx` initializes `keyForm` before the API-key creation `<Modal>` opens, emitting a benign React/AntD `useForm` warning in dev mode.
2. **React Router v6 Future Flag Warnings:** Console displays React Router v6 `v7_startTransition` / `v7_relativeSplatPath` opt-in notices.
