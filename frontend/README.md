# Enterprise APM Console (Phase 1+ Scope)

Per Phase 0 Architecture Decisions:
- Built with **React 18 + TypeScript + Vite**.
- First-class top-level navigation sections:
  1. **Application Service Inventory** (Elastic-inspired: avg/P95 latency, throughput sparklines, failed tx %, day-before comparison)
  2. **Trace Investigation** (SigNoz-inspired: synchronized Flame Graph + Waterfall, span drill-down, SQL/HTTP details)
  3. **Error Investigation** (Elastic-inspired: grouped exceptions, culprit identification, collapsible library frames)
  4. **JVM & Pool Diagnostics** (SkyWalking-inspired: heap/non-heap, GC, thread states, HikariCP & Tomcat pool utilization)
- Implementation begins in **Phase 1**.
