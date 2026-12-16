# Java APM Agent (Phase 2+ Scope)

Per Phase 0 Architecture Decisions (ADR-002):
- Built on **OpenTelemetry Java Instrumentation** and its extension SPI (`-Dotel.javaagent.extensions`), plus **Byte Buddy** only where custom enterprise instrumentation is required (e.g., Business Transaction URL normalization, central config polling, HikariCP/Tomcat pool metrics).
- Exports telemetry via **OTLP/gRPC (:4317)** or **OTLP/HTTP (:4318)** with `X-APM-API-Key`.
- Implementation begins in **Phase 2**.
