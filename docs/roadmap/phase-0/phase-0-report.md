# Phase 0 Report — Architecture & Technology Decisions

**Phase:** Phase 0 (Architecture & Technology Decisions)  
**Date:** December 16, 2026  
**Disposition:** **PASS**  
**Authoritative Blueprint:** [final-research-report.md](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/final-research-report.md)  
**Unified Feature & Reuse Register:** [unified-feature-inventory.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/unified-feature-inventory.md)

---

## 1. Phase 0 Scope and Objectives

Phase 0 translates the finalized APM research blueprint into an implementation-ready technical foundation without starting Phase 1+ feature development. Specifically, Phase 0 establishes:
1. Finalized Architecture Decision Records (ADRs) preserving all approved architectural refinements.
2. Initial PostgreSQL control-plane and ClickHouse telemetry schemas + migration strategy.
3. OTLP ingestion and Control Plane OpenAPI v1 contracts.
4. Java 21 / Spring Boot 3.3.5 modular monolith structure with logical separation between telemetry ingestion and control-plane workloads.
5. Minimal local Docker Compose infrastructure (PostgreSQL 16 + ClickHouse 25.12.5) and automated foundation tests.

**Out of Scope (Deferred to Phase 1+):** Full Java agent implementation, application auto-discovery, live trace ingestion/processing pipelines, frontend pages, alerting/anomaly detection, distributed sampling, Kafka, Kubernetes, and full enterprise RBAC/multi-tenancy.

---

## 2. Initial Repository and Architecture Assessment

- **Initial Workspace State:** `/Users/shivam/Desktop/APM_Tool` contained only `research/apm-platform-research/` (no `.git` repository, no `docs/`, no `backend/`, no `contracts/`, no `infra/`).
- **Existing Artifacts:** `final-research-report.md` (with 5 Mermaid diagrams in `architecture-diagrams/`, live screenshots, and downloaded reference repos/agents) served as the authoritative baseline.
- **Refinements Applied:**
  - ClickHouse's 5–10× compression ratio is treated strictly as an **unverified benchmark hypothesis** pending identical-workload validation.
  - Telemetry ingestion and control-plane modules are **logically separated** (dedicated thread pools, queue limits, and failure isolation) even within the initial modular monolith.
  - Java instrumentation starts with **OpenTelemetry Java Agent Extensions**, using custom Byte Buddy only for uncovered enterprise needs.
  - Four first-class UI sections are preserved in `frontend/README.md` for Phase 1+: **Application Service Inventory**, **Trace Investigation**, **Error Investigation**, and **JVM & Pool Diagnostics**.

---

## 3. Architecture Decision Records (ADRs)

