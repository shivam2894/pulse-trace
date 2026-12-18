# Enterprise APM Platform Research, Reverse Engineering & Architecture Blueprint

**Date:** December 15, 2026  
**Workspace:** `/Users/shivam/Desktop/APM_Tool/research/apm-platform-research/`  
**Status:** Research & Architecture Blueprint Complete (No product implementation started)

---

## 1. Executive Summary

This report presents an evidence-backed technical and product research blueprint for building an enterprise-grade Application Performance Monitoring (APM) platform, initially targeting **Java enterprise applications (Spring MVC / Spring Boot monoliths on Apache Tomcat)** and extensible to polyglot stacks.

We reverse-engineered three leading open-source APM platforms—**Apache SkyWalking**, **SigNoz**, and **Elastic APM / Elastic Observability**—through source-code inspection, **Reverse Engineering Agent (REA)** binary/archive analysis of their official Java agents, and live Docker deployments instrumented against a dedicated Spring Boot 3.2.5 workload application (`apm-sample-app`). We also benchmarked six commercial leaders: **Cisco AppDynamics**, **Dynatrace**, **Datadog**, **New Relic**, **IBM Instana**, and **Splunk Observability Cloud**.

### Key Architectural Takeaways
1. **Standardize Ingestion on OpenTelemetry (OTLP), Own the Java Agent UX:** OTLP (`gRPC :4317` / `HTTP :4318`) has become the universal telemetry wire protocol (supported natively by SigNoz, Elastic APM Server, SkyWalking OAP, Dynatrace, Datadog, New Relic, and Splunk). Building on OTLP avoids vendor lock-in and unlocks polyglot `.NET`, `Node.js`, and `Python` agents later, while a custom-packaged Java agent (built on **Byte Buddy** + **OpenTelemetry Java Instrumentation / Extensions**) gives us enterprise-grade Java controls (dynamic classloader isolation, Muzzle safety checks, central config polling, and Business Transaction naming).
2. **Columnar Analytical Storage (ClickHouse) + Relational Control Plane (PostgreSQL):** Elasticsearch (Elastic APM) excels at full-text log search but carries high RAM/JVM overhead and gates Service Maps and Tail Sampling behind Elastic Platinum licensing. ClickHouse (SigNoz) is designed for high-ratio columnar compression (a benchmark hypothesis—often cited at 5–10×—to be validated under identical workloads, retention, and schemas before capacity planning) and fast analytical aggregations for high-cardinality traces, metrics, and structured logs. Pairing **ClickHouse** (telemetry plane) with **PostgreSQL** (control plane: tenants, RBAC, alert rules, dashboards, baselines) is the optimal storage split.
3. **Modular Monolith with Logical Plane Separation:** Both SigNoz (Go modular monolith + `signoz-otel-collector`) and SkyWalking (`ModuleDefine`/`ModuleProvider` microkernel) prove that a **modular single-deployable backend** (with an optional Kafka buffer only at >50k spans/sec) dramatically reduces operational complexity. However, **telemetry ingestion and the control plane must be logically separated** (independent thread pools, resource budgets, rate limits, and failure handling) even when co-deployed.
4. **Extend OpenTelemetry Java Instrumentation First:** Start with OpenTelemetry Java instrumentation extensions + Byte Buddy, adding custom instrumentation only where existing OTel extensions do not meet enterprise requirements (e.g., Business Transaction naming, central config polling, or deep pool metrics).
4. **What Makes AppDynamics & Dynatrace Enterprise-Grade:** Beyond raw traces and charts, enterprise adoption is driven by **Business Transaction auto-discovery & segmentation**, **dynamic topology maps (Flow Map / Smartscape)**, **automated baselines & causal root-cause analysis (Davis AI)**, **granular RBAC / Management Zones**, and **code-level method/SQL correlation**.

---

## 2. Research Methodology

All findings in this report are grounded in direct observation and categorized by evidence type:

1. **Mandatory REA Verification:** Located and verified the installed REA skill (`/Users/shivam/.gemini/config/skills/reverse-engineer-anything/SKILL.md` and `references/*.md`). Used REA MCP tools (`open_binary`, `inspect_artifact` with `detail: "summary"`, `capture_browser_scenario`, `close_binary`) to inspect the shipped Java agent JARs and live SkyWalking UI without executing untrusted binaries.
2. **Source-Code Reverse Engineering:** Cloned official repositories under [downloads/repos/](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/downloads/repos/) and inspected backend, agent, and frontend source trees directly.
3. **Hands-On Deployment & Workload Instrumentation:** Built a dedicated Spring Boot 3.2.5 / Spring MVC / Spring Data JPA / H2 / Apache HttpClient 5 / JDK `HttpClient` application ([sample-java-app](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/installations/sample-java-app/pom.xml)) and executed a standardized workload ([generate_workload.py](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/installations/generate_workload.py)) covering normal HTTP, slow endpoints (`350ms`/`900ms`), SQL errors, uncaught exceptions, external HTTP calls, concurrent bursts (28 requests across 8 threads), JVM memory pressure (24 MB allocations + `System.gc()`), and thread lock contention.
4. **Commercial Benchmarking:** Evaluated commercial capabilities via official vendor documentation and public architecture disclosures, distinguishing verified documented features from inferred implementation details.

---

## 3. Products Investigated

### Open-Source Targets (Source + Shipped Artifacts)

| Platform | Component | Version / Commit | SHA-256 / Location | License |
|---|---|---|---|---|
| **Apache SkyWalking** | OAP Server (`skywalking`) | `296bc70` (master) | [skywalking](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/downloads/repos/skywalking) | Apache-2.0 |
| **Apache SkyWalking** | Java Agent (`skywalking-java`) | `c59c858` (main) / `v9.8.0` JAR | `b3773aee2eeb9bcffaf6cac8183a111c71c2092207151b7e5f9e5f18bfe4593a` | Apache-2.0 |
| **Apache SkyWalking** | UI (`skywalking-ui`) | `d9348f4` (master, 6.0 legacy) | [skywalking-ui](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/downloads/repos/skywalking-ui) | Apache-2.0 |
| **SigNoz** | Backend + Frontend (`signoz`) | `da63c2c` (main) | [signoz](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/downloads/repos/signoz) | MIT (`ee/` is SigNoz Enterprise) |
| **OpenTelemetry** | Java Agent (used by SigNoz) | `v2.34.0` JAR | `da44154cea128257779c8a782b9651fd7c0c6aa177cd3810f9a867ac8509555d` | Apache-2.0 |
| **Elastic APM** | APM Server (`apm-server`) | `442be2a` (main) / `8.17.3` | [elastic-apm-server](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/downloads/repos/elastic-apm-server) | Apache-2.0 / Elastic License 2.0 (`x-pack/`) |
| **Elastic APM** | Java Agent (`apm-agent-java`) | `6cb7207` (main) / `1.57.2` JAR | `3ecdfc2879ae0938ea601f6e503d4caa7127f985920b558a967269c6b7e15213` | Apache-2.0 |
| **Elastic APM** | Kibana APM (`kibana`) | `e6770061` (sparse `apm`) | [elastic-kibana](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/downloads/repos/elastic-kibana) | Elastic License 2.0 (`x-pack/`) |

