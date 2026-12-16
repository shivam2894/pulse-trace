# Unified APM Feature Inventory & Open-Source Reuse Strategy

**Status:** Active Foundational Register (Applies to Phases 1–10)  
**Engineering Mandate:** Never reinvent mature, license-compatible open-source functionality. Prefer **Direct Reuse** → **Integrate** → **Extend** → **Custom Build** (only when existing OSS is unsuitable or license-incompatible).

---

## Reuse Strategy Legend

| Strategy | Meaning |
|---|---|
| **Direct Reuse** | Consume OSS library, collector component, or service directly via Maven/npm/Docker without modification. |
| **Integrate** | Deploy and wire an external OSS component (e.g., OTel Collector, Async-Profiler, Alertmanager) into our platform. |
| **Extend** | Build on an OSS extension SPI (e.g., OTel Java Agent Extensions, Byte Buddy, Spring Security). |
| **Custom Build** | Independently implemented when OSS alternatives are license-incompatible (e.g., Elastic `x-pack`, SigNoz `ee/`) or lack product-specific UX/workflows. |

---

## Unified Feature Inventory

### A. Fundamental APM Features (Core MVP: Phases 1–5)

| Capability | Originating Products | OSS Implementation & License | Reuse Strategy | Phase | Dependencies & Acceptance Criteria |
|---|---|---|---|---|---|
| **Application & Agent Registry** | Elastic APM, AppDynamics, SkyWalking | Spring Boot 3 + Spring Data JPA + Flyway (Apache-2.0) | **Custom Build** (on Spring/Flyway) | Phase 1 | PostgreSQL `applications`, `api_keys`, `agent_instances`; heartbeat updates `last_seen` within 30s. |
| **Central Agent Config (ETag)** | Elastic APM (`/config/v1/agents`), SigNoz (OpAMP) | Spring Web MVC + `ETag` / OpAMP Java/Go (Apache-2.0) | **Custom Build** (REST/ETag) or **Integrate** OpAMP | Phase 1 | `agent_configurations` JSONB; agent picks up `samplingRate` changes without JVM restart. |
| **Java Bytecode Instrumentation** | OTel, Elastic, SkyWalking, Dynatrace, AppDynamics | `opentelemetry-javaagent` + `opentelemetry-java-instrumentation` SPI + **Byte Buddy** (Apache-2.0) | **Extend** | Phase 2–3 | `-Dotel.javaagent.extensions`; Muzzle safety checks pass across Tomcat 9/10 & Spring Boot 2.7/3.x. |
| **HTTP & Spring MVC Tracing** | All 9 benchmarked APMs | OTel `spring-webmvc`, `servlet`, `tomcat` instrumentations (Apache-2.0) | **Direct Reuse** | Phase 3 | Captures `http.method`, `http.route` (parameterized), `http.status_code`, duration, W3C `traceparent`. |
| **Business Transaction (BT) Grouping** | AppDynamics (BTs), Dynatrace | OTel `http.route` + custom URL-normalization extension (Apache-2.0) | **Extend** | Phase 3 | Normalizes `/orders/123` → `/orders/{id}` and supports custom BT match rules without cardinality explosion. |
| **Distributed Trace Context** | OTel, W3C, Elastic, Datadog | OTel `W3CTraceContextPropagator` + `W3CBaggagePropagator` (Apache-2.0) | **Direct Reuse** | Phase 3 | Single unified `trace_id` across `RestTemplate`, Apache `HttpClient`, JDK `HttpClient`, and Kafka/RabbitMQ. |
| **JDBC & SQL Monitoring** | AppDynamics, Datadog DBM, SkyWalking, Elastic | OTel `jdbc` + `hikaricp` instrumentations (Apache-2.0) | **Direct Reuse** + **Extend** | Phase 4 | Captures `db.system`, parameterized `db.statement` (no PII literals), `SQLException`, slow-query table. |
| **JVM & Pool Diagnostics** | SkyWalking (`General-Instance`), AppDynamics, Elastic | OTel `runtime-telemetry-java17` + Micrometer/JMX (`HikariCP`, `Tomcat` MBeans) (Apache-2.0) | **Direct Reuse** + **Extend** | Phase 2 | Heap/non-heap, GC count/time, thread states, HikariCP active/idle/awaiting, Tomcat pool utilization. |
| **Application Service Inventory UI** | Elastic APM (`/app/apm/services`) | React 18 + TypeScript + `uPlot` (MIT) + Ant Design (MIT) | **Custom Build** (UI) + **Direct Reuse** (`uPlot`) | Phase 1–3 | Avg/P95 latency, throughput sparklines, failed tx %, `Day-before` comparison toggle. |
| **Trace Investigation UI** | SigNoz (`TraceDetailsV3`), Jaeger, SkyWalking | `uPlot` / `@visx` / custom canvas Flame Graph + Waterfall (MIT/Apache-2.0) | **Custom Build** (UI) | Phase 3 | Synchronized Flame Graph + Waterfall, span details drawer, SQL/HTTP tags, exception stack trace. |
| **Error Grouping & Culprit UI** | Elastic APM (`Errors`), Sentry | Fingerprint grouping (exception type + top app frame) + collapsible library frames | **Custom Build** (clean-room; Elastic `x-pack` is Elastic License 2.0) | Phase 3 | Groups exceptions by fingerprint, collapses library frames, highlights user `Culprit` line. |
| **OTLP Ingestion & Rollup Storage** | SigNoz, Splunk, Dynatrace | **OpenTelemetry Collector** (`otel/opentelemetry-collector-contrib`: `otlp`, `batch`, `spanmetrics`, `clickhouse` exporter) (Apache-2.0) | **Integrate** | Phase 5 | OTLP gRPC `:4317` / HTTP `:4318` → ClickHouse `spans`, `metrics`, `logs` + 1m/10m/1h materialized rollups. |

