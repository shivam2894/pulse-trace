# PulseTrace APM — Architecture Evolution & Development-Mode Policy

**Status:** Authoritative Project-Wide Policy (Supersedes any fixed modular-monolith mandate)  
**Mode:** **DEVELOPMENT MODE** *(until explicitly declared production-ready)*

---

## 1. Research-Driven Evolving Architecture
- PulseTrace is **not** locked into a modular monolith, microservices, or a single language/runtime (Java/Spring Boot).
- At every phase boundary, we reassess component boundaries, deployment topology, storage engines, stream processing, query execution, agent fleet management, fault isolation, and scalability against leading APM platforms (Datadog, Dynatrace, New Relic, Elastic APM, AppDynamics, IBM Instana, Splunk Observability Cloud, Apache SkyWalking, SigNoz).
- Logical component boundaries remain cleanly separated from deployment choices: components may share a deployment initially, or be extracted into independently deployable services (in the most suitable language/runtime, e.g., Go/OTel Collector for high-throughput telemetry pipelines, Java/Spring for control plane, ClickHouse/PostgreSQL for storage) whenever workload, fault isolation, or operational maturity justifies it.

## 2. Mandatory Phase-Boundary Reassessment Triggers
Trigger an explicit architecture reassessment and update the authoritative ADRs when:
1. A new telemetry data type is introduced (metrics, traces, logs, profiles, RUM, synthetics, eBPF).
2. Ingestion throughput or stream processing complexity changes significantly.
3. A component requires independent scaling or fault isolation.
4. A mature open-source implementation offers a substantially better architectural approach.

## 3. Development Mode — Disposable Data Policy
- All PulseTrace development and test database data is **disposable** until production readiness is declared.
- Clean schema design and architectural correctness take priority over backward compatibility or preserving dev rows.
- Development migrations may be consolidated, dropped, or recreated cleanly—always verifying that a fresh empty database initializes reproducibly and all integration tests pass.
- **Safeguard:** Always verify the target database belongs strictly to PulseTrace dev/test before destructive schema resets; never target external or unrelated databases.

## 4. Single Source of Architectural Truth
- Maintain a single authoritative architecture & ADR set in `docs/` and `research/apm-platform-research/final-research-report.md`. Update them in place when architecture evolves rather than creating competing documents.