| ID | Title | Decision | Alternatives Considered | Rationale & Trade-Offs | Status |
|---|---|---|---|---|---|
| **ADR-001** | **OTLP Standard Ingestion** | Adopt OTLP (`gRPC :4317`, `HTTP :4318`) as the sole wire contract for traces, metrics, and logs. | Proprietary binary/gRPC protocol (SkyWalking `sw8`) or NDJSON (`elastic-apm`). | Vendor-neutral, unlocks polyglot SDKs later, aligns with OTel Java Agent. Trade-off: larger protobuf envelope than custom binary formats. | **Accepted** |
| **ADR-002** | **OTel Java Extensions First** | Build the Java agent on OpenTelemetry Java Instrumentation extensions + Byte Buddy only where needed. | Building a custom Byte Buddy/ASM agent from scratch. | Reuses Muzzle safety checks, `VirtualField`, and 100+ library hooks; avoids years of framework edge cases. | **Accepted** |
| **ADR-003** | **Polyglot Storage Split** | Use **ClickHouse** for telemetry (`spans`, `metrics`, `logs`) and **PostgreSQL** for control-plane metadata. | Single Elasticsearch cluster or single PostgreSQL/TimescaleDB. | ClickHouse excels at high-cardinality OLAP; PostgreSQL provides ACID transactions for tenants, keys, and configs. *Note: 5–10× ClickHouse compression remains a benchmark hypothesis.* | **Accepted** |
| **ADR-004** | **Initial Modular Monolith with Logical Plane Separation *(Evolving)*** | Start with a Spring Boot 3.3.5 / Java 21 deployment with isolated thread pools and resource budgets between ingestion and control plane; reassess at each phase boundary per [architecture-evolution-policy.md](file:///Users/shivam/Desktop/APM_Tool/docs/architecture-evolution-policy.md). | Microservices from Day 1, or unisolated shared thread pools. | Eliminates early distributed-ops overhead while preserving clean extraction boundaries for independent services (in any suitable runtime) when justified. | **Evolving** |
| **ADR-005** | **Defer Kafka Until Justified** | Omit Kafka in Phase 0–4; introduce only when sustained ingestion > 50k spans/sec or multi-AZ durable buffering is required. | Mandatory Kafka in Phase 0. | Avoids ZooKeeper/KRaft operational burden before workload telemetry justifies it. | **Accepted** |
| **ADR-006** | **Control Plane API & Error Conventions** | Version REST APIs under `/api/v1`, enforce `X-APM-API-Key` SHA-256 hashing, and standardize errors via `ApiErrorResponse`. | Unversioned endpoints or ad-hoc error payloads. | Enables backward-compatible evolution and consistent frontend error handling. | **Accepted** |

---

## 4. Data Model and Schema Decisions

### Distinction of Data Planes
1. **PostgreSQL (`apm_control`, Flyway `V1__init_control_plane.sql`):**
   - `tenants`, `environments`, `applications`, `application_environments`, `api_keys` (`key_hash CHAR(64)` SHA-256), `agent_instances`, `agent_configurations` (`version_etag`, `config_json JSONB`).
   - Naming: `snake_case` tables/columns, `UUID` primary keys (`gen_random_uuid()`), `TIMESTAMPTZ` UTC timestamps.
2. **ClickHouse (`apm_telemetry`, `001_init_telemetry.sql`):**
   - `spans` (`MergeTree`, `PARTITION BY toYYYYMMDD(timestamp)`, `ORDER BY (tenant_id, service_name, environment, timestamp, trace_id)`, 7-day TTL).
   - `metrics` (`MergeTree`, `ORDER BY (tenant_id, service_name, environment, metric_name, timestamp)`, 30-day TTL).
   - `logs` (`MergeTree`, `ORDER BY (tenant_id, service_name, environment, timestamp)`, 7-day TTL).
   - Timestamps: `DateTime64(9, 'UTC')` matching OTLP nanosecond epochs.
   - Cardinality guardrails: `LowCardinality(String)` for `service_name`, `environment`, `span_name`, `http_method`, `http_route`, `db_system`; `Map(LowCardinality(String), String)` for `resource_attributes` and `span_attributes`.

---

## 5. OTLP Contracts

Defined in [otlp-ingestion-contract.yaml](file:///Users/shivam/Desktop/APM_Tool/contracts/otlp/otlp-ingestion-contract.yaml):
- **Endpoints:** gRPC `:4317` (`TraceService`, `MetricsService`, `LogsService` `Export`) and HTTP `:4318` (`POST /v1/traces`, `/v1/metrics`, `/v1/logs`, `application/x-protobuf` and `application/json`).
- **Authentication:** `X-APM-API-Key` (or `Authorization: Bearer`), validated via SHA-256 hash lookup to resolve `tenant_id`.
- **Required Resource Attributes:** `service.name`, `deployment.environment.name` (default `default`).
- **Context & Correlation:** W3C `traceparent`, `tracestate`, `baggage`; logs carry `trace_id` / `span_id`.
- **Limits & Errors:** Max 10,000 spans/batch, max 64 attributes/span, parameterized `http.route` and `db.statement`; gRPC (`UNAUTHENTICATED`, `INVALID_ARGUMENT`, `RESOURCE_EXHAUSTED`) and HTTP (`400`, `401`, `413`, `429`, `503`) mappings.

---

## 6. Control Plane API Contracts

Defined in [control-plane-v1.yaml](file:///Users/shivam/Desktop/APM_Tool/contracts/openapi/control-plane-v1.yaml) (OpenAPI 3.0.3):
- `POST /api/v1/applications` & `GET /api/v1/applications`
- `POST /api/v1/applications/{applicationId}/api-keys`
- `POST /api/v1/agents/heartbeat`
- `GET /api/v1/agents/config` (with `If-None-Match` / `ETag` `304 Not Modified` support)
- Standardized `ApiErrorResponse` schema (`timestamp`, `status`, `error`, `code`, `message`, `path`, `fieldErrors`).

---

## 7. Modular Monolith Structure

Created under `backend/` (Java 21, Spring Boot 3.3.5):
- `apm-shared`: Dependency-free shared constants (`OtlpContractConstants`) and `ApiErrorResponse`.
- `apm-storage`: Storage configuration (`ClickHouseProperties`), Flyway & PostgreSQL JDBC driver. Depends only on `apm-shared`.
- `apm-control-plane`: Control-plane Flyway migrations (`V1__init_control_plane.sql`). Depends on `apm-shared`, `apm-storage`.
- `apm-telemetry-ingestion`: Logical isolation boundary (`IngestionIsolationConfig` with dedicated bounded `telemetryIngestionExecutor` `apm-ingest-*`, `AbortPolicy` backpressure, and per-tenant span-rate configuration). Depends on `apm-shared`, `apm-storage`.
- `apm-server`: Runnable Spring Boot entrypoint (`ApmServerApplication`), `application.yml` (separate `server.tomcat.threads.max` vs `apm.ingestion` pools), and `Phase0FoundationTest`.
- Placeholder directories (no Phase 1+ code): `agent/README.md` (Phase 2+) and `frontend/README.md` (Phase 1+, preserving the 4 first-class UI sections).

---

## 8. Infrastructure and Migration Foundation

- **Docker Compose:** [infra/docker-compose.yml](file:///Users/shivam/Desktop/APM_Tool/infra/docker-compose.yml) + [infra/.env.example](file:///Users/shivam/Desktop/APM_Tool/infra/.env.example) running `postgres:16-alpine` and `clickhouse/clickhouse-server:25.12.5` with externalized credentials and health checks.
- **PostgreSQL Migrations:** Owned by Flyway inside `apm-control-plane` (`classpath:db/migration`), automatically applied on startup in Phase 1+.
- **ClickHouse Migrations:** Versioned SQL scripts in `infra/clickhouse/migrations/` tracked in `apm_telemetry.schema_migrations`.

---

## 9. Implementation Changes (Files Created / Modified)

- `contracts/openapi/control-plane-v1.yaml`
- `contracts/otlp/otlp-ingestion-contract.yaml`
- `infra/docker-compose.yml`, `infra/.env.example`, `infra/clickhouse/migrations/001_init_telemetry.sql`
- `backend/pom.xml`, `backend/apm-shared/...`, `backend/apm-storage/...`, `backend/apm-control-plane/...`, `backend/apm-telemetry-ingestion/...`, `backend/apm-server/...`
- `agent/README.md`, `frontend/README.md`
- `docs/roadmap/phase-0/phase-0-report.md` (this report)
- Updated Phase 0 status in `research/apm-platform-research/final-research-report.md`.

---

## 10. Commands Executed and Verification Results

1. **YAML Contract Validation (`ruby -ryaml`):**
   - `control-plane-v1.yaml`: Valid (`keys=openapi,info,servers,tags,paths,components`).
   - `otlp-ingestion-contract.yaml`: Valid (`keys=contract_version,protocol,specification_alignment,endpoints,authentication,required_resource_attributes,trace_context_and_correlation,validation_and_cardinality_limits,error_handling`).
2. **Docker Compose & Database Schema Verification:**
   - `docker compose config --quiet`: Passed.
   - `POSTGRES_PORT=5433 docker compose up -d`: Both `apm-postgres` and `apm-clickhouse` became `healthy` in 4 checks. *(Note: `5433` was used because host port `5432` was already bound by an existing local PostgreSQL instance.)*
   - Applied `V1__init_control_plane.sql`: `\dt` confirmed all 7 tables (`tenants`, `environments`, `applications`, `application_environments`, `api_keys`, `agent_instances`, `agent_configurations`).
   - Applied `001_init_telemetry.sql`: `SHOW TABLES FROM apm_telemetry` confirmed all 4 tables (`logs`, `metrics`, `schema_migrations`, `spans`).
   - Torn down cleanly with `docker compose down -v`.
3. **Maven Build & Automated Tests (`JAVA_HOME` JDK 21.0.13.1, `mvn test`):**
   - All 6 Maven modules compiled cleanly with `--release 21`.
   - `Phase0FoundationTest`: **Tests run: 3, Failures: 0, Errors: 0, Skipped: 0** (`BUILD SUCCESS`).

---

## 11. Outstanding Issues and Risks

1. **Host Port `5432` Conflict:** Local development environments with an existing PostgreSQL on `5432` must set `POSTGRES_PORT=5433` in `infra/.env` (supported via externalized env vars).
2. **ClickHouse Compression Benchmark:** The 5–10× compression ratio vs. Elasticsearch remains a hypothesis to be benchmarked in Phase 5 under realistic trace/metric loads.
3. **No Git Repository Initialized:** Workspace `/Users/shivam/Desktop/APM_Tool` is not yet a Git repository; initialize Git when ready to track commits.

---

## 12. Phase 0 Completion Checklist

- [x] Authoritative research report & refinements reviewed
- [x] ADRs finalized (ADR-001 through ADR-006)
- [x] PostgreSQL & ClickHouse schemas and migration foundation created & verified
- [x] OTLP & OpenAPI v1 contracts defined & validated
- [x] Java 21 / Spring Boot 3.3.5 modular monolith scaffolded with logical plane isolation
- [x] Minimal Docker Compose verified on clean containers
- [x] Automated foundation tests passing (`3/3`)
- [x] No Phase 1+ implementation started
- [x] Single Phase 0 report created at `docs/roadmap/phase-0/phase-0-report.md`

---

## 13. Final Disposition

**PASS** — Phase 0 is complete and verified. The architecture, contracts, schemas, module boundaries, and local infrastructure are ready for **Phase 1: Core APM Platform Foundation & Application Registration**.