### Commercial Benchmarks
1. **Cisco AppDynamics** (Controller + Events Service + Java BCI Agent)
2. **Dynatrace** (OneAgent + PurePath 4 + Smartscape + Grail + Davis AI)
3. **Datadog** (`dd-trace-java` + Datadog Agent + Continuous Profiler + Husky)
4. **New Relic** (Java Agent + Infinite Tracing Observers + NRDB / NRQL)
5. **IBM Instana** (Host Agent + Dynamic Sensors + AutoTrace)
6. **Splunk Observability Cloud** (OTel Collector + SignalFx Streaming Engine + AlwaysOn Profiling)

---

## 4. Installation and Deployment Findings

All deployments ran on Docker Engine `28.4.0` (16 CPUs, 12.5 GB RAM) on macOS, one stack at a time.

### 4.1 Apache SkyWalking `10.1.0`
- **Setup:** [skywalking/docker-compose.yml](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/installations/skywalking/docker-compose.yml) running `apache/skywalking-oap-server:10.1.0` (`SW_STORAGE=h2`, ports `11800` gRPC, `12800` GraphQL/HTTP) and `apache/skywalking-ui:10.1.0` (port `8080`).
- **Runtime Verification:** OAP became healthy in 42s. Instrumented `apm-sample-app` with `skywalking-agent.jar` (`v9.8.0`).
- **Observed Telemetry:**
  - `GET /graphql` (`{ version }`) returned `"10.1.0-d28dfea"`.
  - `listServices(layer: "GENERAL")` discovered `apm-sample-app` (`type: "Tomcat"`, `isReal: true`).
  - `listServices(layer: "VIRTUAL_DATABASE")` automatically synthesized `localhost:-1` (`type: "H2"`, `isReal: false`).
  - `getServiceTopology` produced 3 nodes (`User` -> `apm-sample-app` -> `localhost:-1`) with `SERVER` and `CLIENT` detect points.
  - `queryBasicTraces` captured `GET:/api/external` (942ms), `GET:/api/slow` (906ms), `HikariCP/Connection/getConnection` (827ms), `GET:/api/downstream` (726ms), `GET:/api/thread-activity` (467ms), and error traces (`GET:/api/sql-error`, `isError: true`).
  - Booster UI showed live metrics: `Load: 53 calls/min`, `Success Rate: 81.13%`, `Latency: 123 ms`, `Apdex: 0.783`.

### 4.2 SigNoz (`v0.154.1` Multi-Container Stack)
- **Setup:** Initially tested `signoz/signoz-standalone:latest` ([signoz/docker-compose.yml](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/installations/signoz/docker-compose.yml)), where the Go UI/API (`:8080`) booted and `POST /api/v1/register` succeeded, but its internal systemd `clickhouse-server.service` stayed inactive on macOS Docker Desktop. We resolved this by deploying a 6-container stack ([signoz-multi/docker-compose.yml](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/installations/signoz-multi/docker-compose.yml)): `zookeeper` (`signoz/zookeeper:3.7.1`), `init-clickhouse`, `clickhouse` (`clickhouse/clickhouse-server:25.12.5`), `telemetrystore-migrator` (`signoz/signoz-otel-collector:v0.144.15`), `otel-collector`, and `signoz` (`signoz/signoz:latest`).
- **Runtime Verification:** Instrumented `apm-sample-app` with `opentelemetry-javaagent-v2.34.0.jar` (`OTLP/gRPC :4317`).
- **Observed Telemetry (ClickHouse & Live UI):**
  - `signoz_traces.signoz_index_v3`: **171 total spans, 15 error spans** (`GET /api/slow` avg `391.67 ms`, `GET /api/thread-activity` avg `240.57 ms`, `GET /api/external` avg `82.43 ms`, `OrderRepository.findAll`, `SELECT apmdb.orders`).
  - `signoz_metrics.samples_v4`: **703 metric samples** generated by `signozspanmetrics/delta` + OTel runtime metrics.
  - **Live Chrome UI (`v0.154.1`):** Services list showed `apm-sample-app` (`P99: 691.31 ms`, `Error Rate: 21.28%`, `OPS/sec: 0.03`); Service Dashboard rendered `Latency (p99/p50/p90)`, `Apdex (0.5)`, `DB Call Metrics` (`h2`), and `External Metrics` (`127.0.0.1:`); `TraceDetailsV3` rendered synchronized **Flame Graph + Waterfall** for `GET /api/external` (`85 ms`, 13 spans) and exception stack traces for `GET /api/sql-error`; `Service Map` rendered `apm-sample-app -> h2`; `Exceptions` grouped all 3 exception types (`BadSqlGrammarException`, `IllegalStateException`, `JdbcSQLSyntaxErrorException`, 5 occurrences each).

### 4.3 Elastic APM `8.17.3`
- **Setup:** [elastic-apm/docker-compose.yml](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/installations/elastic-apm/docker-compose.yml) running `elasticsearch:8.17.3` (`1.5 GB` heap, single-node, security disabled), `apm-server:8.17.3` (`:8200`), and `kibana:8.17.3` (`:5601`).
- **Runtime Verification:** Elasticsearch became healthy in 22s; APM Server in 1s. Instrumented `apm-sample-app` with `elastic-apm-agent-1.57.2.jar`.
- **Observed Telemetry:**
  - `traces-apm*` indexed **94 documents** (53 transactions + spans) into `.ds-traces-apm-default-2026.12.15-000001`; `logs-apm*` indexed **15 error documents**.
  - Sample transaction document verified: `service.name: "apm-sample-app"`, `transaction.name: "WorkloadController#sqlError"`, `http.response.status_code: 500`, `transaction.duration.us: 1606`.
  - Kibana APM UI (`/app/apm/services`) displayed `apm-sample-app` (`research` environment, `Latency (avg.): 114–140 ms`, `Throughput: 3.5 tpm`, `Failed transaction rate: 19%`).
  - Navigating to `/app/apm/service-map` revealed a **Platinum License gate** ("Start free 30-day trial — In order to access Service Maps, you must be subscribed to an Elastic Platinum license"). However, the **Dependencies** tab remains available in OSS/Basic (`apm-sample-app` `133 ms`, `h2/apmdb` `2.4 ms`, `16%` failed rate).
  - **Live Chrome Walkthrough (`8.17.3`):** Verified **Transactions** (10 controller methods e.g. `WorkloadController#slow` `394 ms`, `WorkloadController#sqlError` `100%` failed), **Latency Distribution** histogram (`95p` & `Current sample` markers), **Trace Waterfall** (`WorkloadController#externalCall` `87 ms` showing `GET 127.0.0.1 -> downstream -> SELECT FROM orders` + ECS metadata flyout), **Errors** (3 groups with `Culprit` line and collapsed `32 library frames`), and **Metrics** (`CPU usage`, `System memory`, `Heap/Non-Heap`, `Thread Count`, `G1 Young/Old GC`).

---

## 5. Source-Code Architecture Findings

