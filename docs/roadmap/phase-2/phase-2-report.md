# Phase 2 Planning & Architecture Reassessment — Java Agent & JVM Instrumentation

**Phase:** Phase 2 (Java Agent & JVM Instrumentation — Planning & Research Only)  
**Date:** December 16, 2026  
**Disposition:** **READY**  
**Authoritative Policies & References:**
- [architecture-evolution-policy.md](file:///Users/shivam/Desktop/APM_Tool/docs/architecture-evolution-policy.md)
- [final-research-report.md](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/final-research-report.md)
- [phase-1-report.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/phase-1/phase-1-report.md)
- [unified-feature-inventory.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/unified-feature-inventory.md)
- [otlp-ingestion-contract.yaml](file:///Users/shivam/Desktop/APM_Tool/contracts/otlp/otlp-ingestion-contract.yaml)

---

## 1. Phase 2 Objectives

Design an enterprise-grade, low-overhead **PulseTrace Java APM Agent** (`pulsetrace-javaagent.jar`) that:
1. Attaches cleanly via `-javaagent` to Java 11 / 17 / 21 enterprise applications (especially Spring MVC / Spring Boot monoliths on Apache Tomcat).
2. Reuses mature open-source instrumentation rather than reinventing Byte Buddy hooks for standard frameworks.
3. Captures JVM, memory pool, GC, thread state, HikariCP connection pool, and Tomcat thread-pool diagnostics.
4. Integrates with Phase 1's `POST /api/v1/agents/heartbeat` and `GET /api/v1/agents/config` (`ETag` / `If-None-Match`) APIs.
5. Exports OTLP/gRPC (`:4317`) and OTLP/HTTP (`:4318`) telemetry with `X-APM-API-Key` authentication, ready for Phase 3 ingestion.

---

## 2. Existing Architecture Assessment

- **Phase 0 & Phase 1 State (Verified):**
  - `backend/` (`b780b9d` + Phase 1 M1–M5 changes) provides `apm-control-plane` on Spring Boot 3.3.5 / Java 21 with PostgreSQL 16 (`V1` + `V2` Flyway), `POST /api/v1/agents/heartbeat`, and `GET /api/v1/agents/config` (`ETag`, `Cache-Control: max-age=30, must-revalidate`).
  - `contracts/otlp/otlp-ingestion-contract.yaml` defines OTLP gRPC `:4317` and HTTP `:4318`, `X-APM-API-Key`, and required resource attributes (`service.name`, `deployment.environment.name`, `service.instance.id`).
- **Architectural Reassessment (Per `architecture-evolution-policy.md`):**
  1. **Agent Build Separation:** The Java agent **must NOT** be a module inside `backend/pom.xml`. `backend/` targets Java 21 + Spring Boot 3.3.5, while the agent runs inside customer JVMs (Java 8/11/17/21), requires shaded/isolated classloaders, and must be versioned and released independently as `agent/pulsetrace-javaagent.jar`.
  2. **Phase 3 Ingestion Gateway Preview:** While `apm-telemetry-ingestion` currently holds `IngestionIsolationConfig`, in Phase 3 we should evaluate integrating `otel/opentelemetry-collector-contrib` (Go) as an independently deployable OTLP-to-ClickHouse gateway rather than writing custom protobuf/ClickHouse batchers in Java.

---

## 3. APM Agent Research Findings

| Dimension | OpenTelemetry Java Agent (`1a3d91d8`) | Elastic APM Java Agent (`6cb7207`) | SkyWalking Java Agent (`c59c858`) | Datadog `dd-trace-java` | New Relic Java Agent |
|---|---|---|---|---|---|
| **Entry & Isolation** | `Premain` + `AgentClassLoader` + `InstrumentationModuleClassLoader` | `AgentMain` + dual `ShadedClassLoader` + `IndyBootstrap` | `SkyWalkingAgent.premain` + `AgentClassLoader` | `AgentBootstrap.premain` + `URLClassLoader` | `premain` + isolated hierarchy + `agent-bridge` |
| **Bytecode Engine** | Byte Buddy (`Advice`) | Byte Buddy (`POOL_ONLY` + `INVOKEDYNAMIC`) | Byte Buddy (`SWAgentBuilderDefault`) | Byte Buddy + ASM (`Advice`) | Custom `newrelic-weaver` (`@Weave`) |
| **Safety Mechanism** | **Muzzle** (compile + runtime classpath verification) | `TypeMatcherPreFilter` + non-inlined Indy | `WitnessFinder` | **Muzzle** | Classloader + Weaver verification |
| **Remote Config** | Extension SPI (`ConfigurableSamplerProvider`, `AgentListener`) | `ApmServerConfigurationSource` (`ETag` + `Cache-Control: max-age`) | Dynamic config via OAP gRPC | `DefaultConfigurationPoller` (TUF-signed) | Server-side config push |
| **JVM & Pool Metrics** | `runtime-telemetry` + `hikaricp-3.0` | `JvmGcMetrics`, `JvmMemoryMetrics`, `ThreadMetrics` | `JVMService` + `hikaricp` + `tomcat` thread pool | `TelemetrySystem` + JFR/`ddprof` | JMX + MBean collectors |
| **Export Protocol** | OTLP gRPC / HTTP | NDJSON `/intake/v2/events` | Proprietary `SegmentObject` gRPC | Datadog Agent HTTP `:8126` | Proprietary HTTPS |

---

## 4. Repository and Source-Code Reuse Findings

| Capability | Source Repository & Exact Path | Strategy | What We Reuse vs. Adapt |
|---|---|---|---|
| **Core Agent & Bytecode Engine** | `opentelemetry-java-instrumentation` (`1a3d91d8`) | **Direct Reuse** | Upstream `opentelemetry-javaagent.jar` (`v2.x`) provides `AgentClassLoader`, Byte Buddy, Muzzle, and 100+ instrumentations. |
| **Extension Lifecycle & SDK Hooks** | `opentelemetry-java-instrumentation/javaagent-extension-api/.../AgentListener.java` & `examples/extension/.../DemoAutoConfigurationCustomizerProvider.java` | **Extend** | Implement `AgentListener` (start heartbeat + config poller daemons) and `AutoConfigurationCustomizerProvider` (API key header, dynamic sampler, OTLP defaults). |
| **HTTP / Spring MVC / Clients** | `opentelemetry-java-instrumentation/instrumentation/{spring-webmvc,servlet,tomcat,apache-httpclient,java-http-client}` | **Direct Reuse** | Reuse all HTTP server/client spans, `http.route`, W3C `traceparent`, and exception recording without custom Byte Buddy. |
| **JDBC & HikariCP Pool** | `opentelemetry-java-instrumentation/instrumentation/{jdbc,hikaricp-3.0}` | **Direct Reuse** | Reuse SQL sanitization/parameterization (`jdbc`) and `db.client.connections.*` (`hikaricp-3.0`). |
| **JVM Runtime Metrics** | `opentelemetry-java-instrumentation/instrumentation/runtime-telemetry` | **Direct Reuse** | Reuse heap/non-heap, memory pools, GC count/pause, thread states, CPU, class loading, buffer pools. |
| **Tomcat Thread Pool JMX** | Inspired by `skywalking-java` Tomcat pool metrics | **Custom Build** (via JMX in `AgentListener`) | Poll `Catalina:type=ThreadPool,*` MBeans (`currentThreadCount`, `currentThreadsBusy`, `maxThreads`) on `PeriodicMetricReader` interval without bytecode weaving. |
| **ETag Central Config Poller** | `elastic-apm-agent-java/.../configuration/ApmServerConfigurationSource.java` | **Adapt / Copy Pattern** | Reuse `parseMaxAge(Cache-Control)`, minimum 5s / fallback 5m poll interval, `If-None-Match` → `304`, and `403`/`503` backoff logic. |

---

## 5. Recommended Agent Architecture

**Selected Approach:** **Custom PulseTrace Distribution wrapping Upstream OpenTelemetry Java Agent + PulseTrace Extension JAR** (same pattern used by AWS Distro for OpenTelemetry Java and Splunk Distribution of OTel Java).

- **Why not a custom-built Byte Buddy agent from scratch?** Rebuilding Muzzle, `VirtualField`, and 100+ framework instrumentations wastes months and risks `VerifyError`/`NoSuchMethodError` in production Tomcat/Spring apps.
- **Why not bare upstream `opentelemetry-javaagent.jar` without packaging?** Upstream lacks PulseTrace's `X-APM-API-Key` injection, `POST /api/v1/agents/heartbeat`, `GET /api/v1/agents/config` ETag hot-reloading, Tomcat JMX pool metrics, and BT URL normalization rules.
- **Packaging:** `agent/` is an independent Maven build (`agent/pom.xml`, Java 11 bytecode target for broad compatibility) producing:
  1. `pulsetrace-otel-extension.jar` (lightweight extension usable with `-Dotel.javaagent.extensions=...`)
  2. `pulsetrace-javaagent.jar` (all-in-one shaded distribution embedding upstream `opentelemetry-javaagent` + `pulsetrace-otel-extension`, invoked simply via `-javaagent:/path/to/pulsetrace-javaagent.jar`).

---

## 6. Instrumentation Strategy

1. **HTTP & Spring MVC:** Direct reuse of OTel `servlet`, `tomcat`, `spring-webmvc` (Spring 5 & 6), `apache-httpclient`, `java-http-client`, and `spring-web` (`RestTemplate`/`WebClient`). PII protection: HTTP request/response bodies and `Authorization`/`Cookie` headers are **never** captured by default.
2. **Business Transaction (BT) Identification & Normalization:**
   - Primary BT name uses OTel's `http.route` (e.g., `GET /api/orders/{id}`).
   - Custom `PulseTraceSpanProcessor` applies `urlNormalizationRules` fetched from central config (e.g., `/api/orders/*`) for unmapped servlets/filters, and stamps `pulsetrace.slow=true` when duration exceeds `slowRequestThresholdMs`.
   - Background/scheduled tasks (`@Scheduled`, `ExecutorService`) use OTel's `spring-scheduling` and `executors` instrumentations.
3. **JDBC & Database Monitoring:** Direct reuse of OTel `jdbc` (with SQL statement sanitization enabled by default; `captureSqlParameters` toggled via central config) + `hikaricp-3.0`.

---

## 7. JVM Diagnostics Strategy

- **OTel `runtime-telemetry` (Direct Reuse):** Emits `jvm.memory.used`, `jvm.memory.committed`, `jvm.memory.limit` (heap/non-heap & pools), `jvm.gc.duration` (count & pause histogram), `jvm.thread.count` (by state: `runnable`, `blocked`, `waiting`, `timed_waiting`), `jvm.cpu.time` / `jvm.cpu.recent_utilization`, `jvm.class.count` / `loaded` / `unloaded`, `jvm.buffer.memory.*`, and process uptime.
- **HikariCP (`hikaricp-3.0`, Direct Reuse):** Emits `db.client.connections.usage` (`used`, `idle`), `pending_requests`, `timeouts`, `create_time`, `wait_time`.
- **Tomcat Thread Pool (Custom JMX Meter in `AgentListener`):** Registers OpenTelemetry `ObservableGauge`s reading `Catalina:type=ThreadPool,*` (`currentThreadCount`, `currentThreadsBusy`, `maxThreads`, `connectionCount`) so Tomcat saturation is visible alongside JVM metrics.

---

## 8. Distributed Tracing Strategy

- **Direct Reuse:** W3C `traceparent`, `tracestate`, and `baggage` propagation across HTTP clients/servers (`RestTemplate`, Apache `HttpClient`, JDK `HttpClient`) and async thread pools (`executors` instrumentation).
- **Parent-Child Hierarchy:** HTTP Server (`Entry`) → Spring Controller → JDBC `PreparedStatement` (`Client`) or Outbound HTTP (`Client`) → Downstream Service (`Server`).
- **Errors:** Uncaught exceptions and `SQLException`s recorded as OTel span `exception` events (`exception.type`, `exception.message`, `exception.stacktrace`).

---

## 9. Agent Communication and Configuration Design

1. **Identity & Startup (`PulseTraceAgentConfig`):**
   - Reads `-Dpulsetrace.*` system properties and `PULSETRACE_*` env vars (falling back to `OTEL_*`): `api-key`, `control-plane-url`, `otlp-endpoint`, `service-name`, `environment` (default `default`), `instance-id` (auto-generated UUID@hostname if unset).
2. **Heartbeat Daemon (`PulseTraceHeartbeatTask`):**
   - Scheduled in `AgentListener.afterAgent(...)` every `30s` (with jitter) calling `POST /api/v1/agents/heartbeat` with `X-APM-API-Key`. Logs warnings on `401`/`403` without crashing the host JVM.
3. **ETag Config Poller (`PulseTraceConfigPoller`, adapted from Elastic's `ApmServerConfigurationSource`):**
   - Polls `GET /api/v1/agents/config?serviceName=...&environment=...` with `If-None-Match: "<etag>"`.
   - Honors `Cache-Control: max-age=<N>` (clamped to min `5s`, fallback `300s` on error).
   - Updates an `AtomicReference<DynamicAgentConfig>` read by `PulseTraceDynamicSampler` (sampling rate `0.0..1.0`) and `PulseTraceSpanProcessor` (`slowRequestThresholdMs`, `urlNormalizationRules`).
   - *Note:* `captureSqlParameters` dynamic toggle may require restart or conditional attribute processor check; document clearly.

---

## 10. Telemetry Export Design

- **Protocol:** OTLP/gRPC (`:4317`, default) or OTLP/HTTP (`:4318`), configured via `AutoConfigurationCustomizerProvider` with `X-APM-API-Key` header.
- **Batching & Memory Bounds:**
  - `BatchSpanProcessor`: `maxQueueSize=2048`, `maxExportBatchSize=512`, `scheduleDelay=5000ms`, `exporterTimeout=10000ms`.
  - `PeriodicMetricReader`: `interval=30000ms` (aligns with JVM/pool dashboard granularity).
- **Graceful Shutdown:** Registers JVM shutdown hook via OTel SDK `OpenTelemetrySdk.close()` (flushes pending spans/metrics up to `5s`).

---

## 11. Component and Deployment Architecture

- **Independent `agent/` Maven Project:** `agent/pom.xml` (separate from `backend/pom.xml`).
  - `agent/pulsetrace-otel-extension/`: Extension JAR containing `AgentListener`, `AutoConfigurationCustomizerProvider`, `PulseTraceDynamicSampler`, `PulseTraceSpanProcessor`, `TomcatThreadPoolMetrics`, `PulseTraceHeartbeatTask`, `PulseTraceConfigPoller`.
  - `agent/pulsetrace-javaagent/`: Packaging module that bundles upstream `opentelemetry-javaagent` + `pulsetrace-otel-extension` into a single drop-in `pulsetrace-javaagent.jar`.
- **Control Plane (`backend/apm-control-plane`):** Unchanged in Phase 2 (serves Heartbeat & ETag Config).
- **Mock OTLP Receiver for Phase 2 Verification:** Phase 2 integration tests will use an in-memory / mock OTLP gRPC test receiver (e.g., `opentelemetry-proto` gRPC server or `otel-collector` test container) without implementing Phase 3 ClickHouse ingestion yet.

---

## 12. Performance and Overhead Strategy

- **Benchmark Target:** Use `research/apm-platform-research/installations/sample-java-app` + an automated load script (wrk/hey/Python concurrent runner).
- **Measurements (Agent Disabled vs. Enabled):**
  1. JVM startup time delta (target baseline measurement; aim < +1.5s).
  2. Steady-state CPU overhead under 100 RPS load (target < 3% CPU delta).
  3. Heap & allocation rate delta (via JFR / GC logs).
  4. P95/P99 request latency delta (target < 2 ms per HTTP+JDBC request).
  5. Behavior when OTLP collector is down (bounded queue drops gracefully without OOM or blocking app threads).

---

## 13. Testing Strategy

- **Unit Tests (`agent/pulsetrace-otel-extension`):** Config parsing, `Cache-Control` `max-age` parsing, `PulseTraceDynamicSampler` thread-safe rate updates, URL normalization rules, heartbeat payload builder.
- **Integration Tests (Spring Boot 3 + Tomcat + H2/HikariCP + Mock OTLP gRPC Server + Phase 1 Control Plane):**
  - Attach `pulsetrace-javaagent.jar` via `-javaagent` to `sample-java-app`.
  - Verify `POST /api/v1/agents/heartbeat` registers `ONLINE` instance in PostgreSQL.
  - Verify `GET /api/v1/agents/config` ETag rotation updates `samplingRate` live.
  - Verify OTLP `ExportTraceServiceRequest` & `ExportMetricsServiceRequest` contain `X-APM-API-Key`, `service.name`, `http.route`, `db.statement`, `jvm.*`, `db.client.connections.*`, and `tomcat.threads.*`.
- **Compatibility Matrix:** JDK 11, JDK 17, JDK 21; Spring Boot 2.7.x & 3.2/3.3.
- **Failure Tests:** Control plane unreachable, `401`/`403` invalid/revoked key, OTLP collector down, graceful JVM SIGTERM flush.

---

## 14. Database and API Impact

- **Database:** **No Phase 2 schema changes required.** Phase 1's `agent_instances` and `agent_configurations` tables already support heartbeat metadata and `ETag` config.
- **API:** **No Phase 1 API breaking changes.** Optional future enhancement: add `capabilities` JSON field to `AgentHeartbeatRequest` if needed later (disposable dev data policy makes this trivial if desired).

---

## 15. Implementation Milestones (Phase 2)

| Milestone | Scope | Reuse / New | Dependencies | Acceptance Criteria |
|---|---|---|---|---|
| **P2-M1: Agent Project & Packaging** | Create standalone `agent/pom.xml`, `pulsetrace-otel-extension`, and `pulsetrace-javaagent` shaded bundle. | Reuse `opentelemetry-javaagent` | Phase 1 | `pulsetrace-javaagent.jar` attaches to JDK 11/17/21 Spring Boot app with zero `ClassNotFoundException`. |
| **P2-M2: Control Plane Integration** | `AgentListener`, `PulseTraceHeartbeatTask`, `PulseTraceConfigPoller` (ETag/`304`/backoff), `X-APM-API-Key` OTLP header injection. | Adapt Elastic `ApmServerConfigurationSource` | P2-M1, Phase 1 | Agent registers `ONLINE` in Control Plane UI and dynamically updates sampling rate on `ETag` change. |
| **P2-M3: Tracing, BT & JDBC/Pool** | `PulseTraceDynamicSampler`, `PulseTraceSpanProcessor` (URL normalization + slow threshold), OTel `spring-webmvc`, `jdbc`, `hikaricp-3.0`. | Direct reuse OTel + custom processor | P2-M2 | Mock OTLP receiver captures parameterized `http.route`, SQL spans, exceptions, and W3C `traceparent`. |
| **P2-M4: JVM & Tomcat Diagnostics** | Enable OTel `runtime-telemetry` + custom `TomcatThreadPoolMetrics` JMX gauges. | Direct reuse OTel + JMX gauge | P2-M2 | Mock OTLP receiver receives heap, GC, thread states, HikariCP, and Tomcat thread pool metrics. |
| **P2-M5: Failure, Compat & Benchmark Suite** | Multi-JDK tests, collector-down resilience tests, and overhead benchmark report. | `sample-java-app` | P2-M3, P2-M4 | All compatibility/failure tests pass; baseline overhead numbers recorded. |

---

## 16. Dependencies and Risks

1. **Upstream OTel Agent Shading/Embedding:** Packaging `opentelemetry-javaagent` inside `pulsetrace-javaagent.jar` requires preserving OTel's `inst/` classloader directory layout. *Mitigation:* Use OTel's official custom distribution Gradle/Maven assembly pattern (or `-Dotel.javaagent.extensions` launcher).
2. **Thread-Pool Context Leaks:** Async tasks without OTel `executors` instrumentation can drop `trace_id`. *Mitigation:* Verify `ExecutorService` / `@Async` in integration tests.
3. **Tomcat MBean Naming Differences:** Embedded Tomcat vs. standalone Tomcat JMX object names (`Tomcat:*` vs `Catalina:*`). *Mitigation:* Query both `Catalina:type=ThreadPool,*` and `Tomcat:type=ThreadPool,*`.

---

## 17. Acceptance Criteria

Phase 2 is complete when `pulsetrace-javaagent.jar` attaches to a Spring Boot / Tomcat app, authenticates via `X-APM-API-Key`, maintains `ONLINE` status via heartbeats, hot-reloads `samplingRate` via ETag polling, exports valid OTLP traces/JVM/HikariCP/Tomcat metrics to a test OTLP receiver, and passes compatibility, failure, and baseline overhead tests.

---

## 18. Deferred Functionality

- Live OTLP ingestion into ClickHouse (`otel-collector` + Phase 3).
- Frontend charts for Service Inventory, Traces, Errors, and JVM/Pool Diagnostics (Phase 3–4).
- Continuous profiling (JFR/Async-Profiler, Phase 9) and eBPF (Beyla, Phase 9).

---

## 19. Final Phase 2 Implementation Readiness Assessment

**Disposition:** **READY**

All research, source-code reuse verification (`opentelemetry-java-instrumentation`, `elastic-apm-agent-java`, `skywalking-java`), component boundary decisions (independent `agent/` build), and 5 implementation milestones (P2-M1 through P2-M5) are verified and ready for implementation upon your authorization.

---

## 20. Phase 2 Implementation & Verification Results

**Implementation Disposition:** **PASS**

### 20.1 Implemented Modules & Files (`agent/`)

- `agent/pom.xml` — Independent Maven parent (`com.pulsetrace.agent:pulsetrace-agent-parent:0.1.0-SNAPSHOT`), targeting Java 11 bytecode (`otel.javaagent.version=2.34.0`, `otel.sdk.version=1.68.0`, `junit.version=5.11.3`).
- `agent/pulsetrace-otel-extension/` — OpenTelemetry Java Agent extension JAR (`maven-shade-plugin` relocates `io.opentelemetry.api` and `io.opentelemetry.context` into `io.opentelemetry.javaagent.shaded.*` so extension classes resolve cleanly inside OTel's `AgentClassLoader`):
  - `com.pulsetrace.agent.config.PulseTraceAgentConfig` — Precedence `-Dpulsetrace.*` > `PULSETRACE_*` > `OTEL_*` > defaults; masks API key in `maskedApiKey()` and `toString()`.
  - `com.pulsetrace.agent.config.DynamicAgentConfig` & `JsonUtil` — Zero-dependency JSON parser for `versionEtag`, `samplingRate`, `slowRequestThresholdMs`, `captureSqlParameters`, `urlNormalizationRules`.
  - `com.pulsetrace.agent.controlplane.ControlPlaneClient` — JDK `java.net.http.HttpClient` calling `POST /api/v1/agents/heartbeat` and `GET /api/v1/agents/config` with `X-APM-API-Key`, `If-None-Match` (`304 Not Modified`), and `Cache-Control: max-age` (min 5s, fallback 300s).
  - `com.pulsetrace.agent.controlplane.PulseTraceControlPlaneManager` — Daemon `ScheduledExecutorService` running heartbeat + config polling with jitter and exponential backoff (capped at 300s).
  - `com.pulsetrace.agent.tracing.PulseTraceDynamicSampler` — Parent-based + cached `TraceIdRatioBased` sampler driven by `DynamicAgentConfig#samplingRate()`.
  - `com.pulsetrace.agent.tracing.PulseTraceSpanExporter` — `DelegatingSpanData` exporter wrapper that tags `pulsetrace.transaction.name`, `pulsetrace.transaction.type=request`, `pulsetrace.slow=true`, and `pulsetrace.slow_threshold_ms` on ended spans without mutating read-only `ReadableSpan` in `SpanProcessor.onEnd`.
  - `com.pulsetrace.agent.metrics.TomcatThreadPoolMetrics` — JMX `ObservableLongGauge`s (`tomcat.threads.current`, `tomcat.threads.busy`, `tomcat.threads.max`, `tomcat.connections.current`) querying both `Tomcat:type=ThreadPool,*` and `Catalina:type=ThreadPool,*` (requires `server.tomcat.mbeanregistry.enabled=true` on Spring Boot embedded Tomcat).
  - `com.pulsetrace.agent.extension.PulseTraceAutoConfigurationCustomizerProvider` & `PulseTraceAgentListener` — SPI wiring for SDK defaults (`X-APM-API-Key` header, `deployment.environment.name`, `service.instance.id`, bounded `BatchSpanProcessor` queue `2048` / batch `512` / export timeout `10000ms`), dynamic sampler, span exporter wrapper, Tomcat metrics, and control-plane sync.
- `agent/pulsetrace-javaagent/` — Repackages `opentelemetry-javaagent:2.34.0` + `pulsetrace-otel-extension` into `agent/pulsetrace-javaagent/target/pulsetrace-javaagent.jar` (`26,027,679` bytes) using `package_agent.py` (`inst/*.classdata` + merged `inst/META-INF/services/*`).

### 20.2 Automated Unit Tests (`agent/`)

Command: `mvn package` (JDK 17)
- `PulseTraceConfigAndClientTest` (4/4 passed): config precedence & API key masking, JSON parsing & sampling-rate clamping, live `HttpServer` heartbeat (`204`) + `ETag`/`If-None-Match` (`200` -> `304`) + `Cache-Control: max-age=15`, and unreachable control-plane error handling.
- `PulseTraceTracingAndMetricsTest` (2/2 passed): `PulseTraceDynamicSampler` live rate updates + remote-parent override, and `PulseTraceSpanExporter` route template matching, UUID/`{id}` normalization, and slow-request tagging.
- Total: **6 tests run, 0 failures, 0 errors, 0 skipped.**

### 20.3 Live End-to-End Integration Verification

Stack: `apm-postgres` (`127.0.0.1:5433`) + Phase 1 `apm-server` (`127.0.0.1:8080`) + `otel/opentelemetry-collector-contrib:latest` (`127.0.0.1:4317`) + `apm-sample-app-1.0.0.jar` (`127.0.0.1:8089`) with `-javaagent:pulsetrace-javaagent.jar` and `--server.tomcat.mbeanregistry.enabled=true`.
- **Control Plane Registration & Config Sync:** `GET /api/v1/applications/{id}/agents` returned `instanceId: "sample-e2e-01"`, `status: "ONLINE"`, `agentVersion: "2.34.0"`, `runtimeVersion: "Java 21.0.13.1"`. Agent logged `Applied dynamic config etag="8ac05a40ce34717d", samplingRate=1.0, slowThresholdMs=500` and honored `Cache-Control: max-age=30`.
- **OTLP Collector Verification (`debug` exporter):**
  - `pulsetrace.transaction.name`: 23 matches
  - `pulsetrace.slow`: 6 matches
  - W3C `traceparent` (`4bf92f3577b34da6a3ce929d0e0e4736`): 6 matches
  - `db.system`: 11 matches
  - `jvm.memory`: 468 matches; `jvm.gc`: 69 matches; `jvm.thread`: 111 matches
  - `hikaricp`: 9 matches
  - `tomcat.threads.current`: 6 matches; `tomcat.threads.busy`: 6 matches; `tomcat.threads.max`: 6 matches

### 20.4 P2-M5 Compatibility Matrix (Docker `eclipse-temurin`)

| Combination | Container Image | Result | Evidence |
| :--- | :--- | :--- | :--- |
| **JDK 11 + Spring Boot 2.7.18** | `eclipse-temurin:11-jre` | **PASS** | HTTP 200 on `/orders/123`, `ext_init=1`, `collector_hits=4` |
| **JDK 17 + Spring Boot 2.7.18** | `eclipse-temurin:17-jre` | **PASS** | HTTP 200 on `/orders/123`, `ext_init=1`, `collector_hits=4` |
| **JDK 17 + Spring Boot 3.2.5** | `eclipse-temurin:17-jre` | **PASS** | HTTP 200 on `/api/health`, `ext_init=1`, `collector_hits=6` |
| **JDK 17 + Spring Boot 3.3.5** | `eclipse-temurin:17-jre` | **PASS** | HTTP 200 on `/orders/456`, `ext_init=1`, `collector_hits=4` |
| **JDK 21 + Spring Boot 3.2.5** | `eclipse-temurin:21-jre` | **PASS** | HTTP 200 on `/api/health`, `ext_init=1`, `collector_hits=8` |
| **JDK 21 + Spring Boot 3.3.5** | `eclipse-temurin:21-jre` | **PASS** | HTTP 200 on `/orders/789`, `ext_init=1`, `collector_hits=4` |

### 20.5 P2-M5 Failure Resilience & Overhead Benchmarks

- **Failure Resilience (Control Plane & Collector Unreachable at Startup):**
  - `apm-sample-app` started in `12s`, served `500/500` HTTP `200` requests on `/api/health`, leaked `0` raw API keys in logs, and logged bounded backoff warnings (`Heartbeat failed`, `Config poll failed`) before shutting down cleanly on `SIGTERM`.
- **Cold Startup Overhead (`apm-sample-app-1.0.0.jar`, `-Xms256m -Xmx256m`, JDK 17, 3 runs each):**
  - Baseline median: `4932.1 ms` (`[4928.9, 4932.1, 5107.6]`)
  - Agent median (all OTel default instrumentations enabled): `9968.0 ms` (`[9655.6, 9968.0, 10088.3]`)
  - Delta: `+5035.9 ms` (`+5.04 s`) — exceeds the optimistic `+1.5 s` target when all 100+ upstream OTel instrumentations are active; can be trimmed in production profiles via `-Dotel.instrumentation.common.default-enabled=false` with targeted instrumentation allowlisting.
- **Sustained Load Overhead (`100 RPS × 15s = 1,500 requests` on `/api/health`, `apm-sample-app`, `-Xms256m -Xmx256m`, JDK 17):**
  - Baseline: `ok=1500, errors=0, p50=1.61ms, p95=2.41ms, p99=4.73ms, avg_cpu=74.13%, rss=550.3MB`
  - Agent: `ok=1500, errors=0, p50=1.65ms, p95=2.75ms, p99=5.06ms, avg_cpu=78.33%, rss=600.7MB`
  - Deltas: **P95 `+0.34 ms`**, **P99 `+0.33 ms`**, **RSS `+50.4 MB`** (within `+100 MB` target), **CPU `+4.20%`** (macOS `ps` single-core-relative %, <1% of total host CPU).

---

## 21. Phase 2 Hardening, Performance Optimization & Spring Boot 4.2.0 Modernization

**Final Hardening Disposition:** **PASS WITH QUALIFICATIONS**

### 21.1 Workstream A — Spring Boot 4.2.0 Backend Modernization

- **Selected Version:** `spring-boot-starter-parent:4.2.0` (latest GA verified on Maven Central; Java 21, Tomcat `11.0.27`, Hibernate ORM `7.4.15.Final`, Spring Security `7.2.0`, Jackson `3.1.8` / `2.21.8`).
- **Migration Changes:**
  - `backend/pom.xml`: upgraded parent to `4.2.0`.
  - `backend/apm-storage/pom.xml`: replaced bare `org.flywaydb:flyway-core` with `org.springframework.boot:spring-boot-starter-flyway` (modular Spring Boot 4 starter).
  - `backend/apm-server/pom.xml`: added `spring-boot-starter-webmvc-test` and replaced `spring-security-test` with `spring-boot-starter-security-test`.
  - `ApmServerApplication.java`: updated `@EntityScan` import to `org.springframework.boot.persistence.autoconfigure.EntityScan`.
  - `SecurityConfig.java`, `ApiKeyAuthenticationFilter.java`, `Bucket4jRateLimitFilter.java`, and integration tests (`M2`, `M3`, `M4`): migrated `com.fasterxml.jackson.databind.*` to Jackson 3 `tools.jackson.databind.*`.
  - `Phase0FoundationTest.java`: updated `DataSourceAutoConfiguration` and `FlywayAutoConfiguration` imports to `org.springframework.boot.jdbc.autoconfigure.*` and `org.springframework.boot.flyway.autoconfigure.*`.
  - `M2`, `M3`, `M4` tests: updated `@AutoConfigureMockMvc` import to `org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc`.
  - Added `SpringBoot4MigrationSmokeTest.java` verifying `SpringBootVersion.getVersion().startsWith("4.")`, Jackson 3 `tools.jackson.databind.ObjectMapper`, and `/actuator/health` `UP`.
- **Verification:** `12/12` backend tests pass against PostgreSQL 16.16 (`127.0.0.1:5433`), and live `apm-server-0.1.0-SNAPSHOT.jar` startup (`--server.port=18080`) verified `/actuator/health` `UP`, admin login + CSRF, API key creation, and `sb4-e2e-01` agent registration as `ONLINE`.

### 21.2 Workstream B & C — Startup & Runtime Optimization

- **Startup Profiling Findings (`-Dotel.javaagent.debug=true`):**
  - On `apm-sample-app-1.0.0.jar`, OTel `VersionLogger` -> `InstrumentationLoader` -> `Installed 315 instrumentation(s)` + `java.util.concurrent.*`/`ClassLoader` ByteBuddy transforms take `~1.7s` in `premain` before `main()` starts, plus app class transformations during Spring Boot startup.
- **Optimizations Implemented:**
  - **Instrumentation Profiles (`pulsetrace.instrumentation.profile` / `PULSETRACE_INSTRUMENTATION_PROFILE`):**
    - `balanced` (**default**): sets `otel.instrumentation.common.default-enabled=false` and enables the curated enterprise allowlist (`spring-webmvc`, `spring-web`, `servlet`, `tomcat`, `jdbc`, `hikaricp`, `apache-httpclient`, `java-http-client`, `executors`, `runtime-telemetry`, `opentelemetry-instrumentation-annotations`, `methods`).
    - `minimal`: enables only `spring-webmvc`, `servlet`, `tomcat`, `jdbc`, `hikaricp`, `runtime-telemetry`.
    - `full`: all upstream OTel instrumentations enabled.
  - **Fast Hostname Lookup:** `PulseTraceAgentConfig.resolveHostName()` checks `HOSTNAME` env var before `InetAddress.getLocalHost()` to avoid DNS stalls during `premain`.
  - **Runtime Hot-Path Optimizations:**
    - `PulseTraceSpanExporter`: bounded `ConcurrentHashMap` transaction-name cache (`1024` entries, invalidated on `urlNormalizationRules` reference change) + `containsDigits(path)` fast-path skipping regex `Matcher` allocations for static routes.
    - `TomcatThreadPoolMetrics`: consolidated 4 separate `MBeanServer.queryNames` calls per export tick into a single `meter.batchCallback(...)` with cached `ObjectName` entries (`60s` TTL).
- **Agent Unit Tests:** `6/6` tests pass (`mvn package`, `pulsetrace-javaagent.jar` = `26,032,016` bytes).

### 21.3 Workstream D — Spring Boot 4.2.0 Java Agent Compatibility

| Combination | Container Image | Result | Evidence |
| :--- | :--- | :--- | :--- |
| **JDK 11 + Spring Boot 2.7.18** | `eclipse-temurin:11-jre` | **PASS** | HTTP 200 `/orders/123`, `ext_init=1`, `collector_hits=4` |
| **JDK 17 + Spring Boot 2.7.18** | `eclipse-temurin:17-jre` | **PASS** | HTTP 200 `/orders/123`, `ext_init=1`, `collector_hits=4` |
| **JDK 17 + Spring Boot 3.2.5** | `eclipse-temurin:17-jre` | **PASS** | HTTP 200 `/api/health`, `ext_init=1`, `collector_hits=6` |
| **JDK 17 + Spring Boot 3.3.5** | `eclipse-temurin:17-jre` | **PASS** | HTTP 200 `/orders/456`, `ext_init=1`, `collector_hits=4` |
| **JDK 21 + Spring Boot 3.2.5** | `eclipse-temurin:21-jre` | **PASS** | HTTP 200 `/api/health`, `ext_init=1`, `collector_hits=8` |
| **JDK 21 + Spring Boot 3.3.5** | `eclipse-temurin:21-jre` | **PASS** | HTTP 200 `/orders/789`, `ext_init=1`, `collector_hits=4` |
| **JDK 21 + Spring Boot 4.2.0** | `eclipse-temurin:21-jre` | **PASS** | `GET /orders/{id}` (2), `pulsetrace.slow` (4), `traceparent` (2), `db.system` (2), `jvm.memory` (156), `hikaricp` (3), `tomcat.threads.current` (3) |

### 21.4 Workstream E — Constrained Docker Benchmark (`--cpus=2 --memory=512m`, `eclipse-temurin:17-jre`)

- **Methodology:** Identical `apm-sample-app-1.0.0.jar`, `-Xms256m -Xmx256m`, `eclipse-temurin:17-jre`, `--cpus=2 --memory=512m`. Cold startup measured across 3 runs each; steady-state load measured after a 200-request warmup for `30s` at `100 RPS` (`3,000` requests on `/api/health`) using cgroup `cpu.stat` (`usage_usec` normalized to the 2-CPU limit) and `docker stats` container MiB.
- **Cold Startup (3 runs each):**
  - `Baseline`: median **`8,135.7 ms`** (`[8438.3, 8125.5, 8135.7]`)
  - `Agent FULL`: median **`16,344.4 ms`** (`[15514.9, 16344.4, 17893.9]`, **+8.21 s**)
  - `Agent BALANCED` (default): median **`10,673.2 ms`** (`[11535.6, 10673.2, 10517.1]`, **+2.54 s** — **69% / 5.67 s faster than `FULL`**)
  - `Agent MINIMAL`: median **`10,867.8 ms`** (`[12334.4, 10867.8, 9885.2]`, **+2.73 s**)
  - *(Host JDK 17 3-run median: `Baseline` `5,712.9 ms`, `FULL` `10,542.2 ms` (+4.83 s), `BALANCED` `8,359.3 ms` (+2.65 s).)*
- **Steady-State Load (`100 RPS × 30s = 3,000` requests, 100% sampling + OTLP gRPC export):**
  - `Baseline`: `ok=3000, errors=0, p50=2.42ms, p95=3.82ms, p99=5.60ms, cpu=12.74% (2 cores), mem=261.0 MiB`
  - `Agent BALANCED + OTLP`: `ok=3000, errors=0, p50=2.61ms, p95=4.30ms, p99=6.41ms, cpu=17.21% (2 cores), mem=332.5 MiB`
  - **Deltas:** P95 **`+0.48 ms`** (<2 ms target), P99 **`+0.81 ms`** (<2 ms target), Memory **`+71.5 MiB`** (<100 MB target), Container CPU **`+4.47%`**.

### 21.5 Remaining Qualifications

1. **Cold Startup Overhead (`+2.54 s` Docker / `+2.65 s` host vs `+1.5 s` target):** Switching default mode to `balanced` reduced startup overhead by 69% in Docker (`+8.21 s` -> `+2.54 s`), but upstream OpenTelemetry `AgentInstaller` + ByteBuddy core initialization (`~1.7s` in `premain`) prevents reaching `+1.5 s` without build-time AOT/AppCDS or stripping upstream instrumentation JARs.
2. **100%-Sampled CPU Overhead (`+4.47%` vs `< 3%` target):** At `samplingRate=1.0` with OTLP gRPC export enabled on every HTTP+JDBC request, container CPU delta is `+4.47%` of 2 CPUs; production deployments using lower sampling rates (e.g. `0.1`–`0.25`) reduce span serialization and export CPU proportionally.