---

### B. Advanced APM Features (Phases 6–8)

| Capability | Originating Products | OSS Implementation & License | Reuse Strategy | Phase | Dependencies & Acceptance Criteria |
|---|---|---|---|---|---|
| **Dynamic Service Topology Map** | AppDynamics (Flow Map), Dynatrace (Smartscape), SkyWalking, SigNoz | Span `CLIENT`/`SERVER` edge aggregation + `react-force-graph-2d` / Cytoscape.js (MIT) | **Direct Reuse** (`Cytoscape.js` / `react-force-graph-2d`) + **Custom Build** (edge rollup) | Phase 6 | Renders `User → Service → DB/External` with live RPM, P95, error% health coloring & depth selector. |
| **Custom Dashboards & Query Builder** | SigNoz, Datadog, Grafana | `react-grid-layout` (MIT) + `uPlot` (MIT) + `ECharts` (Apache-2.0) | **Direct Reuse** (chart/grid libs) + **Custom Build** (ClickHouse query builder) | Phase 6 | Drag-and-drop panels, time-range picker, environment filter, shareable dashboard JSON in PostgreSQL. |
| **Threshold & Baseline Alerting** | AppDynamics (Baselines), SigNoz (Ruler), Prometheus | **Prometheus Alertmanager** (Apache-2.0) for routing/notifications + EWMA/seasonal baseline evaluator | **Integrate** (Alertmanager) + **Custom Build** (baseline engine) | Phase 7 | Evaluates 1m RED/JVM metrics; fires Slack/Email/Webhook/PagerDuty with direct trace links. |
| **Tail-Based Sampling** | New Relic (Infinite Tracing), Elastic (`x-pack`), OTel | **OTel Collector `tail_sampling` + `loadbalancing` processors** (Apache-2.0) | **Direct Reuse** | Phase 5–7 | Retains 100% of error traces and slow traces (> P95) while sampling healthy traffic. |
| **Host & Container Infrastructure** | Datadog, Dynatrace OneAgent, SigNoz | **OTel Collector `hostmetrics` & `kubeletstats` receivers** (Apache-2.0) | **Direct Reuse** | Phase 8 | CPU, RAM, disk I/O, network, container metrics correlated by `host.name` / `container.id`. |
| **Log Ingestion & Trace Correlation** | Elastic, SigNoz, Splunk | OTel Java Agent **Logback/Log4j2 MDC `trace_id`/`span_id`** + OTel Collector `filelog` receiver (Apache-2.0) | **Direct Reuse** | Phase 8 | Logs stored in ClickHouse `logs` table; one-click "View Logs for Trace" in Trace Waterfall. |

---

### C. Differentiated Capabilities (Phases 7–9)

| Capability | Originating Products | OSS Implementation & License | Reuse Strategy | Phase | Dependencies & Acceptance Criteria |
|---|---|---|---|---|---|
| **Causal Root-Cause Analysis (RCA)** | Dynatrace (Davis AI), IBM Instana | Topology-graph traversal over `service_edges` + correlated deployment/error events | **Custom Build** (inspired by Davis AI; proprietary) | Phase 7 | Suppresses downstream symptom alerts when an upstream DB/service root cause is identified. |
| **Continuous Profiling (CPU/Alloc/Lock)** | Datadog (`ddprof`/JFR), Splunk (AlwaysOn), SkyWalking (Async-Profiler), Grafana Pyroscope | **Async-Profiler** (Apache-2.0) / **JDK Flight Recorder (JFR)** + **Grafana Pyroscope** (AGPLv3 — *avoid direct AGPLv3 server linking; use JFR/Async-Profiler Apache-2.0 directly!*) | **Integrate** (`async-profiler` / JFR) | Phase 9 | Flamegraph correlated to `span_id` with <1.5% CPU overhead. |
| **Latency Distribution & Comparison** | Elastic APM (`95p` histogram + `Day-before`), Datadog | ClickHouse `histogramQuantile` / `DDSketch` + `uPlot`/`ECharts` | **Custom Build** (on ClickHouse) | Phase 6 | Interactive latency histogram with P95/P99 markers and day-over-day overlay. |
| **Real User Monitoring (RUM)** | Dynatrace, AppDynamics (EUM), Datadog, Elastic RUM | **OpenTelemetry Browser JS SDK (`@opentelemetry/instrumentation-document-load`, `web-vitals`)** (Apache-2.0) | **Direct Reuse** + **Extend** | Phase 9 | Captures `LCP`, `INP`, `CLS`, JS errors, and propagates `traceparent` to backend Java services. |
| **Synthetic Monitoring** | Dynatrace, Datadog, AppDynamics, Splunk | **Playwright** (Apache-2.0) / scheduled HTTP checker | **Integrate** | Phase 9 | Scheduled multi-step browser & API availability checks from private/public runners. |
| **eBPF Zero-Code Network/App Tracing** | Grafana Beyla, SkyWalking Rover, Cilium | **Grafana Beyla** (Apache-2.0) | **Integrate** | Phase 9 | Auto-discovers HTTP/gRPC services at kernel level without language agents. |