### 5.1 Apache SkyWalking
- **OAP Microkernel (`oap-server/server-library/library-module`):** Every capability is a `ModuleDefine` (declaring `services()`) matched to a `ModuleProvider` selected via `application.yml` (`selector:`). `ModuleManager` + `BootstrapFlow` load providers via `ServiceLoader` in dependency order (`prepare()` → `start()` → `notifyAfterCompleted()` → `notifyBootCompleted()`).
- **Shared Network Server (`skywalking-sharing-server-plugin`):** Netty `GRPCServer` (`:11800`) and Armeria `HTTPServer` (`:12800`) shared across receivers (`TraceSegmentReportServiceHandler`, `JVMMetricReportServiceHandler`, `OpenTelemetryTraceHandler`, `OpenTelemetryMetricHandler`).
- **Domain DSLs (Javassist Runtime Codegen):**
  - **TAL (`oap-server/analyzer/trace-analyzer`, `tal/native-rpc.yaml`):** Parses `Entry`/`Exit` spans and `SegmentRef`s to emit `ServiceRelation` and `EndpointRelation`, synthesizing virtual `USER`, `VIRTUAL_DATABASE`, `VIRTUAL_CACHE`, and `VIRTUAL_MQ` nodes.
  - **OAL (`oal-rt`, `oal/core.oal`):** Compiles metric aggregation expressions into Javassist-generated dispatcher classes at startup.
  - **MAL (`meter-analyzer`) & LAL (`log-analyzer`):** Process Prometheus/OTel meters and logs.
- **Query & Storage:** `query-graphql-plugin` exposes 25+ `.graphqls` schemas (`trace-v2.graphqls`, `topology.graphqls`, `metrics-v3.graphqls`, `alarm.graphqls`, `ebpf-profiling.graphqls`). `StorageDAO` abstracts **BanyanDB** (default), **Elasticsearch**, and **JDBC (H2/MySQL/PostgreSQL)**.
- **Clustering:** `ClusterCoordinator` plugins for `standalone`, `zookeeper`, `kubernetes`, `nacos`, `consul`, `etcd`.

### 5.2 SigNoz
- **Modular Go Monolith (`cmd/community/main.go`, `pkg/signoz/signoz.go`):** Uses `pkg/factory.Registry` to manage 29 domain modules (`pkg/modules/*`) and core services (`apiserver`, `querier`, `ruler`, `alertmanager`, `authz`). `cmd/enterprise/main.go` swaps in EE providers (`ee/query-service/rules` anomaly detection, SAML/OIDC, `ee/auditor`).
- **OTel Collector & ClickHouse Pipeline:** `signoz-otel-collector` (`otel-collector-config.yaml`) receives OTLP (`4317`/`4318`), runs `batch`, `resourcedetection`, and `signozspanmetrics/delta` (deriving RED metrics + exponential histograms from spans), and exports to three ClickHouse databases:
  - `signoz_traces`: `distributed_signoz_index_v3`, `distributed_top_level_operations`, `distributed_dependency_graph_minutes_v2`.
  - `signoz_metrics`: `distributed_samples_v4` (+ `5m`/`30m` rollups), `distributed_exp_hist`, `distributed_time_series_v4`.
  - `signoz_logs`: `distributed_logs_v2`, `distributed_tag_attributes_v2`.
- **Query Engine (`pkg/querier/querier.go`, `pkg/querybuilder/`):** QBv5 uses an ANTLR4 `where_clause_visitor.go` and signal-specific `statementbuilder`s to compile structured queries into ClickHouse SQL, backed by `BucketCache` and a PromQL engine.
- **Control Plane & Auth:** Embedded **OpenFGA** (`pkg/authz/openfgaauthz`) + JWT/API-key `identn` middleware (`pkg/http/middleware/identn.go`), **Bun ORM** (`pkg/sqlstore/`) supporting SQLite WAL or PostgreSQL, and **OpAMP WebSocket (`:4320`)** to push log pipelines and span mappers to collectors.

### 5.3 Elastic APM
- **APM Server (`internal/beater/`):** Single listener (`:8200`) multiplexing HTTP/1.1/2 and gRPC via `github.com/elastic/gmux`. Exposes `/intake/v2/events` (NDJSON), `/v1/{traces,metrics,logs}` (OTLP/HTTP & OTLP/gRPC), and `/config/v1/agents` (central config).
- **Processing & Aggregation:** Local processors (`SetGroupingKey` xxhash, `SetLibraryFrame`, `DropUnsampled`) feed `x-pack/apm-server/aggregation/` (1m/10m/1h RED & service-destination metrics) and `x-pack/apm-server/sampling/` (tail-based sampling buffered in embedded **Pebble DB** + coordinated via Elasticsearch pubsub).
- **Storage:** `go-docappender/v2` bulk-indexes JSON (`1 MiB / 1s`) directly into Elasticsearch Data Streams (`traces-apm-*`, `metrics-apm.*`, `logs-apm.*`) governed by Elasticsearch ILM / Data Stream Lifecycle.
- **Kibana Plugin (`x-pack/solutions/observability/plugins/apm/`):** React frontend + Node/TS server routes (`services`, `transactions`, `traces`, `errors`, `service_map`, `dependencies`, `correlations`, `profiling`) with ES|QL (`FROM <index> | WHERE ...`) drill-down to Discover.

---

## 6. Java Agent Architecture Comparison

Verified via REA `inspect_artifact` on the official JARs and source inspection of `skywalking-java`, `elastic-apm-agent-java`, and OpenTelemetry Java Instrumentation:

| Dimension | SkyWalking Java Agent (`v9.8.0`) | Elastic APM Java Agent (`v1.57.2`) | OpenTelemetry Java Agent (`v2.34.0`) |
|---|---|---|---|
| **JAR Size / Files (REA)** | 30 MB core + 187 plugin JARs (`14,163` files) | 16 MB fat JAR (`11,121` files) | 25 MB fat JAR (`15,909` files) |
| **Entry Points (`MANIFEST.MF`)** | `Premain-Class` only (no `Agent-Class`) | `Premain-Class` + `Agent-Class` (`AgentMain`) | `Premain-Class` + `Agent-Class` (`OpenTelemetryAgent`) |
| **Bytecode Engine** | **Byte Buddy** (`SWAgentBuilderDefault`) | **Byte Buddy** (`POOL_ONLY` + `IndyBootstrap`) | **Byte Buddy** (`AgentBuilder` + `Advice`) |
| **Classloader Isolation** | `AgentClassLoader` per plugin dir | Dual `ShadedClassLoader` (`cached-lookup-key` + `agent`) + `IndyPluginClassLoader` | Isolated `AgentClassLoader` + `InstrumentationModuleClassLoader` |
| **Instrumentation Safety** | `WitnessFinder` (class/method witness checks) | `TypeMatcherPreFilter` + non-inlined `INVOKEDYNAMIC` advice | **Muzzle** (build-time + runtime reference/signature verification) |
| **Per-Instance State** | `EnhancedInstance` mixin field (`_$EnhancedClassField_ws`) | `WeakConcurrentMap` / `CacheKey` lookup | `VirtualField` (Byte Buddy mixin / weak map fallback) |
| **Spring MVC** | `mvc-annotation-5.x-plugin` (`@Controller`, `@RestController`, `HandlerMethod`) | `apm-spring-webmvc` (Spring 5 & 6 transaction naming + exception handler) | `spring-webmvc` (`DispatcherServlet` + `HandlerMapping` route naming) |
| **Servlet / Tomcat** | `tomcat-plugin` (`TomcatInvokeInterceptor`, `ApplicationDispatcher`) | `apm-servlet-plugin` (`Javax`/`Jakarta` Filter & Async) | `servlet` + `tomcat` modules |
| **JDBC** | `jdbc-commons` (`SWPreparedStatement`, URL parsers for H2/MySQL/PG) | `apm-jdbc-plugin` (`ConnectionInstrumentation`, `StatementInstrumentation`) | `jdbc` (`Driver`, `DataSource`, `PreparedStatement` + SQL sanitizer) |
| **HTTP Clients** | `httpClient-4.x`, `httpclient-5.x`, `jdk-httpclient-plugin`, `resttemplate-4.x` | `apm-apache-httpclient{3,4,5}`, `apm-jdk-httpclient`, `apm-spring-resttemplate` | `apache-httpclient`, `java-http-client`, `spring-web` |
| **JVM Metrics** | `JVMService` (`MemoryPoolProvider`, `GCProvider`, `ThreadProvider`, `CPUProvider`) | `AbstractLifecycleListener`s (`JvmGcMetrics`, `JvmMemoryMetrics`, `ThreadMetrics`, `CGroupMetrics`) | `runtime-telemetry-java8/17` (`BufferPool`, `GC`, `MemoryPool`, `Threads`) |
| **Context Propagation** | Proprietary `sw8` (+ `sw8-correlation`, `sw8-x`) | W3C `traceparent` / `tracestate` + `elastic-apm-traceparent` | W3C `traceparent` / `tracestate` / `baggage` (configurable B3/Jaeger) |
| **Transport & Sampling** | gRPC `SegmentObject` streaming (`DataCarrier` ring buffer); rate-limit sampling | NDJSON `POST /intake/v2/events`; `ProbabilitySampler` + central `/config/v1/agents` | OTLP gRPC/HTTP (`BatchSpanProcessor`); `TraceIdRatioBased` / `ParentBased` |

