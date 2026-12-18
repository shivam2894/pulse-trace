# Optional Application-Only AppCDS Guidance (Java 21)

**Status:** Optional Performance Guidance (Not Required for PulseTrace Deployment)  
**Architecture Decision:** Agent-inclusive AppCDS remains deferred; HotSpot `-XX:+AllowArchivingWithJavaAgent` is **not** recommended for production.

---

## 1. What AppCDS Is and What It Improves

Application Class-Data Sharing (AppCDS) lets the HotSpot JVM pre-load and archive parsed class metadata (`.jsa` shared archive) from your application's JARs. On subsequent JVM launches, HotSpot memory-maps the archive instead of re-parsing and re-verifying every application and framework class, reducing cold-start latency and sharing read-only metadata pages across co-located JVM processes.

**When it is useful:**
- Containerized Spring Boot services with frequent cold starts or autoscaling.
- Workloads with a fixed, immutable application JAR / classpath per image build.

**How it relates to the PulseTrace Java Agent:**
- The PulseTrace Java agent (`pulsetrace-javaagent.jar`, default `balanced` instrumentation profile) is **not** included in the archive.
- AppCDS accelerates your **application and framework classes**; the PulseTrace agent continues to attach normally via `-javaagent` at runtime.

---

## 2. Generating an Application-Only Archive (No `-javaagent`)

Generate the `.jsa` archive during your Docker image build or CI packaging step using a short training run **without** `-javaagent`:

```bash
java -XX:ArchiveClassesAtExit=/app/app-cds.jsa \
  -Dspring.context.exit=onRefresh \
  -jar /app/my-service.jar
```

> **Important:**
> - **Do not** pass `-javaagent:/path/to/pulsetrace-javaagent.jar` during archive creation.
> - **Do not** use `-XX:+AllowArchivingWithJavaAgent` in production; HotSpot treats archives created with a Java agent as testing-only and incompatible with PulseTrace's `AgentClassLoader` `.classdata` isolation.

---

## 3. Launching with the Archive and PulseTrace Agent

At runtime, pass `-XX:SharedArchiveFile` alongside `-javaagent`:

```bash
java -XX:SharedArchiveFile=/app/app-cds.jsa \
  -javaagent:/app/pulsetrace-javaagent.jar \
  -Dotel.service.name=my-service \
  -Dotel.exporter.otlp.endpoint=http://envoy:4317 \
  -Dotel.exporter.otlp.headers=x-apm-api-key=pt_your_api_key \
  -jar /app/my-service.jar
```

*(By default, `-Xshare:auto` is active on Java 21, so if the archive ever becomes incompatible, the JVM logs a warning and falls back to normal class loading without crashing.)*

---

## 4. Validating Compatibility and Measuring Startup Improvement

1. **Verify CDS archive usage:**
   ```bash
   java -Xlog:cds=info -XX:SharedArchiveFile=/app/app-cds.jsa \
     -javaagent:/app/pulsetrace-javaagent.jar -jar /app/my-service.jar
   ```
   Confirm `Opened archive /app/app-cds.jsa` appears without `shared archive file cannot be used` errors. To fail fast in staging validation, test with `-Xshare:on`.
2. **Measure startup impact:**
   Compare cold-start median (e.g., Spring Boot `Started ... in X seconds` or `hyperfine`) between:
   - `-javaagent` only
   - `-XX:SharedArchiveFile=/app/app-cds.jsa` + `-javaagent`

---

## 5. Limitations

- **Exact Runtime & Classpath Match Required:** The `.jsa` archive must be regenerated whenever the JDK patch version, application JAR, or dependency classpath changes.
- **Agent Classes Excluded:** Because the archive is application-only, PulseTrace agent classes and dynamically transformed bytecode are still loaded/instrumented at runtime.
- **Training Run Side Effects:** Ensure `-Dspring.context.exit=onRefresh` (or an offline profile) does not require live production databases during Docker image build.
