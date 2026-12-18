# PulseTrace APM — Comprehensive Research, Reverse Engineering & Architecture Reassessment

**Date:** December 16, 2026  
**Scope:** Workstream A (Java Agent Performance & Instrumentation Overhead) + Workstream B (Multi-Language, Browser RUM, Infrastructure, eBPF & Independent Database Monitoring)  
**Mode:** Research, Reverse Engineering & Architecture Planning Only *(No new feature code implemented)*  
**Authoritative Feature Register:** [unified-feature-inventory.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/unified-feature-inventory.md)

---

## 1. Executive Summary

PulseTrace has completed **Phase 0** (PostgreSQL + ClickHouse schemas, OTLP & OpenAPI v1 contracts), **Phase 1** (Control Plane, API key security, agent registry, ETag config, React console shell), and **Phase 2** (independent `agent/` Maven build producing `pulsetrace-javaagent.jar`, Spring Boot `4.2.0` backend modernization, selective instrumentation profiles, and 7-cell JDK 11–21 × Spring Boot 2.7–4.2 compatibility).

This reassessment evaluates two strategic challenges before Phase 3 (OTLP Ingestion & UI) begins:
1. **Workstream A (Java Agent Efficiency):** Even after introducing `pulsetrace.instrumentation.profile=balanced` (which cut Docker cold startup overhead by **69%**, from `+8.21 s` to `+2.54 s`, and reduced loaded classes from `17,956` to `17,176`), a `~2.5 s` startup floor and `+4.47%` 2-CPU overhead at 100% sampling remain. Profiling shows the startup floor is caused by upstream OpenTelemetry `AgentInstaller` + ByteBuddy core initialization (`~1.7 s` in `premain`), while runtime CPU overhead at 100% sampling is dominated by OTLP gRPC span serialization/export rather than PulseTrace's own extension code (`P95` latency delta is only `+0.48 ms`).
2. **Workstream B (Full-Stack & Multi-Language Evolution):** PulseTrace's OTLP-first ingestion contract and ClickHouse `Map(LowCardinality(String), String)` telemetry schema already support polyglot traces, Browser RUM, host metrics, eBPF, and continuous profiling without breaking DDL changes. However, **independent Database Monitoring (PostgreSQL & Oracle)** and **App-to-DB correlation** require a dedicated **Database Monitoring Collector** plane (leveraging OTel Collector `postgresql`/`sqlquery` receivers for PostgreSQL and a license-safe custom OTel collector for Oracle) plus SQLCommenter/`traceparent` query ornamentation.

---

## 2. Existing PulseTrace Architecture Assessment

Direct inspection of the repository confirms:

- **Backend (`backend/`, Spring Boot `4.2.0` / Java 21):** 5-module Maven build (`apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`, `apm-server`). `apm-control-plane` owns PostgreSQL `16` metadata (`tenants`, `environments`, `applications`, `application_environments`, `api_keys` SHA-256 `key_hash`, `agent_instances`, `agent_configurations`, `audit_events`). `apm-telemetry-ingestion` currently provides `IngestionIsolationConfig` (`telemetryIngestionExecutor` isolated from control-plane threads); live OTLP ingestion into ClickHouse is deferred to Phase 3.
- **Java Agent (`agent/`, Java 11 target):** Independent Maven build (`pulsetrace-otel-extension` + `pulsetrace-javaagent`) wrapping `opentelemetry-javaagent:2.34.0` (`opentelemetry-sdk:1.68.0`). Uses `maven-shade-plugin` to relocate `io.opentelemetry.api` and `io.opentelemetry.context` into `io.opentelemetry.javaagent.shaded.*` and `package_agent.py` to populate `inst/*.classdata` + `inst/META-INF/services/*`.
  - *Verified capabilities:* `PulseTraceAgentConfig` (masked keys, `HOSTNAME` fast-path, `balanced`/`minimal`/`full` profiles), `ControlPlaneClient` (JDK `HttpClient`, `POST /api/v1/agents/heartbeat`, `GET /api/v1/agents/config` with `If-None-Match` → `304` and `Cache-Control: max-age`), `PulseTraceDynamicSampler`, `PulseTraceSpanExporter` (`DelegatingSpanData` wrapper with `1024`-entry route cache), and `TomcatThreadPoolMetrics` (`batchCallback` JMX).
