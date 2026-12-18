# PulseTrace APM

Enterprise-grade Application Performance Monitoring (APM) platform built on **Java 21**, **Spring Boot 3**, **OpenTelemetry (OTLP)**, **ClickHouse**, **PostgreSQL**, and **React**.

## Repository Structure

- `backend/` — Modular monolith backend (`apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`, `apm-server`)
- `contracts/` — OpenAPI v1 (`contracts/openapi/control-plane-v1.yaml`) and OTLP ingestion contracts (`contracts/otlp/otlp-ingestion-contract.yaml`)
- `infra/` — Local development Docker Compose (`postgres:16-alpine`, `clickhouse-server:25.12.5`) and ClickHouse migrations
- `agent/` — Java APM Agent (OpenTelemetry Java Instrumentation extensions + Byte Buddy, Phase 2+)
- `frontend/` — Enterprise APM Console (React 18 + TypeScript + Vite, Phase 1+)
- `docs/` — Roadmap, [Architecture Evolution & Development-Mode Policy](docs/architecture-evolution-policy.md), Phase reports ([phase-0-report.md](docs/roadmap/phase-0/phase-0-report.md), [phase-1-report.md](docs/roadmap/phase-1/phase-1-report.md)), and Unified Feature Inventory ([unified-feature-inventory.md](docs/roadmap/unified-feature-inventory.md))
- `research/` — Architecture research blueprint ([final-research-report.md](research/apm-platform-research/final-research-report.md)), Mermaid diagrams, and benchmark notes

## Quick Start (Phase 0 Foundation)

```bash
cp infra/.env.example infra/.env
cd infra && docker compose up -d
cd ../backend && mvn test
```