---

## 7. UI/UX Reverse Engineering & Comparison

Desktop (`1440x900`) screenshots captured from our live deployments:
- **SkyWalking Booster UI:** [skywalking-home.png](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/screenshots/skywalking-home.png)
- **SigNoz UI:** [signoz-home.png](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/screenshots/signoz-home.png)
- **Kibana APM Services:** [kibana-apm-services.png](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/screenshots/kibana-apm-services.png)
- **Kibana APM Service Map (License Gate):** [kibana-apm-service-map.png](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/screenshots/kibana-apm-service-map.png)

### Prioritized First-Class UI Sections for Our Product
Based on the live reverse-engineering synthesis, these four capabilities must be **first-class sections** in our navigation (not scattered dashboard widgets):
1. **Application Service Inventory (Elastic-inspired):** Average and P95 latency, throughput with inline sparklines, failed transaction percentage, and `Day-before` comparison.
2. **Trace Investigation (SigNoz-inspired):** Synchronized Flame Graph and Waterfall, span selection and drill-down, SQL and external HTTP call details, and exception stack traces.
3. **Error Investigation (Elastic-inspired):** Grouped exceptions, automated culprit identification, collapsible library frames, and highlighted application source frames.
4. **JVM & Pool Diagnostics (SkyWalking-inspired):** Heap and non-heap memory, GC activity, thread states, HikariCP active/idle connections, and Tomcat thread pool utilization.

### UX Patterns Worth Adopting vs Avoiding
1. **Navigation & Information Hierarchy (Adopt Kibana + SigNoz):**
   - Left collapsible icon+label sidebar grouped by domain (`Observability -> Applications / Services / Traces / Logs / Infrastructure / Alerts / Dashboards / Settings`).
   - Top global bar with **Environment selector**, **Time-range picker** (quick presets like `Last 15m` + custom range + auto-refresh), and **Search/KQL bar**.
2. **Service Inventory Table (Adopt Kibana APM):**
   - Clean 4-column RED summary (`Latency (avg/p95)`, `Throughput (tpm/rps)` with inline sparkline, `Failed transaction rate %`) plus `Comparison: Day before` toggle for instant regression spotting.