---

### D. Enterprise Capabilities (Phase 10)

| Capability | Originating Products | OSS Implementation & License | Reuse Strategy | Phase | Dependencies & Acceptance Criteria |
|---|---|---|---|---|---|
| **SSO (OIDC / SAML 2.0)** | Dynatrace, AppDynamics, Datadog | **Spring Security OAuth2 / SAML2** (Apache-2.0) | **Direct Reuse** | Phase 10 | Enterprise IdP login (Okta, Azure AD, Keycloak) mapped to platform roles. |
| **Fine-Grained RBAC & Management Zones** | Dynatrace (Management Zones), AppDynamics, SigNoz | **OpenFGA** (Apache-2.0) or Spring Security scoped policies | **Integrate** (`OpenFGA`) | Phase 10 | Restricts teams to specific `tenant_id`, `environment`, and `application_id` scopes. |
| **Immutable Audit Logging** | Dynatrace, AppDynamics, SigNoz (`ee/auditor`) | PostgreSQL / ClickHouse `audit_events` table + Spring AOP | **Custom Build** | Phase 10 | Records config, alert, API key, and RBAC mutations with actor, IP, and timestamp. |
| **High-Scale Ingestion Buffer** | Datadog, Elastic, Splunk | **Apache Kafka** (Apache-2.0) + OTel Collector `kafka` receiver/exporter | **Integrate** (Optional >50k spans/s) | Phase 10 | Partitioned by `tenant_id` + `trace_id`; zero data loss during ClickHouse maintenance. |
| **Deployment & Release Tracking** | Dynatrace, AppDynamics, Datadog | `service.version` resource attribute + CI/CD webhook markers | **Custom Build** | Phase 8–10 | Annotates latency/error charts with deployment markers and version regression diffs. |

---

### E. Experimental / Future Capabilities (Post-Phase 10)

| Capability | Originating Products | OSS Implementation & License | Reuse Strategy | Phase | Notes |
|---|---|---|---|---|---|
| **AI / LLM Observability** | SigNoz (`aiobservability`), Datadog, Dynatrace | OpenTelemetry GenAI Semantic Conventions + **OpenLLMetry** (Apache-2.0) | **Direct Reuse** | Future | Phase 0 `spans.span_attributes` `Map` already accommodates GenAI attributes without schema breakage. |
| **OpenTelemetry OpAMP Fleet Mgmt** | SigNoz (`:4320`), Splunk | `open-telemetry/opamp-go` / OTel Collector supervisor (Apache-2.0) | **Integrate** | Future | Upgrade path from Phase 1 REST/ETag polling to bidirectional WebSocket agent fleet control. |
| **Trace Funnels & User Journeys** | SigNoz (`TraceFunnels`), AppDynamics (Business Journeys) | ClickHouse funnel queries over `trace_id` / `session_id` | **Custom Build** | Future | Multi-step conversion & drop-off latency analytics across microservices. |

---

## Architectural Readiness Verification (Phase 0 Check)

Our Phase 0 foundation already accommodates this unified feature breadth without premature implementation:
1. **Flexible Telemetry Schemas:** ClickHouse `spans`, `metrics`, and `logs` tables use `Map(LowCardinality(String), String)` for `resource_attributes` and `span_attributes`, accommodating future RUM, eBPF, JFR profiling (`span_id` links), and GenAI attributes without breaking DDL.
2. **Trace-Log-Profile Correlation:** `trace_id` and `span_id` columns are first-class fields in both `spans` and `logs`.
3. **Ingestion Isolation:** `IngestionIsolationConfig` isolates ingestion threads from control-plane threads, enabling future OTel Collector / Kafka / OpAMP integration cleanly.
4. **Clean Licensing:** 100% of planned dependencies use permissive licenses (**Apache-2.0**, **MIT**). License-restricted components (`Elastic x-pack`, `SigNoz ee/`, `Grafana Pyroscope AGPLv3`) are explicitly excluded from direct code reuse.
