# Enterprise APM Platform Research, Reverse Engineering & Architecture Blueprint

This directory contains the complete, evidence-backed research initiative comparing open-source and commercial Application Performance Monitoring (APM) platforms to design an independent enterprise APM platform.

## Directory Structure

- [final-research-report.md](file:///Users/shivam/Desktop/APM_Tool/research/apm-platform-research/final-research-report.md) — Consolidated master architecture & implementation blueprint report.
- `downloads/repos/` — Cloned official source repositories (preserved unmodified):
  - `skywalking` (`296bc70`), `skywalking-java` (`c59c858`), `skywalking-ui` (`d9348f4`)
  - `signoz` (`da63c2c`)
  - `elastic-apm-server` (`442be2a`), `elastic-apm-agent-java` (`6cb7207`), `elastic-kibana` (`e6770061`, sparse checkout of `x-pack/solutions/observability/plugins/apm`)
- `downloads/agents/` — Official binary agent distributions inspected via REA:
  - `skywalking-agent/skywalking-agent.jar` (v9.8.0, SHA-256: `b3773aee2eeb9bcffaf6cac8183a111c71c2092207151b7e5f9e5f18bfe4593a`)
  - `elastic-apm-agent-1.57.2.jar` (v1.57.2, SHA-256: `3ecdfc2879ae0938ea601f6e503d4caa7127f985920b558a967269c6b7e15213`)
  - `opentelemetry-javaagent-v2.34.0.jar` (v2.34.0, SHA-256: `da44154cea128257779c8a782b9651fd7c0c6aa177cd3810f9a867ac8509555d`)
- `installations/` — Isolated Docker Compose setups, sample Spring Boot 3.2.5 workload app (`sample-java-app/`), and workload generator (`generate_workload.py`).
- `screenshots/` — Desktop-viewport (`1440x900`) UI captures from live deployments.
- `architecture-diagrams/` — Mermaid `.mmd` diagrams for SkyWalking, SigNoz, Elastic APM, Java instrumentation sequence, and our proposed APM platform.