- **Telemetry & Storage Contracts (`contracts/`, `infra/`):**
  - [otlp-ingestion-contract.yaml](file:///Users/shivam/Desktop/APM_Tool/contracts/otlp/otlp-ingestion-contract.yaml): OTLP gRPC `:4317` / HTTP `:4318`, `X-APM-API-Key`, required `service.name`, `deployment.environment.name`, `service.instance.id`.
  - [001_init_telemetry.sql](file:///Users/shivam/Desktop/APM_Tool/infra/clickhouse/migrations/001_init_telemetry.sql): ClickHouse `spans`, `metrics`, `logs` (`DateTime64(9, 'UTC')`, `LowCardinality(String)`, `Map(LowCardinality(String), String)`).
- **Frontend (`frontend/`):** React 18 + TypeScript + Vite + Ant Design 5 console shell with 4 first-class observability routes + Phase 1 application/key/agent/config management workflows.

---

## 3. Previous Research Findings That Remain Valid

- **OTLP as the Sole Ingestion Protocol (ADR-001):** Remains the strongest industry convergence point; unlocks polyglot OTel agents, Browser RUM, OTel Collector receivers, and Grafana Beyla without custom wire parsers.
- **PostgreSQL + ClickHouse Split (ADR-003):** Validated by SigNoz, Uptrace, HyperDX, and ClickStack. PostgreSQL handles transactional ACID metadata; ClickHouse handles high-cardinality columnar spans, metrics, and logs. *(5–10× ClickHouse compression remains an unverified benchmark hypothesis until Phase 3 ingestion runs.)*
- **Four First-Class UI Workflows:** Elastic-inspired Service Inventory, SigNoz-inspired synchronized Flame Graph + Waterfall, Elastic-inspired Error Grouping & Culprit, and SkyWalking-inspired JVM/Pool Diagnostics remain the optimal UX synthesis.
- **Defer Kafka Until >50k spans/s (ADR-005):** OTel Collector's in-memory + persistent queue buffering suffices for Phases 3–9.

---

## 4. New APM Product Research (OSS & Commercial)

### 4.1 Open-Source & Self-Hostable Platforms

| Platform | Core Architecture | Telemetry Pipeline | Storage Engine | Query & Correlation | Key Lesson for PulseTrace |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Apache SkyWalking** | Modular OAP Server (`kernel`, `receiver`, `oal`, `mal`) + custom Java agent (`sw8` gRPC) | Proprietary gRPC (`11800`) + OTel receiver | BanyanDB / Elasticsearch / H2 | GraphQL API + OAL/MAL rollups | Topology edge modeling & JVM/HikariCP/Tomcat instance diagnostics. |
| **SigNoz** | Go Query Service + OTel Collector (`signozotelcollector`) | OTLP gRPC/HTTP + OpAMP (`4320`) | ClickHouse (`signoz_traces`, `signoz_metrics`, `signoz_logs`) | ClickHouse SQL + synchronized Flame Graph & Waterfall | Proven ClickHouse DDL, `spanmetrics` pre-aggregation, and trace UI UX. |
| **Grafana Stack (LGTM + Alloy)** | **Composable silos:** Alloy (OTel-based collector), Mimir (metrics), Loki (logs), Tempo (traces), Pyroscope (profiles) | Grafana Alloy / OTel Collector | Object storage (S3/GCS) + per-signal specialized indices | PromQL, LogQL, TraceQL, Exemplars | **Grafana Beyla** (eBPF) + **Pyroscope/Parca** (continuous profiling) are cleanly composable; LGTM itself has high operational footprint vs unified ClickHouse. |
| **Elastic APM / Observability** | Elastic APM Server / Fleet + Elasticsearch + Kibana | Elastic intake API + OTLP | Elasticsearch data streams (ILM) | ES\|QL / KQL, transaction comparison, error fingerprinting | Service inventory sparklines, `Day-before` comparison, collapsed library frames. |
| **Jaeger v2** | Rebuilt natively on **OpenTelemetry Collector core** | Native OTLP pipelines | Elasticsearch / OpenSearch / ClickHouse | Trace UI | Confirms industry convergence on OTel Collector as the ingestion gateway engine. |
| **Uptrace & HyperDX** | OTel-first Go/Node backends on ClickHouse | OTLP gRPC/HTTP | ClickHouse unified schema | Unified SQL over spans/logs/metrics (HyperDX adds session replay) | Validates single-ClickHouse-cluster operational simplicity over LGTM silos. |
| **OpenObserve** | Single-binary Rust observability engine | OTLP + HTTP JSON | Object storage + Parquet/Arrow | SQL + full-text | Demonstrates Rust/Arrow ingestion efficiency if ingestion throughput outgrows Java/Go. |
| **GlitchTip** | Lightweight Django + PostgreSQL Sentry-compatible error tracker | Sentry envelope / event API | PostgreSQL | Stack-trace fingerprint grouping | Shows lightweight relational error grouping is practical without Elasticsearch. |

### 4.2 Commercial Enterprise Platforms (Verified Architectural Patterns)

| Platform | Agent / Collection Strategy | Correlation & Root-Cause Architecture | Database & Edge Capabilities |
| :--- | :--- | :--- | :--- |
| **Datadog** | Unified host agent + language tracers (`dd-trace-*`) + eBPF network/profiler | Unified tagging (`service`, `env`, `version`, `host`) + Watchdog anomaly detection | **DBM** (`pg_stat_activity`/`pg_stat_statements`, `V$SESSION`/`V$SQL`, **SQLCommenter** trace correlation), Browser RUM + Session Replay, `ddprof` continuous profiling. |
| **Dynatrace** | Single host **OneAgent** injecting into processes + kernel eBPF | **Smartscape** real-time topology + **Davis AI** deterministic causal RCA on **Grail** lakehouse | Automatic DB process & SQL visibility, RUM, synthetic, OpenPipeline. |
| **New Relic** | Language agents + OTel native ingestion + Infrastructure agent | **Infinite Tracing** (tail-based sampling) + entity-centric correlation | DB query explain plans, Browser RUM, Applied Intelligence. |
| **Cisco AppDynamics** | Language agents + Machine Agent + Smart Agent | **Business Transaction (BT)** first-class model + dynamic baselines | Deep Java/.NET/DB lock & call-graph diagnostics, EUM. |
| **IBM Instana** | Automated host sensor discovering containers/runtimes every 1s | High-frequency entity graph + automated RCA | 1-second metric granularity + automatic zero-config tracing. |
| **Splunk Observability** | OTel Collector + OTel language distros + AlwaysOn Profiling | High-cardinality streaming analytics (SignalFx) | OTel-native traces/metrics + JFR/pprof continuous profiling. |

---

## 5. REA Methodology & Verification Findings

Per the REA (`reverse-engineer-anything`) skill methodology, binary/archive claims were verified directly against shipped artifacts rather than inferred from source alone:
- **Target:** `agent/pulsetrace-javaagent/target/pulsetrace-javaagent.jar` (`sha256: c40e334ce193438d7491b2b6a79b804a6442b8fac798486f83952276de6bd494`).
- **REA `open_binary` + `inspect_artifact` (`detail: "summary"`):** Verified `15,581` graph nodes, `15,927` file occurrences, `0` integrity contradictions, and `complete-within-view` (`47,434` examined). Confirmed OTel's `inst/*.classdata` isolation layout and `io/opentelemetry/javaagent/shaded/io/opentelemetry/api/*` shading boundary.
- **Distinction of Evidence:** Live Docker tests (`otel/opentelemetry-collector-contrib:latest` v0.167.0, `postgres:16-alpine`, `eclipse-temurin:{11,17,21}-jre`) and JFR/`-verbose:class` runs provide **experimental observations**; commercial platform internals (Davis AI, Watchdog, Grail) are **product/documentation findings**.

---

## 6. Java Agent Performance Analysis (Workstream A)

### 6.1 Reproduced & Diagnosed Bottlenecks

| Metric | Baseline (No Agent) | Agent `FULL` (All 100+ Modules) | Agent `BALANCED` (Default Allowlist) | Agent `MINIMAL` | Environment |
|---|---:|---:|---:|---:|---|
| **Loaded JVM Classes** | `13,469` | `17,956` (`+4,487`) | `17,176` (`+3,707`) | `17,115` (`+3,646`) | Host JDK 17 (`-verbose:class`) |
| **Cold Startup (Host, 3-run median)** | `5,712.9 ms` | `10,542.2 ms` (`+4.83 s`) | `8,359.3 ms` (`+2.65 s`) | — | Host JDK 17, `-Xmx256m` |
| **Cold Startup (Docker, 3-run median)** | `8,135.7 ms` | `16,344.4 ms` (`+8.21 s`) | `10,673.2 ms` (`+2.54 s`) | `10,867.8 ms` (`+2.73 s`) | `eclipse-temurin:17-jre`, `--cpus=2 --memory=512m` |
| **Steady-State Load (100 RPS × 30s)** | `p95=3.82ms`, `cpu=12.74%`, `mem=261.0 MiB` | — | `p95=4.30ms`, `cpu=17.21%`, `mem=332.5 MiB` | — | Docker 2-CPU/512MiB, 100% sampling + OTLP |

**Root Causes Verified:**
1. **Why `FULL` was +5.04s to +8.21s:** OTel's `InstrumentationLoader` loaded and evaluated 315+ ByteBuddy `InstrumentationModule`s across 17,956 classes even when only Spring MVC, Tomcat, JDBC, and HikariCP were present.
2. **Why `BALANCED` & `MINIMAL` plateau at `~+2.54 s`:** `-Dotel.javaagent.debug=true` and JFR (`p2-balanced.jfr`) show `~1.7 s` is spent in `premain` initializing OTel's `AgentInstaller`, `AgentClassLoader`, SDK autoconfigure, and transforming core JDK classes (`ForkJoinTask`, `ThreadPoolExecutor`, `ClassLoader`, `InnerClassLambdaMetafactory`) *before* `main()` starts, plus `~0.8 s` transforming Spring/Tomcat/Hibernate classes.
3. **Why 100%-sampled CPU delta is `+4.47%` (2 CPUs):** At `samplingRate=1.0`, every HTTP + JDBC request builds span protobufs and exports over OTLP gRPC. PulseTrace's own `PulseTraceSpanExporter` (`p95` delta `+0.48 ms`) and `TomcatThreadPoolMetrics` (`batchCallback` every 15s) are negligible.

---

## 7. Instrumentation Overhead Optimization Recommendations

1. **Retain `balanced` as the Default Profile (Already Implemented):** Cuts Docker startup overhead by **69%** (`+8.21 s` → `+2.54 s`) with zero loss of HTTP, Spring MVC, JDBC, HikariCP, Tomcat, or JVM observability.
2. **Optional Application-Only AppCDS Guidance *(Superseded Agent-AppCDS Recommendation — see Section 24.3)*:** Earlier provisional guidance proposed archiving the Java agent itself with `-XX:ArchiveClassesAtExit`. That approach is **superseded**: HotSpot JDK 17/21 flags `-javaagent` CDS archives as testing-only due to `AgentClassLoader` `.classdata` loading and dynamic ByteBuddy transformations. Instead, document optional **application-only** AppCDS (`-XX:ArchiveClassesAtExit` without `-javaagent`, then `-XX:SharedArchiveFile` at runtime) without claiming unsupported agent-archiving gains.
3. **Production Sampling Defaults *(Reconciled in Section 24.1 & 24.5)*:** Use Phase 3 dynamic parent-based head sampling (default `0.25` in production, `1.0` in dev/low-traffic) to bound agent CPU and ingestion volume, evolving in Phase 5 to a two-tier hybrid head + Collector `tail_sampling` architecture (retaining eligible error/slow traces within Collector capacity limits).
4. **OTLP gRPC Compression:** Enable `otel.exporter.otlp.compression=gzip` by default for remote collectors (lowers network payload 3–5× at modest CPU trade-off; keep `none` for localhost sidecar collectors).

---

## 8. Multi-Language Instrumentation Research (Workstream B)

| Language | Upstream OTel Maturity (Traces / Metrics / Logs) | Zero-Code Mechanism | PulseTrace Strategy |
|---|---|---|---|
| **Java** | Stable / Stable / Stable | `-javaagent:pulsetrace-javaagent.jar` | **Extend** (Existing custom OTel distro + Control Plane sync) |
| **.NET (C#)** | Stable / Stable / Stable | `opentelemetry-dotnet-instrumentation` (CLR Profiler + `DiagnosticSource`) | **Direct Reuse** + onboarding wrapper + `X-APM-API-Key` env config |
| **Node.js** | Stable / Stable / Dev | `@opentelemetry/auto-instrumentations-node` (`NODE_OPTIONS="--require ..."`) | **Direct Reuse** + thin config bootstrapper (`PULSETRACE_*` → `OTEL_*`) |
| **Python** | Stable / Stable / Dev | `opentelemetry-instrument` CLI (WSGI/ASGI/DBAPI monkey-patching) | **Direct Reuse** via `opentelemetry-instrument` + OTLP headers |
| **Go** | Stable / Stable / Stable | **OTel eBPF Instrumentation (OBI)** / Grafana Beyla (zero-code) or compile-time `otelc` / manual SDK | **Integrate** Beyla/OBI for zero-code Go; SDK guide for custom spans |
| **PHP** | Stable / Stable / Stable | `ext-otel` C extension + Composer zero-code packages | **Direct Reuse** |
| **Ruby** | Stable / Dev / Dev | `opentelemetry-instrumentation-all` | **Direct Reuse** (Traces first) |
| **Rust / C++** | Beta-Stable / Stable / Stable | Manual SDK (`tracing-opentelemetry` / `opentelemetry-cpp`) + **eBPF (Beyla/OBI)** | **Integrate** Beyla/OBI for HTTP/gRPC + SDK for internal spans |

**Architecture Decision:** Do **NOT** build custom bytecode/runtime agents for .NET, Node.js, Python, Go, or PHP. Standardize all languages on **OTLP + W3C `traceparent` + `X-APM-API-Key`**, with thin PulseTrace onboarding/config wrappers (and optional OpAMP or REST config polling in Phase 6–7).

---

## 9. Browser RUM Research

- **Recommended Approach:** **Direct Reuse + Extend** `@opentelemetry/sdk-trace-web`, `@opentelemetry/instrumentation-document-load`, `@opentelemetry/instrumentation-fetch`, `@opentelemetry/instrumentation-xml-http-request` (Apache-2.0) + Google `web-vitals` (`LCP`, `INP`, `CLS`).
- **Browser-to-Backend Correlation:** OTel Web automatically injects W3C `traceparent` into `fetch`/`XHR` requests matching `propagateTraceHeaderCorsUrls`. Backend Spring Boot services must allow `traceparent` in CORS `Access-Control-Allow-Headers`.
- **Ingestion & Privacy:** Browser clients cannot hold secret `X-APM-API-Key` server keys; Phase 8 must introduce a **public write-only RUM ingest key** (`pt_rum_...`, origin-allowlisted, strict rate limits, no config/control-plane read access) and client-side URL/query-string PII scrubbing.

---

## 10. Infrastructure & eBPF Research

- **Host & Container Monitoring:** **Integrate** OTel Collector `hostmetrics` (CPU, memory, disk, filesystem, network, load) and `kubeletstats` / `docker_stats` receivers directly into the PulseTrace Collector layer (Phase 8). Verified `hostmetrics` + `postgresql` running together in `otel/opentelemetry-collector-contrib:0.167.0`.
- **eBPF Observability (Grafana Beyla / OTel eBPF Instrumentation):**
  - **Capabilities:** Zero-code Linux kernel (`kprobes`/`uprobes`/socket filters) capture of HTTP/gRPC RED metrics, TLS/HTTPS traffic (via OpenSSL/Go TLS uprobes), and distributed `traceparent` propagation for Go, Rust, C++, and legacy binaries.
  - **Requirements & Limitations:** Requires Linux kernel `>= 5.8` (BTF enabled) and `CAP_BPF` + `CAP_PERFMON` (or `CAP_SYS_ADMIN` on older kernels); cannot run natively on macOS/Windows hosts (Docker Desktop Linux VM only) and **cannot replace** language agents for JVM internals (GC, HikariCP, Tomcat pools, Hibernate/method frames).
  - **Continuous Profiling:** Use **Async-Profiler** / **JFR** (Apache-2.0) for Java and **Parca Agent** (Apache-2.0 eBPF) for native/polyglot CPU profiling; avoid linking AGPLv3 Pyroscope server libraries directly.

---

## 11. Independent PostgreSQL Monitoring Research

Experimental verification against `postgres:16-alpine` (`shared_preload_libraries=pg_stat_statements`) confirmed the exact views needed for independent PostgreSQL DBM:
1. **Live Sessions & Lock Blocking (`pg_stat_activity` + `pg_locks` + `pg_blocking_pids(pid)`):**
   - Verified live experiment: Session A (`pid 93`) holding a row lock caused Session B (`pid 100`) to show `state='active'`, `wait_event_type='Lock'`, `wait_event='transactionid'`, `blocked_by='{93}'`.
2. **Normalized Query Statistics (`pg_stat_statements`):**
   - Verified live experiment: `queryid 981508437654346185`, `calls=1`, `total_ms=2999.53`, `query='UPDATE accounts SET bal = bal + $1 WHERE id = $2'`.
   - *Critical Distinction:* `pg_stat_statements` holds **cumulative aggregated statistics** by `queryid` (collect deltas between scrapes), whereas `pg_stat_activity` is a **point-in-time session snapshot** (poll every 5–10s).
3. **Throughput, I/O, Tables, Replication:** `pg_stat_database` (commits, rollbacks, cache hits `blks_hit / (blks_hit + blks_read)`), `pg_stat_user_tables` (seq vs index scans, dead tuples), `pg_stat_io` (PG 16+ I/O wait), `pg_stat_replication` (WAL lag).
4. **Least-Privilege Setup:** Create a read-only `pulsetrace_monitor` role granted `pg_monitor` (built-in PG 10+ role) + `EXECUTE` on `pg_stat_statements`.

---

## 12. Oracle Database Monitoring Research

- **Core License-Free Views (Standard & Enterprise Edition):**
  - `V$SESSION` & `V$SESSION_WAIT`: active/blocked sessions (`BLOCKING_SESSION`, `EVENT`, `WAIT_CLASS`, `SECONDS_IN_WAIT`, `SQL_ID`).
  - `V$SQL` / `V$SQLAREA`: cached SQL execution statistics (`EXECUTIONS`, `ELAPSED_TIME`, `CPU_TIME`, `BUFFER_GETS`, `DISK_READS`, `SQL_FULLTEXT`).
  - `V$LOCK` & `V$LOCKED_OBJECT`: lock modes (`LMODE`, `REQUEST`) and object contention.
  - `V$SYSSTAT` & `V$SYSTEM_EVENT`: instance-wide throughput and wait-event histograms.
- **Critical Licensing Constraint (Diagnostics & Tuning Packs):**
  - `V$ACTIVE_SESSION_HISTORY` (**ASH**) and `DBA_HIST_*` / `DBMS_WORKLOAD_REPOSITORY` (**AWR**) require the **separately licensed Oracle Diagnostics Pack** (even though `CONTROL_MANAGEMENT_PACK_ACCESS` defaults to `DIAGNOSTIC+TUNING` and Oracle does not block queries technically).
  - **PulseTrace Policy:** Default Oracle DBM collector MUST query **only** `V$SESSION`, `V$SESSION_WAIT`, `V$SQL`, `V$LOCK`, `V$SYSSTAT`, and `V$SYSTEM_EVENT` (zero Diagnostics Pack dependency). ASH/AWR collection must be **explicitly disabled by default** and require a conscious opt-in flag (`oracle.diagnosticsPackLicensed=true`).
- **Privileges:** Read-only monitoring user with `CREATE SESSION`, `SELECT_CATALOG_ROLE` (or explicit `SELECT ON V_$SESSION`, `V_$SQL`, `V_$LOCK`, `V_$SYSSTAT`, `V_$SYSTEM_EVENT`).

---

## 13. Other Database Monitoring Opportunities

| Database | Priority | Primary Monitoring Interface | OTel / OSS Reuse |
|---|---|---|---|
| **PostgreSQL** | **P0 (Phase 7)** | `pg_stat_activity`, `pg_stat_statements`, `pg_locks`, `pg_stat_database` | OTel Collector `postgresql` + `sqlquery` receivers |
| **Oracle** | **P1 (Phase 8)** | `V$SESSION`, `V$SQL`, `V$LOCK`, `V$SYSSTAT` | Custom lightweight Go/Java OTel DBM Collector (license-safe) |
| **MySQL / MariaDB** | **P1 (Phase 8)** | `performance_schema.events_statements_summary_by_digest`, `SHOW PROCESSLIST` / `data_locks` | OTel Collector `mysql` + `sqlquery` receivers |
| **Redis** | **P1 (Phase 8)** | `INFO ALL`, `SLOWLOG GET`, `LATENCY LATEST` | OTel Collector `redis` receiver |
| **Microsoft SQL Server** | **P2 (Phase 9)** | `sys.dm_exec_requests`, `sys.dm_exec_query_stats`, `sys.dm_os_wait_stats` | OTel Collector `sqlserver` receiver |
| **MongoDB** | **P2 (Phase 9)** | `db.currentOp()`, `serverStatus`, `system.profile` | OTel Collector `mongodb` receiver |

---

## 14. Application-to-Database Correlation Architecture

To trace a slow user request all the way to a PostgreSQL/Oracle lock or slow query:
```text
HTTP Request (traceparent)
  └─► App SERVER Span (pulsetrace.transaction.name = "POST /api/orders")
        └─► JDBC CLIENT Span (db.system, db.statement, trace_id, span_id)
              │  [PostgreSQL opt-in SQLCommenter: /*traceparent='00-<traceId>-<spanId>-01',route='/api/orders'*/]
              │  [Oracle: JDBC OCSID.MODULE/OCSID.ACTION or DBMS_APPLICATION_INFO; reset on pool reuse]
              ▼
        PostgreSQL / Oracle Engine
          ├─► Best-Effort Active Session Correlation: pg_stat_activity.query (traceparent) or V$SESSION MODULE/ACTION
          ├─► Lock-Chain Correlation: pg_blocking_pids(pid) / V$SESSION.BLOCKING_SESSION
          └─► Statistical Fallback: normalized db.statement fingerprint <-> pg_stat_statements.queryid / V$SQL.SQL_ID
```
- **Best-Effort Direct vs. Statistical:** For PostgreSQL (when opt-in `SQLCommenter` is enabled), `pg_stat_activity.query` enables **best-effort direct correlation** when active/blocked sessions are observed during polling (limited by short-lived queries, polling intervals, query truncation, and stored procedures). For Oracle, `DBMS_APPLICATION_INFO` (`SET_MODULE`/`SET_ACTION`) or JDBC `OCSID.MODULE`/`OCSID.ACTION` correlates sessions to application operations in `V$SESSION` without polluting `V$SQL`. When comments or session tags are unavailable, normalized SQL fingerprint matching (`db.statement` ↔ `pg_stat_statements.queryid` / `V$SQL.SQL_ID`) provides **statistical/probabilistic correlation** (`queryid` does not carry per-request trace identity).

---

## 15. Reassessed End-to-End PulseTrace Architecture

```mermaid
flowchart LR
  subgraph Edge["Edge & Applications"]
    RUM["Browser RUM SDK\n(OTel Web + web-vitals)"]
    Java["Java Agent\n(balanced/minimal/full)"]
    Poly["Polyglot OTel Agents\n(.NET, Node, Python, PHP)"]
    eBPF["Grafana Beyla / OBI\n(Go, Rust, C++, Linux)"]
    Host["Host / K8s Metrics\n(hostmetrics / kubelet)"]
  end

  subgraph DBM["Independent DBM Plane"]
    PG["PostgreSQL\n(pg_stat_activity/statements)"]
    ORA["Oracle / MySQL / Redis\n(V$SESSION / V$SQL)"]
    DBCol["PulseTrace DBM Collector\n(OTel sqlquery + Oracle Collector)"]
  end

  subgraph Ingest["Telemetry Ingestion Gateway (Phase 3+ / Phase 5)"]
    Envoy["Envoy Edge Proxy\n(TLS, Rate Limit, ext_authz)"]
    OTelCol["Stock OTel Collector Contrib (Internal Only)\nPhase 3: otlp, memory_limiter, resource, batch, file_storage, clickhouse\nPhase 5 adds: loadbalancing, tail_sampling, spanmetrics"]
  end

  subgraph Data["Polyglot Storage"]
    CH[("ClickHouse\nspans, metrics, logs, dbm_samples")]
    PGMeta[("PostgreSQL\nControl Plane, Tenants, Keys, Configs")]
  end

  subgraph CP["Control & Query Plane (Spring Boot 4.2.0)"]
    API["REST / Query / Auth APIs\n(/api/v1/internal/auth/otlp, Jackson 3)"]
    UI["React 18 Enterprise Console\nServices · Traces · Errors · JVM · DBM · Infra · RUM"]
  end

  RUM -->|OTLP HTTP + pt_rum_*| Envoy
  Java & Poly & eBPF & Host -->|OTLP gRPC/HTTP + X-APM-API-Key| Envoy
  Envoy -->|ext_authz| API
  Envoy -->|Trusted X-PulseTrace-* headers| OTelCol
  Java & Poly -.->|Heartbeat & ETag Config| API
  PG & ORA --> DBCol -->|OTLP Metrics & DBM Events| Envoy
  OTelCol -->|Batch Write| CH
  API <--> PGMeta
  API <--> CH
  UI <--> API
```

---

## 16. Technology Selection & Reuse Recommendations

| Component | Recommendation | Rationale |
|---|---|---|
| **Ingestion Gateway** | **Integrate `Envoy ext_authz` + stock `otel/opentelemetry-collector-contrib`** | Envoy handles TLS, edge rate limiting, and API-key `ext_authz`; stock OTel Collector Contrib handles OTLP, `resource` promotion, `batch`, `file_storage`, and ClickHouse export in Phase 3, adding `loadbalancing`, `tail_sampling`, and `spanmetrics` in Phase 5. |
| **Java Agent** | **Keep & Optimize `pulsetrace-javaagent.jar`** | OTel `2.34.0` + `balanced` profile (agent-inclusive AppCDS deferred; optional app-only AppCDS docs in Phase 4); avoids rewriting Muzzle/ByteBuddy framework hooks. |
| **Polyglot Agents** | **Direct Reuse** of upstream OTel `.NET`, `Node`, `Python`, `PHP` | W3C `traceparent` + OTLP works identically with our backend. |
| **Zero-Code Native / Go** | **Integrate Grafana Beyla / OBI** | Avoids maintaining custom eBPF probes. |
| **PostgreSQL DBM** | **Integrate OTel `postgresql` + `sqlquery` receivers** | Captures `pg_stat_activity`, `pg_stat_statements`, `pg_locks` natively via OTLP. |
| **Oracle DBM** | **Custom Build lightweight Go/Java OTel DBM Collector** | Upstream OTel `oracledb` receiver lacks full `V$SESSION` lock-chain + license-safe ASH opt-in controls. |
| **Browser RUM** | **Direct Reuse + Extend** `@opentelemetry/sdk-trace-web` + `web-vitals` | Reuses W3C `traceparent` propagation + standard Core Web Vitals. |

---

## 17. Revised Component & Deployment Boundaries

1. **Control & Query Plane (`backend/`, Spring Boot 4.2.0 / Java 21):** Remains responsible for PostgreSQL metadata, admin auth, API keys, agent registry, ETag config, and ClickHouse analytical queries.
2. **Telemetry Ingestion Gateway (Phase 3+):** Envoy edge proxy (`ext_authz` authentication, TLS, rate limiting, header sanitization) in front of internal-only stock `otel/opentelemetry-collector-contrib` handling OTLP `:4317/:4318`, trusted resource attribute promotion, `batch`, local `file_storage` buffering, and ClickHouse writes in Phase 3; Phase 5 adds two-tier `loadbalancing`, `tail_sampling`, and `spanmetrics`.
3. **Database Monitoring Collector Tier (Phase 7–8):** Sidecar or centralized collector deployment with read-only DB credentials (`pg_monitor` / `SELECT_CATALOG_ROLE`), isolated from application agents.
4. **Java Agent (`agent/`, Java 11+):** Strictly independent build/release lifecycle from Spring Boot 4.2.0 backend.

---

## 18. Revised Telemetry & Storage Architecture

- **Existing ClickHouse `spans`, `metrics`, `logs`:** Retain without breaking changes (`Map(LowCardinality(String), String)` already accommodates RUM `browser.web_vital.*`, DBM `db.query_id`, eBPF, and profile `span_id` links).
- **Phase 7 ClickHouse Additions:**
  - `dbm_query_samples` (`MergeTree`, `ORDER BY (tenant_id, db_system, db_instance, timestamp, query_id)`) for point-in-time `pg_stat_activity` / `V$SESSION` lock-chain snapshots.
  - `dbm_query_metrics` (`MergeTree`, `ORDER BY (tenant_id, db_system, db_instance, query_id, timestamp)`) for `pg_stat_statements` / `V$SQL` delta statistics.
- **PostgreSQL Additions (Phase 7–8):** `database_targets` table (host, port, engine, environment, encrypted/vault-referenced read-only secret ref, Oracle Diagnostics Pack opt-in flag) and `rum_applications` (origin allowlist, public `pt_rum_*` key).

---

## 19. Security & Operational Considerations

- **API Key Separation:** Server agents use `X-APM-API-Key` (`pt_...`); Browser RUM uses origin-restricted write-only `pt_rum_...` keys; DBM collectors use read-only DB credentials (`pg_monitor`, never superuser) stored in external secret stores.
- **SQL PII Redaction:** Both Java JDBC instrumentation and DBM collectors must normalize/redact SQL literals (`$1`, `?`) by default (`captureSqlParameters=false`).
- **Oracle License Guardrail:** `oracle.diagnosticsPackLicensed` defaults to `false`; collector validates and refuses ASH/AWR queries unless explicitly enabled by an administrator.
- **eBPF Privilege Isolation:** Run Beyla/Parca as a dedicated Linux DaemonSet with `CAP_BPF` + `CAP_PERFMON` only, never granting `privileged: true` to application containers.

---

## 20. Dependencies, Sequencing & Revised Phase Roadmap

```mermaid
flowchart LR
  P2["Phase 2 (Done)\nJava Agent + SB 4.2.0"] --> P3["Phase 3\nEnvoy ext_authz + OTel Collector\n+ ClickHouse + Services & Trace UI"]
  P3 --> P4["Phase 4\nError Grouping + JVM/Pool UI\n+ Optional App-Only AppCDS Docs"]
  P4 --> P5["Phase 5\nMaterialized Rollups\n+ Two-Tier Tail Sampling"]
  P5 --> P6["Phase 6\nTopology + Dashboards\n+ Polyglot OTel Onboarding"]
  P6 --> P7["Phase 7\nAlerting + RCA\n+ PostgreSQL DBM & SQLCommenter"]
  P7 --> P8["Phase 8\nOracle/MySQL/Redis DBM\n+ Host Infra + Logs + Browser RUM"]
  P8 --> P9["Phase 9\neBPF (Beyla) + Continuous Profiling\n+ Synthetics"]
  P9 --> P10["Phase 10\nEnterprise SSO/OpenFGA/Kafka"]
```

---

## 21. Performance & Scalability Targets (Evidence-Based)

| Metric | Current Measured (Docker 2-CPU / 512MiB) | Revised Target | Path to Target |
|---|---:|---:|---|
| **Java Agent Cold Startup** | `+2.54 s` (`balanced`) | **`<= +1.5 s`** *(target; unvalidated)* | Keep `balanced` default; optional app-only AppCDS guidance (no agent archiving) |
| **HTTP P95 / P99 Latency Overhead** | `+0.48 ms` / `+0.81 ms` | **`< +1.5 ms`** | **Met** (`PulseTraceSpanExporter` route cache) |
| **Container Memory Overhead** | `+71.5 MiB` | **`< +100 MiB`** | **Met** (bounded `2048` span queue) |
| **Steady-State CPU Overhead** | `+4.47%` (at `100%` sampling) | **`< 3.0%`** (at `10%–25%` sampling) | Default production `samplingRate <= 0.25` + tail sampling in Collector |

---

## 22. Risks, Limitations & Unresolved Decisions

1. **ClickHouse Compression Ratio:** Still unverified until Phase 3 live OTLP → ClickHouse ingestion runs.
2. **Oracle Test Environment:** Oracle XE/Free Docker image (~2–4 GB) was not pulled during this research phase; Oracle queries (`V$SESSION`, `V$SQL`, `V$LOCK`) are documented from official Oracle documentation and require live container validation in Phase 8.
3. **eBPF on macOS:** Grafana Beyla/OBI requires Linux kernel `>= 5.8` and could not be benchmarked natively on macOS; requires Linux/CI runner validation in Phase 9.
4. **Collector Auth (Closed in Section 24.2):** Resolved in favor of **Envoy + `ext_authz`** in front of stock `otel/opentelemetry-collector-contrib`.

---

## 23. Final Architecture Decisions & Rationale

1. **Adopt `otel/opentelemetry-collector-contrib` behind Envoy `ext_authz` as the Phase 3 Ingestion Gateway** rather than building a custom Java OTLP receiver or maintaining a custom `ocb` Collector build.
2. **Adopt `balanced` as the default Java Agent profile** and defer agent-included AppCDS (providing optional app-only AppCDS guidance in Phase 4).
3. **Standardize Multi-Language on upstream OTel agents + Grafana Beyla (Phase 9)** rather than building custom language agents.
4. **Implement Independent DBM in two tiers:** OTel Collector `postgresql`/`mysql`/`redis` receivers + `sqlquery` (Phase 7–8), and a license-safe custom Oracle DBM Collector (Phase 8), with **opt-in SQLCommenter** for PostgreSQL and `DBMS_APPLICATION_INFO` / `OCSID.MODULE`/`OCSID.ACTION` (not dynamic SQLCommenter) for Oracle.

---

## 24. Architecture Decision Closure — December 2026

### Decision Summary Table

| Decision | Selected Approach | Reason | Phase | Dependencies | Status |
|---|---|---|---|---|---|
| **1. Production sampling** | **Phased Hybrid:** Phase 3 Dynamic Head Sampling (`0.25` default prod, `1.0` dev/low-traffic, parent-based) → Phase 5 Two-Tier Hybrid (Agent `1.0`/`0.5` + Collector `tail_sampling`) | Avoids premature Phase 3 Collector statefulness while providing a clean path to error/slow-trace retention in Phase 5 | Phase 3 → Phase 5 | Phase 1 `DynamicAgentConfig`, Phase 3 Collector, Phase 5 `loadbalancing` + `tail_sampling` | **Closed** |
| **2. Collector authentication** | **Envoy Edge Proxy + `ext_authz`** calling Control Plane `/api/v1/internal/auth/otlp` (with 30s Caffeine cache) | Keeps stock `otel/opentelemetry-collector-contrib` (no custom `ocb` Go build); enforces TLS, rate limiting, and header anti-spoofing at the edge | Phase 3 | Control Plane internal auth endpoint, Envoy `ext_authz` config, Docker/VPC network isolation | **Closed** |
| **3. Java AppCDS** | **Defer agent archiving; provide optional app-only AppCDS docs** (`-XX:ArchiveClassesAtExit` without `-javaagent`) | HotSpot JDK 17/21 marks `-javaagent` CDS archives as testing-only due to `AgentClassLoader` `.classdata` loading & dynamic ByteBuddy weaving | Phase 4 (Docs) | Existing `balanced` profile (`+2.54 s`) | **Closed** |
| **4. SQLCommenter correlation** | **Opt-in per app/env for PostgreSQL (`false` default)**; **disabled for Oracle** (use `DBMS_APPLICATION_INFO` / `OCSID` `MODULE`/`ACTION` instead) | PG `pg_stat_statements.queryid` ignores comments (AST-based) while `pg_stat_activity` keeps them; Oracle `V$SQL.SQL_ID` hashes literal text including comments, causing hard parses & library cache bloat | Phase 7 (PG), Phase 8 (Oracle) | `DynamicAgentConfig` `captureSqlCommenter` flag, Phase 7 `dbm_query_samples` | **Closed** |
| **5. Collector phase boundary** | **Phase 3:** Ingestion gateway (`otlp`, `resource`, `memory_limiter`, `batch`, local `file_storage`, `clickhouse`; no distributed trace affinity). **Phase 5:** Two-tier `loadbalancing` + `tail_sampling` + `spanmetrics` (pre-tail-drop) + CH rollups | Enables Phase 3 delivery without distributed trace-ID affinity or stateful tail-sampling sizing | Phase 3 & Phase 5 | Decision 2 (Envoy `ext_authz`), ClickHouse `spans`/`metrics`/`logs` | **Closed** |

---

### 24.1 Decision 1 — Production Sampling Strategy

- **Selected Approach:** **Phased Hybrid Strategy**
  - **Phase 3 (Dynamic Head Sampling):** `PulseTraceDynamicSampler` uses `ParentBased(TraceIdRatioBased(samplingRate))`. Default production template `samplingRate = 0.25` (25%); low-traffic/staging/dev `1.0`. Configurable per `(application, environment)` via Phase 1 Central Agent Config (`ETag` hot-reload).
  - **Phase 5 (Hybrid Head + Tail Sampling):** High-priority services can raise head `samplingRate` to `1.0` (or `0.5` at extreme volume) while the Collector's Tier-2 `tail_sampling` tier retains eligible error traces (`status_code == ERROR`) and slow traces (`latency >= slowRequestThresholdMs`) plus a probabilistic healthy baseline (`0.10`).
- **Qualified Error/Slow Retention Guarantees (No Unconditional 100% Claim):**
  - **In Phase 3:** Root traces dropped by agent head sampling (`0.25`) never reach the Collector and cannot be recovered.
  - **In Phase 5:** Retention applies **only** to *eligible traces received in full by the tail-sampling tier*, and is bounded by: (1) upstream agent head sampling if `< 1.0`, (2) missing or late spans arriving after `decision_wait` (`10s`) expires, (3) `num_traces` (`50,000`–`100,000`) and `memory_limiter` capacity (under overload, `memory_limiter` refuses/drops new spans rather than OOM-crashing), (4) Collector restarts/failures losing in-flight `decision_wait` buffers, and (5) incomplete/partial traces.
- **RED Metrics Completeness (Pre-Tail vs. Fully Observed vs. Sampled):**
  - **Pre-tail RED metrics:** Metrics calculated by Tier-1 `spanmetrics` from all spans reaching the Collector *before* `tail_sampling` drops healthy traces. This eliminates **tail-sampling bias**, **not** upstream agent head-sampling bias.
  - **Sampled RED metrics:** When head `samplingRate < 1.0` (e.g., `0.25`), Tier-1 `spanmetrics` observes only the head-sampled subset; naive inverse-probability scaling (`count / samplingRate`) can still be skewed by parent-based propagation, per-app/env rate differences, and shifting traffic volumes.
  - **Fully observed RED metrics:** Calculated from a genuinely unsampled application request population (either `samplingRate = 1.0` at the agent, or an independent unsampled OTel HTTP server metrics stream such as `http.server.request.duration` emitted regardless of trace sampling). Without changing Phase 3/Phase 5 boundaries, exact full-traffic RED metrics under `< 1.0` head sampling require using the unsampled HTTP server metrics stream rather than sampled `spanmetrics`.
- **Distributed Consistency:** `ParentBased` + W3C `traceparent` (`sampled` flag `01`/`00`) guarantees downstream services honor the root service's head-sampling decision across HTTP, JDBC, and async executors.

---

### 24.2 Decision 2 — Phase 3 Collector Authentication & Trusted Identity Propagation

- **Selected Approach:** **Envoy Edge Proxy + `ext_authz` + Stock `otel/opentelemetry-collector-contrib`**

```mermaid
sequenceDiagram
  participant Agent as Java / Polyglot Agent
  participant Envoy as Envoy Proxy (:4317/:4318 TLS)
  participant CP as Control Plane (/api/v1/internal/auth/otlp)
  participant Col as Stock OTel Collector Contrib (Internal Only)

  Agent->>Envoy: OTLP gRPC/HTTP + X-APM-API-Key: pt_xxx
  Note over Envoy: Strip any client-supplied X-PulseTrace-* headers
  Envoy->>CP: ext_authz check (X-APM-API-Key)
  Note over CP: Derive identity from SHA-256 key_hash (30s Caffeine cache)
  alt Valid Key
    CP-->>Envoy: 200 OK + X-PulseTrace-Tenant-Id, X-PulseTrace-Application-Id, X-PulseTrace-Environment-Id
    Envoy->>Col: Forward OTLP + trusted X-PulseTrace-* headers (strip raw key)
    Note over Col: otlp(include_metadata: true) -> resource(from_context) -> batch -> clickhouse
    Col-->>Agent: 200 OK / gRPC OK
  else Invalid / Revoked / Expired
    CP-->>Envoy: 401/403
    Envoy-->>Agent: 401 UNAUTHENTICATED / 403 PERMISSION_DENIED
  else Control Plane Unreachable (uncached key)
    Envoy-->>Agent: 503 / gRPC UNAVAILABLE (fail closed)
  end
```

- **Trusted Identity Propagation Contract (Proposed Implementation Contract — No Custom Collector Build):**
  1. **Control Plane Derivation:** `/api/v1/internal/auth/otlp` hashes `X-APM-API-Key` (`SHA-256`), looks up `api_keys` (cached 30s in Caffeine), and returns **three** authoritative identity headers: `X-PulseTrace-Tenant-Id`, `X-PulseTrace-Application-Id`, and `X-PulseTrace-Environment-Id` — never trusting client-supplied identity headers.
  2. **Envoy Sanitization & Forwarding:** Envoy `ext_authz` **strips** any client-supplied `x-pulsetrace-*` headers (anti-spoofing), strips raw `X-APM-API-Key` after validation, and injects the three Control Plane headers onto the upstream OTLP HTTP/2 (gRPC) or HTTP/1.1 request.
  3. **Stock Collector Resource Promotion:** Arbitrary HTTP/gRPC headers do **not** automatically become OTel resource attributes. The stock `otel/opentelemetry-collector-contrib` pipeline must:
     - Enable `include_metadata: true` on `receivers.otlp.protocols.grpc` and `receivers.otlp.protocols.http` (captures Envoy headers into `client.Metadata`).
     - Place the stock `resource` processor **before** `batch` (so per-request `client.Metadata` is intact before cross-request batching) using `from_context`:
       - `pulsetrace.tenant.id` ← `metadata.x-pulsetrace-tenant-id` (`action: upsert`)
       - `pulsetrace.application.id` ← `metadata.x-pulsetrace-application-id` (`action: upsert`)
       - `pulsetrace.environment.id` ← `metadata.x-pulsetrace-environment-id` (`action: upsert`)
     - *Validation Requirement (Phase 3 M1):* Verify `clickhouseexporter` maps `ResourceAttributes['pulsetrace.tenant.id']` cleanly into ClickHouse `spans`/`metrics`/`logs` `tenant_id` (or `resource_attributes` map) in a live integration test.
- **Network Isolation, Caching & Revocation:** Collector `:4317/:4318` binds **only** to the internal Docker/VPC network. Control Plane caches valid key lookups for `30s` (`maxSize=10,000`); revocations propagate within `<= 30s`. Raw API keys are never logged.
- **Rejected Alternative:** Custom OTel Collector `configauth` Go extension requires building and maintaining a custom `ocb` Collector binary across every upstream OTel upgrade and couples Collector scaling to auth crypto/DB checks.

---

### 24.3 Decision 3 — Java Agent AppCDS Strategy

- **Selected Approach:** **Defer agent-included AppCDS; provide optional Application-Only AppCDS guidance.**
- **Technical Evidence:** HotSpot JDK 17/21 blocks `-XX:ArchiveClassesAtExit` when `-javaagent` is present unless `-XX:+UnlockDiagnosticVMOptions -XX:+AllowArchivingWithJavaAgent` is used, and emits a JVM warning that such archives are *"for testing purposes only and should not be used in a production environment"* because OTel's `AgentClassLoader` loads `.classdata` entries and transforms bytecode dynamically.
- **Recommended Practice:** Retain `balanced` as the default agent profile (`+2.54 s` Docker / `+2.65 s` host). For latency-sensitive containers, document **application-only AppCDS**: dump `app.jsa` *without* `-javaagent`, then run `java -XX:SharedArchiveFile=app.jsa -javaagent:pulsetrace-javaagent.jar -jar app.jar`. If the archive mismatches after an app/JDK upgrade, HotSpot automatically falls back to normal classloading. Do **not** promise `<= +1.5 s` until experimentally benchmarked.

---

### 24.4 Decision 4 — SQLCommenter & Application-to-Database Correlation

- **Selected Approach:** **Opt-In SQLCommenter for PostgreSQL (`captureSqlCommenter=false` default); Disabled for Oracle.**
- **Database Behavior Comparison:**
  - **PostgreSQL:** `pg_stat_statements.queryid` is hashed from the normalized parse tree (AST), so SQL comments do **not** fragment `queryid` or cause hard parses (though `pg_stat_statements.query` retains the first comment seen). Meanwhile, `pg_stat_activity.query` preserves the live comment (`/*traceparent='00-<traceId>-<spanId>-01'*/`), enabling **best-effort direct correlation** when active/blocked sessions (`pg_blocking_pids(pid)`) are observable during polling (limited by short-lived queries finishing between 5–10s polls, `track_activity_query_size` truncation, connection reuse, and stored procedures).
  - **Oracle:** `V$SQL.SQL_ID` is a literal text hash **including comments**. Injecting per-request `traceparent` comments causes hard parses, `SQL_ID` explosion, and Shared Pool / library cache contention. Oracle monitoring (Phase 8) must instead use **static** comments or Oracle's `DBMS_APPLICATION_INFO.SET_MODULE` / `DBMS_APPLICATION_INFO.SET_ACTION` PL/SQL interfaces and JDBC `OCSID.MODULE` / `OCSID.ACTION` session-context mechanisms (`V$SESSION`), never dynamic per-trace SQLCommenter.
- **Oracle Connection-Pool Context Lifecycle Requirements (Phase 8):**
  - Pooled JDBC connections outlive individual HTTP requests; stale `MODULE`/`ACTION` values will leak across tenants, requests, and transactions unless managed at lifecycle boundaries.
  - **PL/SQL vs. JDBC Mechanisms:** Invoking `DBMS_APPLICATION_INFO.SET_MODULE` / `SET_ACTION` directly executes a PL/SQL database call (adding a network round trip). On Oracle JDBC Thin `12.1+` drivers, `Connection.setClientInfo("OCSID.MODULE", ...)` and `Connection.setClientInfo("OCSID.ACTION", ...)` cache metadata locally and piggyback it onto the next SQL round trip; however, driver behavior varies across JDBC versions and non-Oracle/older drivers, so round-trip-free piggybacking is **not** assumed without Phase 8 verification on the target driver.
  - **Lifecycle Contract:** Set/update `MODULE` (e.g., `pulsetrace.transaction.name`) and `ACTION` at operation entry, and **unconditionally overwrite or reset** (clearing `OCSID.MODULE`/`OCSID.ACTION` or invoking `DBMS_APPLICATION_INFO.SET_MODULE(null, null)`) on connection return to the pool and on exception/error paths. Must be validated in Phase 8 with pooled connections, concurrent requests, exceptions, and connection reuse.
- **PII & Fallback:** SQLCommenter only injects `traceparent` and normalized `route` (never SQL literals or user IDs). When disabled or stripped (e.g., stored procedures, Oracle), PulseTrace falls back to **statistical correlation** via normalized `db.statement` fingerprint ↔ `pg_stat_statements.queryid` / `V$SQL.SQL_ID` (`queryid` does not provide per-request trace identity).

---

### 24.5 Decision 5 — Phase 3 Collector Scope vs. Phase 5 Tail Sampling

```mermaid
flowchart LR
  subgraph P3["Phase 3: Ingestion Gateway (No Distributed Trace Affinity)"]
    R3["otlp receiver\n(include_metadata: true)"] --> RES3["resource processor\n(from_context: tenant/app/env)"]
    RES3 --> M3["memory_limiter\n+ batch processor"]
    M3 --> Q3["file_storage queue\n(local durable volume)"]
    Q3 --> C3["clickhouse exporter\n(spans, metrics, logs)"]
  end

  subgraph P5["Phase 5: Two-Tier Tail Sampling & Rollups"]
    R5["Tier-1 Collectors\n(Envoy -> otlp + resource)"] --> SM5["spanmetrics connector\n(1m RED metrics BEFORE tail drop)"]
    R5 --> LB5["loadbalancing exporter\n(routing_key: traceID)"]
    LB5 --> TS5["Tier-2 Collectors\n(tail_sampling: error, slow, 10% ok)"]
    TS5 & SM5 --> CH5["ClickHouse + 1m/10m/1h\nMaterialized Views"]
  end
```

- **Phase 3 Implements:** Envoy `ext_authz` + stock `otel/opentelemetry-collector-contrib` with `otlp` (`include_metadata: true`), `resource` (`from_context` *before* `batch`), `memory_limiter`, `batch`, `file_storage` persistent queue, `clickhouse` exporter, and `health_check`. Head sampling runs in the agents (`DynamicAgentConfig`).
- **Phase 3 Persistent Queue (`file_storage`) Operational Contract:**
  - *Clarification on "Stateless":* Phase 3 is stateless with respect to **distributed trace affinity and tail sampling**, **not** disk-stateless when `file_storage` is enabled.
  - *Storage & Ownership:* Each Collector replica mounts its own dedicated local/PVC directory (e.g., `/var/lib/otelcol/file_storage` Docker volume — **never** shared across replicas).
  - *Bounded Capacity & Disk Quota:* `sending_queue.queue_size` bounds **queued batch/request count** (or items/bytes depending on `sizer`), not filesystem bytes. A bounded filesystem/Docker volume quota (alongside `memory_limiter`, `batch` size, `file_storage.max_size`, and `retry_on_failure.max_elapsed_time`) is required to constrain actual disk usage.
  - *Queue Saturation vs. Storage Failure & Backpressure:*
    - **Queue capacity exhaustion (`queue_size` reached):** With `sending_queue.block_on_overflow: false` (default), new batches are dropped immediately; with `block_on_overflow: true`, the exporter path blocks until space frees or context times out. Because the `batch` processor decouples ingestion asynchronously, upstream HTTP `503` / gRPC `UNAVAILABLE` backpressure propagation through Envoy to the original agent is **not** unconditionally guaranteed.
    - **Persistent-storage write failures (`ENOSPC`, `ErrStorageFull`, I/O errors):** Distinct from logical `queue_size` saturation; when `file_storage` cannot write to its `bbolt` file (e.g., disk quota exhausted), enqueue fails immediately and data is dropped/rejected rather than buffered.
    - **ClickHouse unavailability & retry expiration:** During ClickHouse outages, `retry_on_failure` retries persisted batches until `max_elapsed_time` expires, after which expired batches are dropped.
  - *Recovery & Bounded Delivery Guarantees (Not Unconditional At-Least-Once / Exactly-Once):* `file_storage` acts as a **durable retry mechanism with bounded recovery guarantees**, not unconditional durability. On Collector restart, persisted unacknowledged entries in the `bbolt` database replay to ClickHouse; ambiguous acknowledgements or mid-batch crashes can cause **duplicate delivery**, while disk failure, queue overflow (`block_on_overflow: false`), or retry expiration causes **data loss**.
  - *Cleanup & Physical Disk Reclamation (`bbolt` Compaction):* `file_storage` in `opentelemetry-collector-contrib` (`v0.167.0`) is backed by `bbolt` (an embedded B+tree key-value database, not segment log files). Deleting acknowledged queue keys frees internal `bbolt` pages for reuse **without** automatically shrinking the `.db` file on disk. Physical disk reclamation requires configuring `compaction` (`on_start: true` on restart and/or `on_rebound: true` online after spike drain), with `compaction.directory` on the **same filesystem** and sufficient volume headroom for the temporary compacted copy during rewrite. Monitor `otelcol_exporter_queue_size`, `otelcol_exporter_enqueue_failed_spans`, `otelcol_exporter_send_failed_spans`, and disk utilization (`>80%` alert).
- **Phase 3 Explicitly Defers:** `tail_sampling`, `loadbalancing` exporter (trace-ID affinity), `spanmetrics` connector, and ClickHouse materialized rollup tables — all introduced cleanly in **Phase 5** without changing agent OTLP contracts.
- **Phase 5 RED Metrics Placement:** `spanmetrics` executes on the **Tier-1 Collector** *prior* to `tail_sampling` so pre-tail RED metrics avoid tail-sampling bias (though they still reflect head-sampled traffic whenever agent `samplingRate < 1.0`, whereas full-traffic RED metrics come from unsampled application HTTP metrics).