3. **Trace Waterfall & Flamegraph (Adopt SigNoz `TraceDetailsV3` + SkyWalking + Kibana Span Flyout):**
   - Dual-mode **Flame Graph + Waterfall** (SigNoz `TraceDetailsV3`, plus SkyWalking's `List / Tree / Table / Statistics` toggles and Kibana's **Latency Distribution** histogram with `95p` marker) with synchronized span selection, color-coded by service/layer (`Http - Tomcat`, `Database - h2`, `apm-sample-app`), and a right-hand **Span Details** drawer showing `db.statement`, exception stack trace, and **collapsed library frames** (Kibana's `32 library frames` collapse + highlighted user `Culprit` line).
4. **Instance-Level Runtime & Pool Diagnostics (Adopt SkyWalking `General-Instance`):**
   - Dedicated **JVM** tab (`Heap/Non-Heap`, `CodeCache/NewGen/OldGen/Metaspace`, `Thread State Count`, `GC Time/Count`, `Class Count`, `CPU %`) alongside **Database Connection Pool** (`HikariCP`: `activeConnections`, `idleConnections`, `threadsAwaitingConnection`) and **Tomcat Thread Pool** (`active_size`, `pool_size`, `queue_size`) charts.
5. **Topology Health Semantics (Adopt SkyWalking Topology):**
   - Explicit threshold legend (`Healthy` vs `Success Rate < 95% and Traffic > 1 call/min`) and configurable `Current Depth` hop selector.
6. **Patterns to Avoid:**
   - **SkyWalking's nested tab-within-icon complexity:** Users must guess which layer icon (`General`, `Mesh`, `Database`) holds their service, and `skywalking-ui` underwent three rewrites (`skywalking-ui` React -> `booster-ui` Vue 3 -> `horizon-ui`).
   - **SigNoz's forced admin-creation wall** without a quick-start sample/demo mode on first boot.

---

## 8. Complete Feature Comparison (16 Categories)

| Category | SkyWalking | SigNoz | Elastic APM | AppDynamics | Dynatrace | Datadog | New Relic | IBM Instana | Splunk Obs | **Our Target** |
|---|---|---|---|---|---|---|---|---|---|---|
| **1. App Monitoring** | OSS | OSS | OSS | Comm (BTs) | Comm | Comm | Comm | Comm | Comm | **Phase 1–3 (Must)** |
| **2. Distributed Tracing** | OSS (`sw8`/OTel) | OSS (OTel) | OSS (W3C/Elastic) | Comm | Comm (PurePath 4) | Comm | Comm | Comm (AutoTrace) | Comm (OTel) | **Phase 3 (Must)** |
| **3. Service Topology** | OSS (TAL) | OSS (ClickHouse) | Comm (Platinum) | Comm (Flow Map) | Comm (Smartscape) | Comm | Comm | Comm (Dyn Graph) | Comm | **Phase 6 (Must)** |
| **4. JVM Monitoring** | OSS | OSS (OTel) | OSS | Comm | Comm | Comm | Comm | Comm | Comm | **Phase 2 (Must)** |
| **5. DB Monitoring** | OSS (Virtual DB) | OSS (Span tags) | OSS (Deps) | Comm (Deep SQL) | Comm | Comm (DBM) | Comm | Comm | Comm | **Phase 4 (Must)** |
| **6. Infrastructure** | OSS (OTel/eBPF) | OSS (OTel) | OSS (Metricbeat) | Comm | Comm (OneAgent) | Comm | Comm | Comm (Host Agent) | Comm | **Phase 8 (Should)** |
| **7. Error Monitoring** | OSS | OSS (Exceptions) | OSS (Grouped) | Comm | Comm | Comm | Comm | Comm | Comm | **Phase 3 (Must)** |
| **8. Logs & Correlation** | OSS (LAL) | OSS (ClickHouse) | OSS (ES) | Comm (Events Svc) | Comm (Grail) | Comm | Comm | Comm | Comm (Log Obs) | **Phase 8 (Should)** |
| **9. Custom Metrics** | OSS (MAL) | OSS (OTel/PromQL) | OSS | Comm | Comm | Comm | Comm | Comm | Comm (SignalFlow) | **Phase 5 (Must)** |
| **10. Continuous Profiling** | OSS (eBPF/Async) | No (Roadmap) | Comm/Beta (eBPF) | Comm (Thread/Mem) | Comm | Comm (JFR/ddprof) | Comm | Comm | Comm (AlwaysOn) | **Phase 9 (Later)** |
| **11. RUM** | OSS (Browser) | No | OSS (RUM JS) | Comm (EUM) | Comm | Comm | Comm | Comm | Comm | **Phase 9 (Later)** |
| **12. Synthetic Monitoring** | No | No | OSS/Comm (Synthetics) | Comm | Comm | Comm | Comm | Comm | Comm (Rigor) | **Phase 9 (Later)** |
| **13. Alerting & Anomaly** | OSS (Threshold) | OSS (Thresh) / EE (Anomaly) | Comm (ML Anomaly) | Comm (Baselines) | Comm (Davis AI) | Comm (Watchdog) | Comm (Applied AI) | Comm | Comm (SignalFlow) | **Phase 7 (Must)** |
| **14. Historical Analytics** | OSS | OSS | OSS (ES\|QL) | Comm | Comm (DQL) | Comm | Comm (NRQL) | Comm | Comm | **Phase 6–7 (Must)** |
| **15. Enterprise RBAC/MT** | Basic | OSS (OpenFGA) / EE (SSO) | Comm (ES Security) | Comm (Granular) | Comm (Mgmt Zones) | Comm | Comm | Comm | Comm | **Phase 10 (Must)** |
| **16. HA & Clustering** | OSS (ZK/K8s/Nacos) | OSS (CH Cluster) | OSS/Comm (ES) | Comm (Controller) | Comm (Managed) | SaaS | SaaS | Comm | SaaS | **Phase 10 (Must)** |

---

## 9. Telemetry Architecture & End-to-End Data Flow

```mermaid
sequenceDiagram
    autonumber
    participant JVM as Target JVM (Tomcat + Spring MVC)
    participant Agent as Java APM Agent (-javaagent)
    participant DB as JDBC / H2 / Postgres
    participant Ingest as Telemetry Collector (OTLP/gRPC)
    participant Store as ClickHouse / Storage
    participant Query as Query & Alert Engine
    participant UI as APM Web Console

    JVM->>Agent: 1. JVM startup -> premain(agentArgs, Instrumentation)
    Agent->>Agent: 2. Load config, isolate ClassLoader, register Byte Buddy ClassFileTransformer
    Note over JVM,Agent: Classes transformed on load (DispatcherServlet, JDBC Driver, HttpClient)
    JVM->>Agent: 3. Incoming HTTP GET /api/orders -> Entry Span created (traceId, spanId)
    Agent->>DB: 4. JDBC PreparedStatement.execute() intercepted -> Exit/Client DB Span (db.statement)
    DB-->>Agent: 5. ResultSet / SQLException -> Span duration & error recorded
    Agent->>Agent: 6. Controller returns HTTP 200 -> Root Span & TraceSegment completed
    Agent->>Ingest: 7. Async batch export (OTLP/gRPC or NDJSON)
    Ingest->>Store: 8. Validate, enrich, compute RED/topology metrics, batch insert
    UI->>Query: 9. User opens Service Overview / Trace Waterfall
    Query->>Store: 10. Execute time-bucketed aggregation / traceId lookup
    Store-->>UI: 11. Render latency percentiles, service map, and span waterfall
    Query->>Query: 12. Scheduled rule evaluates p95/error-rate -> fires Alert if breached
```
*(Source file: [java-instrumentation-sequence.mmd](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/architecture-diagrams/java-instrumentation-sequence.mmd))*

---

## 10. Backend & Storage Comparison

| Storage Engine | Used By | Strengths | Weaknesses | Verdict for Our APM |
|---|---|---|---|---|
| **ClickHouse** | SigNoz | Columnar compression (benchmark hypothesis of 5–10× vs ES—validate with identical workloads/schemas before capacity planning), vectorized SQL aggregations, `Quantile` / `DDSketch` / `MergeTree` TTL, handles high-cardinality traces+metrics+logs in one engine. | Weak full-text inverted index (though token bloom filters help); requires schema design for `traceId` + time partitioning. | **Recommended (Primary Telemetry Store)** |
| **Elasticsearch** | Elastic APM, SkyWalking (opt) | Best-in-class full-text log search, mature ILM/data streams, ES\|QL. | High JVM heap/RAM footprint (~2–4× ClickHouse for traces), slower high-cardinality group-bys, Platinum license gates in Elastic stack. | Alternative if heavy log full-text search is primary |
| **BanyanDB** | SkyWalking (default) | Purpose-built for SkyWalking streams & measures. | Tightly coupled to SkyWalking OAP; smaller ecosystem & tooling maturity. | Not recommended for independent platform |
| **PostgreSQL** | SigNoz (opt), SkyWalking (opt) | ACID transactions, JSONB, mature ops, ideal for tenants, RBAC, alert rules, dashboards, baselines. | Does not scale to high-volume raw spans (>10k spans/sec) without TimescaleDB/partitioning. | **Recommended (Control Plane Metadata Store)** |
| **Prometheus / VictoriaMetrics** | Splunk/OTel ecosystems | Standard PromQL, low-footprint time-series metrics. | Metrics-only (cannot store traces/logs); cardinality explosion on per-endpoint/per-instance labels. | Optional sidecar; ClickHouse can serve metrics initially |

---

## 11. Enterprise Capability Comparison

What separates **AppDynamics** and **Dynatrace** from open-source tools:
1. **Business Transaction (BT) Grouping & Segmentation:** AppDynamics prevents metric cardinality explosion by normalizing `/users/123/orders` -> `/users/*/orders` and allowing custom BT rules (headers, Spring annotations, method params). *We must build URL normalization & BT naming rules into our Java agent & ingestion pipeline.*
2. **Dynamic Baselines & Causal RCA:** Static thresholds cause alert fatigue. AppDynamics computes rolling hourly/daily/weekly baselines; Dynatrace Davis AI traverses the Smartscape dependency graph to suppress downstream symptom alerts and emit a single root-cause incident. *We should implement rolling EWMA/seasonal baselines in Phase 7.*
3. **Central Agent Control Plane:** Elastic APM's `/config/v1/agents` (ETag polling) and SigNoz's OpAMP (`:4320`) allow changing sampling rates, log levels, and instrumentation toggles without restarting JVMs. *We should include a central Agent Config API from Phase 1.*
4. **RBAC & Logical Multi-Tenancy:** SigNoz's embedded OpenFGA + `org_id` tenant isolation and Dynatrace's Management Zones show how to isolate teams/environments cleanly inside a single cluster.

---

## 12. Technology Stack Recommendations

| Layer | Recommended Technology | Rationale & Trade-Offs |
|---|---|---|
| **Backend Control & Query** | **Java 21 + Spring Boot 3.x** (Modular Monolith) | Aligns with target enterprise Java expertise; Spring Web MVC + Spring Security (OIDC/SAML/JWT) + Spring Data JPA + gRPC (`grpc-spring-boot-starter`). |
| **Java Instrumentation Agent** | **Byte Buddy + OpenTelemetry Java Agent SDK / Extension** | Reuses battle-tested **Muzzle** safety checks, `VirtualField`, W3C `traceparent`, and 100+ library instrumentations (Spring MVC, Tomcat, JDBC, HttpClient) while adding custom enterprise extensions (BT naming, central config polling). |
| **Telemetry Collector / Pipeline** | **OpenTelemetry Collector (OTLP gRPC `:4317` / HTTP `:4318`)** | Vendor-neutral ingestion; handles batching, PII scrubbing, span-to-RED metrics, and ClickHouse export. |
| **Message Broker (Scale-Out)** | **Apache Kafka** (Optional, Phase 10 / >50k spans/s) | Omit in MVP to avoid ops overhead; introduce between OTLP Gateway and Stream Processor when ingestion bursts require durable backpressure. |
| **Telemetry Storage** | **ClickHouse** | Unified high-compression columnar store for traces, spans, RED/JVM metrics, and correlated logs. |
| **Metadata Storage** | **PostgreSQL 16** | Stores organizations, applications, registered agent instances, RBAC policies, alert rules, baselines, and dashboard JSON. |
| **Frontend Console** | **React 18 + TypeScript + Vite + Ant Design/Tailwind + uPlot + ECharts** | `uPlot` for ultra-fast high-density time-series (used by SigNoz); `ECharts` / `react-force-graph-2d` for topology maps and flamegraphs. |
| **Infrastructure** | **Docker, Docker Compose, Kubernetes, Nginx, Jenkins** | Docker Compose for local/single-node; Kubernetes Helm + StatefulSets for ClickHouse/PG HA; Nginx as TLS/reverse-proxy gateway. |

---

## 13. Proposed APM Architecture

1. **Monitoring Agents:**
   - **Java APM Agent (`-javaagent`):** Byte Buddy + OTel Extension, isolated `AgentClassLoader`, exports OTLP/gRPC (`traces` + `JVM metrics` + `app logs`). Polls Control Plane for dynamic sampling & BT rules.
   - **Infrastructure / OTel Collector:** Host metrics (`cpu`, `mem`, `disk`, `net`) + container metrics exported via OTLP.
2. **Telemetry Plane:**
   - **OTLP Ingestion Gateway:** Authenticates `X-API-Key` / mTLS, enforces per-tenant rate limits, validates payloads.
   - **Stream Processor:** Normalizes URLs, scrubs PII (credit cards, tokens), computes 1m RED metrics & service-to-service dependency edges, applies tail-based sampling (keep 100% errors & slow traces > p95, sample normal traffic).
3. **Control & Analytics Plane (Spring Boot 3 Modular Monolith):**
   - **Application & Agent Registry:** Heartbeats, JVM metadata (JDK version, args, host), central config distribution.
   - **Query & Topology Service:** Translates UI filter/group-by requests into parameterized ClickHouse SQL.
   - **Alerting & Baseline Engine:** Evaluates static thresholds + rolling EWMA baselines on 1m intervals; dispatches Slack/Email/Webhook/PagerDuty.
   - **RBAC & Multi-Tenancy:** `tenant_id` / `environment` partitioning enforced at API & ClickHouse query layer.

---

## 14. Architecture Diagrams

All five Mermaid diagrams are saved in `architecture-diagrams/`:
- [proposed-apm-architecture.mmd](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/architecture-diagrams/proposed-apm-architecture.mmd)
- [skywalking-architecture.mmd](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/architecture-diagrams/skywalking-architecture.mmd)
- [signoz-architecture.mmd](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/architecture-diagrams/signoz-architecture.mmd)
- [elastic-apm-architecture.mmd](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/architecture-diagrams/elastic-apm-architecture.mmd)
- [java-instrumentation-sequence.mmd](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/architecture-diagrams/java-instrumentation-sequence.mmd)

```mermaid
flowchart TB
    subgraph Targets["Monitored Workloads"]
        JavaApp["Java Enterprise Apps (Spring MVC / Tomcat)\nJava APM Agent (-javaagent, Byte Buddy + OTel API)"]
        OtherApps["Future Polyglot Apps (.NET, Node.js, Python)\nOpenTelemetry SDKs"]
        Infra["Host / Container / DB Metrics\nOTel Collector (Hostmetrics + Prometheus)"]
    end

    subgraph Ingestion["Telemetry Plane (Stateless Collectors)"]
        OTLPIn["OTLP Ingestion Gateway (gRPC :4317 / HTTP :4318)\nAuth (API Key/mTLS) + Rate Limiting + Validation"]
        Kafka["Apache Kafka (Optional Buffer >50k spans/s)\nPartitioned by tenant_id + trace_id"]
        Processor["Stream Processor / OTel Collector\nPII Scrubbing + Tail Sampling + RED/Service-Map Aggregation"]
    end

    subgraph Storage["Polyglot Storage Tier"]
        CH["ClickHouse\nTraces, High-Cardinality Spans, Logs, Rollup Metrics"]
        PG["PostgreSQL\nControl Plane: Tenants, Apps, RBAC, Alerts, Dashboards"]
        Redis["Redis (Optional)\nQuery Cache & Alert State"]
    end

    subgraph Control["Control & Analytics Plane (Modular Spring Boot 3 / Java 21)"]
        API["REST / GraphQL API Gateway\nSpring Security (OIDC/SAML + RBAC)"]
        QuerySvc["Query & Topology Service\nSQL Builder -> ClickHouse"]
        AlertSvc["Alerting & Baseline Engine\nStatic Thresholds + EWMA/Seasonal Anomaly"]
        AgentCfg["Agent Control Service\nDynamic Sampling & Instrumentation Rules"]
    end

    UI["Enterprise APM Console\nReact 18 + TypeScript + Vite + uPlot/ECharts"]

    JavaApp -- "OTLP/gRPC" --> OTLPIn
    OtherApps -- "OTLP/gRPC" --> OTLPIn
    Infra -- "OTLP/gRPC" --> OTLPIn
    OTLPIn --> Processor
    OTLPIn -. "High-Scale Mode" .-> Kafka -.-> Processor
    Processor --> CH
    API --> QuerySvc --> CH
    API --> PG
    API --> Redis
    AlertSvc --> QuerySvc
    AlertSvc --> PG
    AgentCfg --> PG
    AgentCfg -. "Dynamic Config" .-> JavaApp
    UI --> API
```

---

## 15. Major Architectural Decisions (ADRs)

| ID | Decision | Alternatives Rejected | Rationale |
|---|---|---|---|
| **ADR-1** | **OTLP Wire Protocol** | Proprietary binary protocol (like `sw8` gRPC) | Avoids lock-in, natively supports polyglot OTel SDKs, and interoperates with existing OTel Collectors. |
| **ADR-2** | **OTel Java Agent Extensions First (+ Byte Buddy)** | Writing a custom Java agent from scratch | Start with OpenTelemetry Java instrumentation extensions (reusing **Muzzle**, `VirtualField`, W3C `traceparent`, and 100+ library hooks) and build custom Byte Buddy instrumentation only where existing extensions fall short. |
| **ADR-3** | **ClickHouse + PostgreSQL** | Single Elasticsearch or single PostgreSQL | ClickHouse provides strong columnar compression (to be benchmarked under identical workloads/schemas) and sub-second trace/metric OLAP; PostgreSQL handles transactional control-plane state cleanly. |
| **ADR-4** | **Modular Monolith with Logical Plane Separation** | 10+ microservices from Day 1 | Avoids distributed systems overhead during MVP while keeping **telemetry ingestion and control plane logically separated** (independent thread pools, resource limits, and failure isolation) for clean future extraction. |
| **ADR-5** | **Defer Kafka to >50k spans/s** | Mandatory Kafka in MVP | OTel Collector + ClickHouse async batch inserts handle tens of thousands of spans/sec directly with far simpler ops. |

---

## 16. Phased Implementation Roadmap (Phases 0–10)

> **Mandatory Engineering Principle (Phases 1–10):** All phases must follow the **Open-Source Reuse & Comprehensive APM Feature Unification** policy tracked in [unified-feature-inventory.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/unified-feature-inventory.md) (Prefer *Direct Reuse / Copy → Integrate → Extend → Custom Build* from our researched repositories and proven OSS projects rather than reinventing functionality).

### Phase 0: Architecture & Technology Decisions *(Completed — [phase-0-report.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/phase-0/phase-0-report.md))*
- **Objectives:** Finalize ADRs, ClickHouse/PostgreSQL schemas, OTLP data contracts, and repo scaffolding.
- **Scope & Components:** Monorepo layout (`agent/`, `collector/`, `backend/`, `frontend/`), CI/CD (Jenkins), Docker Compose dev stack.
- **Dependencies:** None.
- **Tasks:** Define ClickHouse `spans`, `metrics_1m`, `service_edges` DDL; Flyway migrations for PostgreSQL; OpenAPI specs.
- **Testing & Acceptance:** Schema migration tests pass on clean containers; ADRs signed off.
- **Risks:** Premature schema over-engineering — mitigate by keeping `attributes` as `Map(LowCardinality(String), String)` in ClickHouse.

### Phase 1: Core APM Platform Foundation & Application Registration
- **Objectives:** Stand up Spring Boot 3 Control Plane, PostgreSQL metadata, API Key auth, and React shell.
- **Scope & Components:** `tenant`, `application`, `agent_instance`, `api_key` modules; React + Vite + Ant Design UI shell.
- **Dependencies:** Phase 0.
- **Tasks:** Implement `POST /api/v1/agents/heartbeat`, `GET /api/v1/agents/config` (ETag), application inventory UI.
- **Testing & Acceptance:** Register an app, issue API key, verify heartbeat updates `last_seen` in UI.
- **Risks:** Auth token leakage — mitigate with hashed API keys (`SHA-256`) and TLS.

### Phase 2: Java Agent & JVM Instrumentation
- **Objectives:** Build `-javaagent` JAR with Byte Buddy classloader isolation and JVM metrics collection.
- **Scope & Components:** `premain` bootstrap, `AgentClassLoader`, `MemoryPoolMXBean`, `GarbageCollectorMXBean`, `ThreadMXBean`, `OperatingSystemMXBean`.
- **Dependencies:** Phase 1.
- **Tasks:** Package shaded agent JAR; emit JVM metrics via OTLP/gRPC; build JVM Dashboard UI (heap/non-heap, GC pause, thread states, CPU).
- **Testing & Acceptance:** Attach to Spring Boot 3 / Tomcat 10 app; verify <2% CPU overhead and live JVM charts under `/memory-pressure` and `/thread-activity`.
- **Risks:** Classloader conflicts with Tomcat/Spring — mitigate via strict shading and `Indy`/Muzzle isolation.

### Phase 3: HTTP Transaction Monitoring & Distributed Tracing
- **Objectives:** Capture incoming HTTP requests, Spring MVC route names, exceptions, and W3C `traceparent` propagation.
- **Scope & Components:** Servlet/Tomcat & Spring MVC instrumentation, Apache HttpClient / JDK `HttpClient` / `RestTemplate` propagation, Trace Explorer & Waterfall UI.
- **Dependencies:** Phase 2.
- **Tasks:** Implement URL normalization rules (BT naming), error/stack-trace capture, ClickHouse trace ingestion, and Trace Waterfall UI.
- **Testing & Acceptance:** Execute `/external` (multi-hop) and `/error`; verify single unified `traceId` waterfall and grouped error stack trace in UI.
- **Risks:** High-cardinality URLs (`/orders/123`) — mitigate with Spring `HandlerMapping` pattern extraction (`GET /orders/{id}`).

### Phase 4: JDBC & Database Monitoring
- **Objectives:** Associate SQL queries, execution times, and SQL errors with parent transactions.
- **Scope & Components:** JDBC `Driver`/`PreparedStatement` instrumentation, SQL parameterization/sanitization, Database Monitoring UI (slow queries, call volume, error rate).
- **Dependencies:** Phase 3.
- **Tasks:** Capture `db.system`, `db.statement` (redacting literals), `db.operation`, and `SQLException` details; build DB tab in Service Detail.
- **Testing & Acceptance:** Run `/orders` and `/sql-error`; verify SQL spans nested under HTTP transaction and slow query table populated.
- **Risks:** Sensitive PII in SQL literals — mitigate by mandatory `?` parameterization before export.

### Phase 5: Telemetry Ingestion, Processing & Storage Hardening
- **Objectives:** Productionize OTLP Ingestion Gateway, tail-based sampling, and ClickHouse 1m/10m/1h materialized rollups.
- **Scope & Components:** OTel Collector custom processors, ClickHouse Materialized Views (`red_metrics_1m`), TTL retention policies.
- **Dependencies:** Phase 3–4.
- **Tasks:** Configure 7-day raw trace TTL + 90-day 1m rollup TTL; implement tail sampling (100% errors + latency > threshold, 10% normal).
- **Testing & Acceptance:** Sustained load test at 5,000 spans/sec with zero dropped error traces.
- **Risks:** ClickHouse `Too many parts` — mitigate with batch sizes >= 5,000 rows or async inserts.

### Phase 6: Application Dashboards & Service Topology
- **Objectives:** Auto-discover service dependency graphs and provide customizable dashboards.
- **Scope & Components:** `service_dependency_edges` ClickHouse table, interactive Topology Map (`react-force-graph-2d`), Dashboard Builder (`react-grid-layout` + `uPlot`).
- **Dependencies:** Phase 5.
- **Tasks:** Emit `CLIENT`/`SERVER` edge metrics from spans; build clickable Service Map with health badges (green/yellow/red) and custom dashboard CRUD.
- **Testing & Acceptance:** Service Map renders `User -> apm-sample-app -> H2/External` with live RPM, p95, and error%.
- **Risks:** Graph clutter at 100+ services — mitigate with environment/group filtering and node clustering.

### Phase 7: Alerting, Anomaly Detection & Root-Cause Analysis
- **Objectives:** Automated alerting on RED/JVM metrics with dynamic baselines and topology-aware RCA hints.
- **Scope & Components:** Scheduled Rule Evaluator, EWMA/seasonal baseline calculator, Notification dispatcher (Slack, Email, Webhook), Incident correlation.
- **Dependencies:** Phase 6.
- **Tasks:** Implement threshold & baseline rules, alert state machine (`OK -> PENDING -> FIRING -> RESOLVED`), and correlated trace/error links in alert payloads.
- **Testing & Acceptance:** Trigger `/slow` and `/error` bursts; alert fires within 60s with direct link to offending trace.
- **Risks:** Alert storms — mitigate with group-by deduplication and topology-aware symptom suppression.

### Phase 8: Infrastructure Monitoring & Log Correlation
- **Objectives:** Unify host/container metrics and application logs with traces (`trace_id` / `span_id` injection).
- **Scope & Components:** Log4j2/Logback MDC `trace_id` injection in Java agent, OTel Collector `hostmetrics` + `filelog`, Logs Explorer UI.
- **Dependencies:** Phase 5.
- **Tasks:** Add `logs` ClickHouse table with token bloom-filter index; add "View Logs for Trace" button in Trace Waterfall.
- **Testing & Acceptance:** Click a failed trace span and view exact correlated Logback error lines.
- **Risks:** Log volume explosion — mitigate with sampling/filtering and strict TTLs.

### Phase 9: Advanced Capabilities (Profiling, RUM, Synthetics)
- **Objectives:** Add JFR-based Continuous Profiling, Browser RUM JS SDK, and Synthetic HTTP/Browser checks.
- **Scope & Components:** JFR/async-profiler integration in Java agent, lightweight `@our-apm/rum` JS snippet, scheduled synthetic runner.
- **Dependencies:** Phase 6–8.
- **Tasks:** Correlate JFR CPU/allocation flamegraphs to `span_id`; ingest Web Vitals (`LCP`, `INP`, `CLS`) linked via `traceparent`.
- **Testing & Acceptance:** End-to-end trace from browser click -> Spring Boot -> SQL -> CPU flamegraph.
- **Risks:** Profiling overhead — keep JFR sampling interval conservative (10–20ms, <1.5% CPU).

### Phase 10: Enterprise Security, Scalability & Multi-Tenancy
- **Objectives:** Full enterprise readiness: OIDC/SAML SSO, fine-grained RBAC, audit logs, Kafka buffer, ClickHouse clustering.
- **Scope & Components:** Spring Security OIDC/SAML2, OpenFGA or RBAC policy engine, Kafka ingestion buffer, Kubernetes Helm charts.
- **Dependencies:** Phase 1–9.
- **Tasks:** Enforce `tenant_id` isolation across all APIs/queries, add immutable audit log, benchmark 50k+ spans/sec with Kafka + 3-node ClickHouse.
- **Testing & Acceptance:** Cross-tenant isolation penetration test passes; rolling upgrade with zero downtime.
- **Risks:** Multi-tenant noisy neighbors — mitigate with per-tenant OTLP rate limits and ClickHouse query quotas.

---

## 17. Risks and Technical Challenges

1. **JVM Bytecode Fragility:** Incompatible framework versions can cause `VerifyError` or `NoSuchMethodError` in production JVMs. *Mitigation:* Use Byte Buddy + Muzzle compile/runtime verification and comprehensive integration test matrices (Tomcat 9/10, Spring Boot 2.7/3.x, JDK 11/17/21).
2. **High-Cardinality Metric Explosion:** Unparameterized URLs or user IDs in metric labels crash TSDBs. *Mitigation:* Enforce route-pattern naming at the agent and cap unique metric series per service.
3. **ClickHouse Operational Complexity:** Distributed ClickHouse + Keeper/ZooKeeper requires careful shard/partition tuning. *Mitigation:* Start single-node ClickHouse with NVMe storage and automated TTLs; scale to sharded cluster only in Phase 10.
4. **Tail-Based Sampling Memory/State:** Buffering incomplete traces across collector nodes requires trace-ID-consistent routing. *Mitigation:* Use OTel Collector `loadbalancing` exporter (`routing_key: traceID`) in front of tail-sampling collectors.

---

## 18. Licensing Considerations

- **Apache-2.0 (`skywalking`, `skywalking-java`, `opentelemetry-java-instrumentation`, `elastic-apm-agent-java`):** Permissive; allows commercial/proprietary derivatives with attribution (`NOTICE` / `LICENSE` preservation).
- **MIT Expat (`signoz` OSS core):** Permissive; however, `ee/` and `cmd/enterprise/` are governed by the **SigNoz Enterprise License** (requires commercial license for production).
- **Elastic License 2.0 / SSPL (`elastic-apm-server/x-pack/`, `elastic-kibana/x-pack/`):** Source-available, **not** open-source; prohibits offering as a managed service and gates enterprise features.
- **Clean-Room Policy:** No code will be copied from Elastic `x-pack/` or SigNoz `ee/`. Our platform will be built cleanly using Apache-2.0 / MIT dependencies (Spring Boot, Byte Buddy, OpenTelemetry SDK, ClickHouse, React).

---

## 19. Research Limitations and Unverified Findings

1. **`signoz-standalone` Systemd Quirk (Resolved via Multi-Container Stack):** The all-in-one `signoz/signoz-standalone:latest` image had an inactive systemd `clickhouse-server.service` on macOS Docker Desktop; deploying the 6-container `signoz-multi` stack resolved this completely and enabled full live ClickHouse + Chrome UI verification.
2. **SkyWalking `query-protocol` & `skywalking-ui` Revisions:** In the cloned `skywalking` repo, `query-protocol/` is an uninitialized git submodule (though all Java GraphQL resolvers were inspected, and live GraphQL queries succeeded against `10.1.0`). The cloned `skywalking-ui` repo is the legacy `6.0.0-SNAPSHOT` React/dva UI, while `10.1.0` Docker ran Booster UI (Vue 3) and `master` `docker-compose.yml` references Horizon UI (`10.5.0`).
3. **Commercial Platforms:** AppDynamics, Dynatrace, Datadog, New Relic, IBM Instana, and Splunk Observability Cloud were evaluated via official vendor documentation and architectural disclosures rather than live enterprise SaaS deployments.

---

## 20. Final Recommendations

1. **Adopt a Hybrid Open-Standards Core:** Build on **OTLP** + **Byte Buddy / OpenTelemetry Java Extensions** + **ClickHouse** + **PostgreSQL** + **Java 21 / Spring Boot 3** + **React / TypeScript / uPlot**.
2. **Differentiate on Enterprise Java & RCA UX:** Focus early engineering on **Business Transaction auto-discovery**, **zero-config SQL/Spring MVC correlation**, **interactive Service Maps**, and **baseline-driven alerting**—the exact capabilities that drive enterprise adoption of AppDynamics and Dynatrace.
3. **Start with Phase 0–4 MVP:** Deliver an end-to-end Java APM vertical slice (Agent -> OTLP -> ClickHouse -> Service/Trace/SQL UI) within the first milestone before expanding into profiling, RUM, or multi-node Kafka clustering.
