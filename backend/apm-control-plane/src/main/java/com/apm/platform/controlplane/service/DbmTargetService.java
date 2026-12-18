package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.DbmControlDtos.*;
import com.apm.platform.controlplane.domain.DbTargetEntity;
import com.apm.platform.controlplane.repository.DbTargetRepository;
import com.apm.platform.shared.exception.ConflictException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import com.apm.platform.storage.clickhouse.ClickHouseDbmService;
import com.apm.platform.storage.clickhouse.DbmDtos.*;
import jakarta.annotation.PreDestroy;
import com.apm.platform.controlplane.security.TenantContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

@Service
public class DbmTargetService {

    private static final Logger log = LoggerFactory.getLogger(DbmTargetService.class);
    private static final int SCRAPE_TIMEOUT_SEC = 5;
    private static final int CIRCUIT_FAILURE_THRESHOLD = 3;
    private static final long CIRCUIT_OPEN_SEC = 30;

    private final DbTargetRepository targetRepo;
    private final NotificationSecretCrypto crypto;
    private final ClickHouseDbmService clickHouseDbm;
    private final AuditService auditService;
    private final MeterRegistry meterRegistry;
    private final ConcurrentHashMap<UUID, CircuitState> circuitStates = new ConcurrentHashMap<>();

    private final ExecutorService coreEngineExecutor = newEnginePool("apm-dbm-core");
    private final ExecutorService oracleExecutor = newEnginePool("apm-dbm-oracle");
    private final ExecutorService sqlServerExecutor = newEnginePool("apm-dbm-sqlserver");
    private final ExecutorService mongoExecutor = newEnginePool("apm-dbm-mongodb");

    private static ExecutorService newEnginePool(String prefix) {
        return new ThreadPoolExecutor(
                2, 2, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(64),
                r -> {
                    Thread t = new Thread(r, prefix + "-scraper");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    private static final class CircuitState {
        int consecutiveFailures;
        Instant openUntil;
    }

    @Autowired
    public DbmTargetService(
            DbTargetRepository targetRepo,
            NotificationSecretCrypto crypto,
            ClickHouseDbmService clickHouseDbm,
            AuditService auditService,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.targetRepo = targetRepo;
        this.crypto = crypto;
        this.clickHouseDbm = clickHouseDbm;
        this.auditService = auditService;
        this.meterRegistry = meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null;
    }

    public DbmTargetService(
            DbTargetRepository targetRepo,
            NotificationSecretCrypto crypto,
            ClickHouseDbmService clickHouseDbm,
            AuditService auditService) {
        this.targetRepo = targetRepo;
        this.crypto = crypto;
        this.clickHouseDbm = clickHouseDbm;
        this.auditService = auditService;
        this.meterRegistry = null;
    }

    @PreDestroy
    public void shutdown() {
        coreEngineExecutor.shutdownNow();
        oracleExecutor.shutdownNow();
        sqlServerExecutor.shutdownNow();
        mongoExecutor.shutdownNow();
    }

    public List<DbTargetResponse> list(UUID tenantId) {
        return targetRepo.findAllByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(DbmTargetService::toResponse)
                .toList();
    }

    public DbTargetEntity requireOwned(UUID tenantId, UUID id) {
        return targetRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("TARGET_NOT_FOUND", "Database target not found"));
    }

    @Transactional
    public DbTargetResponse create(UUID tenantId, CreateDbTargetRequest req) {
        if (targetRepo.existsByTenantIdAndDisplayName(tenantId, req.displayName().trim())) {
            throw new ConflictException("TARGET_EXISTS", "Database target already exists: " + req.displayName());
        }
        String engine = req.engine().trim().toUpperCase(Locale.ROOT);
        String host = req.host().trim();
        String dbName = req.databaseName() != null ? req.databaseName().trim() : "";
        String user = req.username() != null ? req.username().trim() : "";
        String encPass = (req.password() != null && !req.password().isEmpty())
                ? crypto.encrypt(req.password()) : "";

        DbTargetEntity entity = new DbTargetEntity();
        entity.setTenantId(tenantId);
        entity.setEngine(engine);
        entity.setDisplayName(req.displayName().trim());
        entity.setHost(host);
        entity.setPort(req.port());
        entity.setDatabaseName(dbName);
        entity.setUsername(user);
        entity.setPasswordEncrypted(encPass);
        entity.setTargetMasked(maskTarget(engine, user, host, req.port(), dbName));
        entity.setScrapeIntervalSec(req.scrapeIntervalSec() != null ? req.scrapeIntervalSec() : 15);
        entity.setEnabled(req.enabled() == null || req.enabled());
        entity.setTlsEnabled(Boolean.TRUE.equals(req.tlsEnabled()));
        entity.setProfilingOptIn(Boolean.TRUE.equals(req.profilingOptIn()));
        entity.setLastScrapeStatus("PENDING");
        DbTargetEntity saved = targetRepo.save(entity);
        auditService.record(tenantId, "DBM_TARGET_CREATED", "DBM_TARGET", saved.getId(), AuditService.currentActor(),
                Map.of("engine", saved.getEngine(), "displayName", saved.getDisplayName(),
                        "targetMasked", saved.getTargetMasked(), "enabled", saved.isEnabled()));
        return toResponse(saved);
    }

    @Transactional
    public DbTargetResponse update(UUID tenantId, UUID id, UpdateDbTargetRequest req) {
        DbTargetEntity entity = targetRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("TARGET_NOT_FOUND", "Database target not found"));
        boolean wasEnabled = entity.isEnabled();
        boolean passwordRotated = req.password() != null && !req.password().isEmpty();
        if (req.displayName() != null && !req.displayName().isBlank()) {
            entity.setDisplayName(req.displayName().trim());
        }
        if (req.host() != null && !req.host().isBlank()) {
            entity.setHost(req.host().trim());
        }
        if (req.port() != null) {
            entity.setPort(req.port());
        }
        if (req.databaseName() != null) {
            entity.setDatabaseName(req.databaseName().trim());
        }
        if (req.username() != null) {
            entity.setUsername(req.username().trim());
        }
        if (passwordRotated) {
            entity.setPasswordEncrypted(crypto.encrypt(req.password()));
        }
        if (req.scrapeIntervalSec() != null) {
            entity.setScrapeIntervalSec(req.scrapeIntervalSec());
        }
        if (req.enabled() != null) {
            entity.setEnabled(req.enabled());
        }
        if (req.tlsEnabled() != null) {
            entity.setTlsEnabled(req.tlsEnabled());
        }
        if (req.profilingOptIn() != null) {
            entity.setProfilingOptIn(req.profilingOptIn());
        }
        entity.setTargetMasked(maskTarget(
                entity.getEngine(), entity.getUsername(), entity.getHost(), entity.getPort(), entity.getDatabaseName()));
        entity.setUpdatedAt(Instant.now());
        DbTargetEntity saved = targetRepo.save(entity);
        auditService.record(tenantId, "DBM_TARGET_UPDATED", "DBM_TARGET", saved.getId(), AuditService.currentActor(),
                Map.of("engine", saved.getEngine(), "displayName", saved.getDisplayName(),
                        "targetMasked", saved.getTargetMasked(), "enabled", saved.isEnabled(),
                        "passwordRotated", passwordRotated));
        if (req.enabled() != null && wasEnabled != saved.isEnabled()) {
            auditService.record(tenantId, saved.isEnabled() ? "DBM_TARGET_ENABLED" : "DBM_TARGET_DISABLED",
                    "DBM_TARGET", saved.getId(), AuditService.currentActor(),
                    Map.of("displayName", saved.getDisplayName(), "enabled", saved.isEnabled()));
        }
        return toResponse(saved);
    }

    @Transactional
    public void delete(UUID tenantId, UUID id) {
        DbTargetEntity entity = targetRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("TARGET_NOT_FOUND", "Database target not found"));
        targetRepo.delete(entity);
        auditService.record(tenantId, "DBM_TARGET_DELETED", "DBM_TARGET", entity.getId(), AuditService.currentActor(),
                Map.of("engine", entity.getEngine(), "displayName", entity.getDisplayName(),
                        "targetMasked", entity.getTargetMasked()));
    }

    public DbConnectionTestResponse testConnection(UUID tenantId, UUID id) {
        DbTargetEntity entity = targetRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("TARGET_NOT_FOUND", "Database target not found"));
        long start = System.currentTimeMillis();
        try {
            String password = decryptPassword(entity);
            switch (entity.getEngine()) {
                case "POSTGRESQL" -> {
                    try (Connection c = openPostgres(entity, password);
                         Statement st = c.createStatement();
                         ResultSet rs = st.executeQuery("SELECT 1")) {
                        rs.next();
                    }
                }
                case "MYSQL", "MARIADB" -> {
                    try (Connection c = openMariaOrMysql(entity, password);
                         Statement st = c.createStatement();
                         ResultSet rs = st.executeQuery("SELECT 1")) {
                        rs.next();
                    }
                }
                case "REDIS" -> {
                    Map<String, String> info = fetchRedisInfo(entity, password, new ArrayList<>());
                    if (info.isEmpty()) throw new IllegalStateException("Empty Redis INFO response");
                }
                case "ORACLE", "SQLSERVER", "MONGODB" -> ExtendedDbmScrapers.testConnection(entity, password);
                default -> throw new IllegalArgumentException("Unsupported engine: " + entity.getEngine());
            }
            return new DbConnectionTestResponse(true, "Connected successfully", System.currentTimeMillis() - start);
        } catch (Exception ex) {
            return new DbConnectionTestResponse(false, sanitizeError(ex.getMessage()), System.currentTimeMillis() - start);
        }
    }

    public DbTargetResponse scrapeNow(UUID tenantId, UUID id) {
        DbTargetEntity entity = targetRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("TARGET_NOT_FOUND", "Database target not found"));
        scrapeSingleTarget(entity);
        return toResponse(targetRepo.findByIdAndTenantId(id, tenantId).orElse(entity));
    }

    @Scheduled(fixedDelay = 15000, initialDelay = 10000)
    @SchedulerLock(name = "dbm_scheduled_scrape_all", lockAtMostFor = "PT45S", lockAtLeastFor = "PT5S")
    public void scheduledScrapeAll() {
        List<DbTargetEntity> targets = targetRepo.findAllByEnabledTrue();
        if (targets.isEmpty()) return;
        Instant now = Instant.now();
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (DbTargetEntity target : targets) {
            if (target.getLastScrapeAt() != null
                    && now.getEpochSecond() - target.getLastScrapeAt().getEpochSecond() < target.getScrapeIntervalSec()) {
                continue;
            }
            if (isCircuitOpen(target.getId(), now)) {
                continue;
            }
            ExecutorService pool = executorForEngine(target.getEngine());
            try {
                futures.add(CompletableFuture.runAsync(
                        () -> TenantContext.runWithTenant(target.getTenantId(), () -> scrapeSingleTarget(target)),
                        pool)
                        .orTimeout(SCRAPE_TIMEOUT_SEC + 2L, TimeUnit.SECONDS)
                        .exceptionally(ex -> {
                            log.debug("DBM scrape future error for {}: {}", target.getDisplayName(), sanitizeError(ex.getMessage()));
                            return null;
                        }));
            } catch (RejectedExecutionException rex) {
                log.warn("DBM {} scraper queue saturated; skipping cycle for {}", target.getEngine(), target.getDisplayName());
            }
        }
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
    }

    ExecutorService executorForEngine(String engine) {
        if (engine == null) return coreEngineExecutor;
        return switch (engine.toUpperCase(Locale.ROOT)) {
            case "ORACLE" -> oracleExecutor;
            case "SQLSERVER" -> sqlServerExecutor;
            case "MONGODB" -> mongoExecutor;
            default -> coreEngineExecutor;
        };
    }

    private boolean isCircuitOpen(UUID targetId, Instant now) {
        CircuitState st = circuitStates.get(targetId);
        return st != null && st.openUntil != null && now.isBefore(st.openUntil);
    }

    public void scrapeSingleTarget(DbTargetEntity target) {
        Instant now = Instant.now();
        long startNs = System.nanoTime();
        List<DbmMetricSample> metrics = new ArrayList<>();
        List<DbmQuerySample> queries = new ArrayList<>();
        List<DbmSessionSample> sessions = new ArrayList<>();
        try {
            String password = decryptPassword(target);
            String permWarnings = null;
            switch (target.getEngine()) {
                case "POSTGRESQL" -> scrapePostgres(target, password, now, metrics, queries, sessions);
                case "MYSQL", "MARIADB" -> scrapeMySqlOrMariaDb(target, password, now, metrics, queries, sessions);
                case "REDIS" -> scrapeRedis(target, password, now, metrics, queries);
                case "ORACLE" -> permWarnings = ExtendedDbmScrapers.scrapeOracle(target, password, now, metrics, queries, sessions);
                case "SQLSERVER" -> permWarnings = ExtendedDbmScrapers.scrapeSqlServer(target, password, now, metrics, queries, sessions);
                case "MONGODB" -> permWarnings = ExtendedDbmScrapers.scrapeMongoDb(target, password, now, metrics, queries, sessions);
                default -> throw new IllegalArgumentException("Unsupported DB engine: " + target.getEngine());
            }
            clickHouseDbm.insertMetrics(metrics);
            clickHouseDbm.insertQueries(queries);
            clickHouseDbm.insertSessions(sessions);
            circuitStates.remove(target.getId());
            target.setLastScrapeAt(now);
            target.setLastScrapeStatus(permWarnings != null ? "PARTIAL" : "OK");
            target.setLastScrapeError(null);
            target.setPermissionWarnings(permWarnings);
            target.setUpdatedAt(now);
            targetRepo.save(target);
        } catch (Exception ex) {
            recordCircuitFailure(target.getId(), now);
            if (meterRegistry != null) {
                meterRegistry.counter("pulsetrace_dbm_scrape_errors_total", "engine", target.getEngine()).increment();
            }
            String safeErr = sanitizeError(ex.getMessage());
            log.warn("DBM scrape failed for target {} ({}): {}", target.getDisplayName(), target.getEngine(), safeErr);
            target.setLastScrapeAt(now);
            target.setLastScrapeStatus("ERROR");
            target.setLastScrapeError(safeErr);
            target.setUpdatedAt(now);
            targetRepo.save(target);
        } finally {
            if (meterRegistry != null) {
                Timer.builder("pulsetrace_dbm_scrape_duration_seconds")
                        .tag("engine", target.getEngine())
                        .register(meterRegistry)
                        .record(System.nanoTime() - startNs, TimeUnit.NANOSECONDS);
            }
        }
    }

    private void recordCircuitFailure(UUID targetId, Instant now) {
        circuitStates.compute(targetId, (id, st) -> {
            if (st == null) st = new CircuitState();
            st.consecutiveFailures++;
            if (st.consecutiveFailures >= CIRCUIT_FAILURE_THRESHOLD) {
                st.openUntil = now.plusSeconds(CIRCUIT_OPEN_SEC);
            }
            return st;
        });
    }

    private void scrapePostgres(
            DbTargetEntity t,
            String password,
            Instant now,
            List<DbmMetricSample> metrics,
            List<DbmQuerySample> queries,
            List<DbmSessionSample> sessions) throws SQLException {
        String tid = t.getTenantId().toString();
        String id = t.getId().toString();
        try (Connection conn = openPostgres(t, password)) {
            // 1. Database-level KPIs from pg_stat_database (pg_monitor safe)
            String dbSql = "SELECT COALESCE(sum(numbackends),0) AS active_conns, "
                    + "COALESCE(sum(xact_commit + xact_rollback),0) AS total_tx, "
                    + "COALESCE(sum(blks_hit),0) AS blks_hit, "
                    + "COALESCE(sum(blks_read),0) AS blks_read, "
                    + "COALESCE(sum(deadlocks),0) AS deadlocks "
                    + "FROM pg_stat_database WHERE datname NOT LIKE 'template%'";
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(dbSql)) {
                if (rs.next()) {
                    long hit = rs.getLong("blks_hit");
                    long read = rs.getLong("blks_read");
                    double hitRatio = (hit + read) > 0 ? (hit * 100.0) / (hit + read) : 100.0;
                    addMetric(metrics, tid, id, t, "db.connections.active", now, rs.getDouble("active_conns"));
                    addMetric(metrics, tid, id, t, "db.transactions.total", now, rs.getDouble("total_tx"));
                    addMetric(metrics, tid, id, t, "db.cache.hit_ratio_pct", now, hitRatio);
                    addMetric(metrics, tid, id, t, "db.deadlocks.total", now, rs.getDouble("deadlocks"));
                }
            }

            // 2. Active & blocked sessions + lock chains from pg_stat_activity
            String sessSql = "SELECT pid::text AS pid, COALESCE(usename,'') AS usename, COALESCE(state,'') AS state, "
                    + "COALESCE(wait_event,'') AS wait_event, "
                    + "COALESCE(array_to_string(pg_blocking_pids(pid), ','), '') AS blocking_pids, "
                    + "COALESCE(EXTRACT(EPOCH FROM (now() - query_start)) * 1000.0, 0) AS duration_ms, "
                    + "COALESCE(left(query, 500), '') AS query_text "
                    + "FROM pg_stat_activity "
                    + "WHERE pid <> pg_backend_pid() AND state IS NOT NULL "
                    + "ORDER BY duration_ms DESC LIMIT 50";
            long activeCount = 0;
            long blockedCount = 0;
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sessSql)) {
                while (rs.next()) {
                    String state = rs.getString("state");
                    String blocking = rs.getString("blocking_pids");
                    if ("active".equalsIgnoreCase(state)) activeCount++;
                    if (blocking != null && !blocking.isBlank()) blockedCount++;
                    String rawSql = rs.getString("query_text");
                    String norm = DbmSqlNormalizer.normalizeSql(rawSql);
                    String qid = norm.isEmpty() ? "" : DbmSqlNormalizer.fingerprint(norm);
                    String traceId = DbmSqlNormalizer.extractTraceId(rawSql);
                    sessions.add(new DbmSessionSample(
                            tid, id, t.getDisplayName(), t.getEngine(),
                            rs.getString("pid"), rs.getString("usename"), state,
                            rs.getString("wait_event"), blocking,
                            Math.max(0.0, rs.getDouble("duration_ms")),
                            qid, norm, traceId, now
                    ));
                }
            }
            addMetric(metrics, tid, id, t, "db.sessions.active", now, activeCount);
            addMetric(metrics, tid, id, t, "db.sessions.blocked", now, blockedCount);

            // 3. Top SQL from pg_stat_statements (optional extension — degrade gracefully if unavailable)
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT queryid::text AS qid, left(query, 500) AS qtext, calls, total_exec_time, mean_exec_time, rows "
                                 + "FROM pg_stat_statements ORDER BY total_exec_time DESC LIMIT 25")) {
                addMetric(metrics, tid, id, t, "db.pg_stat_statements.available", now, 1.0);
                while (rs.next()) {
                    String norm = DbmSqlNormalizer.normalizeSql(rs.getString("qtext"));
                    String qid = rs.getString("qid");
                    if (qid == null || qid.isBlank()) qid = DbmSqlNormalizer.fingerprint(norm);
                    queries.add(new DbmQuerySample(
                            tid, id, t.getDisplayName(), t.getEngine(),
                            qid, norm, rs.getLong("calls"),
                            rs.getDouble("total_exec_time"), rs.getDouble("mean_exec_time"),
                            rs.getLong("rows"), now
                    ));
                }
            } catch (SQLException unavailable) {
                addMetric(metrics, tid, id, t, "db.pg_stat_statements.available", now, 0.0);
            }
        }
    }

    private void scrapeMySqlOrMariaDb(
            DbTargetEntity t,
            String password,
            Instant now,
            List<DbmMetricSample> metrics,
            List<DbmQuerySample> queries,
            List<DbmSessionSample> sessions) throws SQLException {
        String tid = t.getTenantId().toString();
        String id = t.getId().toString();
        try (Connection conn = openMariaOrMysql(t, password)) {
            Map<String, Double> status = new HashMap<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SHOW GLOBAL STATUS WHERE Variable_name IN ('Threads_connected','Threads_running','Questions','Slow_queries','Innodb_buffer_pool_read_requests','Innodb_buffer_pool_reads')")) {
                while (rs.next()) {
                    try {
                        status.put(rs.getString(1), Double.parseDouble(rs.getString(2)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            addMetric(metrics, tid, id, t, "db.connections.active", now, status.getOrDefault("Threads_connected", 0.0));
            addMetric(metrics, tid, id, t, "db.sessions.active", now, status.getOrDefault("Threads_running", 0.0));
            addMetric(metrics, tid, id, t, "db.transactions.total", now, status.getOrDefault("Questions", 0.0));
            double reqs = status.getOrDefault("Innodb_buffer_pool_read_requests", 0.0);
            double reads = status.getOrDefault("Innodb_buffer_pool_reads", 0.0);
            double hitRatio = reqs > 0 ? Math.max(0.0, ((reqs - reads) * 100.0) / reqs) : 100.0;
            addMetric(metrics, tid, id, t, "db.cache.hit_ratio_pct", now, hitRatio);

            // Processlist sessions
            long blockedCount = 0;
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT ID, COALESCE(USER,'') AS usr, COALESCE(STATE,'') AS st, COALESCE(COMMAND,'') AS cmd, TIME, COALESCE(INFO,'') AS info "
                                 + "FROM information_schema.PROCESSLIST WHERE ID <> CONNECTION_ID() ORDER BY TIME DESC LIMIT 50")) {
                while (rs.next()) {
                    String stVal = rs.getString("st");
                    if (stVal != null && stVal.toLowerCase(Locale.ROOT).contains("lock")) blockedCount++;
                    String rawSql = rs.getString("info");
                    String norm = DbmSqlNormalizer.normalizeSql(rawSql);
                    String qid = norm.isEmpty() ? "" : DbmSqlNormalizer.fingerprint(norm);
                    sessions.add(new DbmSessionSample(
                            tid, id, t.getDisplayName(), t.getEngine(),
                            String.valueOf(rs.getLong("ID")), rs.getString("usr"),
                            rs.getString("cmd"), stVal != null ? stVal : "", "",
                            rs.getDouble("TIME") * 1000.0,
                            qid, norm, DbmSqlNormalizer.extractTraceId(rawSql), now
                    ));
                }
            }
            addMetric(metrics, tid, id, t, "db.sessions.blocked", now, blockedCount);

            // Top normalized digests from performance_schema if enabled
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT DIGEST, LEFT(DIGEST_TEXT, 500) AS sql_txt, COUNT_STAR, SUM_TIMER_WAIT / 1000000000.0 AS total_ms, "
                                 + "AVG_TIMER_WAIT / 1000000000.0 AS avg_ms, SUM_ROWS_AFFECTED + SUM_ROWS_SENT AS rows_tot "
                                 + "FROM performance_schema.events_statements_summary_by_digest "
                                 + "WHERE DIGEST IS NOT NULL ORDER BY SUM_TIMER_WAIT DESC LIMIT 25")) {
                while (rs.next()) {
                    String norm = DbmSqlNormalizer.normalizeSql(rs.getString("sql_txt"));
                    String qid = rs.getString("DIGEST");
                    if (qid == null || qid.isBlank()) qid = DbmSqlNormalizer.fingerprint(norm);
                    queries.add(new DbmQuerySample(
                            tid, id, t.getDisplayName(), t.getEngine(),
                            qid, norm, rs.getLong("COUNT_STAR"),
                            rs.getDouble("total_ms"), rs.getDouble("avg_ms"),
                            rs.getLong("rows_tot"), now
                    ));
                }
            } catch (SQLException ignored) {
                // performance_schema may be disabled or restricted
            }
        }
    }

    private void scrapeRedis(
            DbTargetEntity t,
            String password,
            Instant now,
            List<DbmMetricSample> metrics,
            List<DbmQuerySample> queries) throws IOException {
        String tid = t.getTenantId().toString();
        String id = t.getId().toString();
        List<String> slowCommands = new ArrayList<>();
        Map<String, String> info = fetchRedisInfo(t, password, slowCommands);

        double connectedClients = parseDouble(info.get("connected_clients"));
        double usedMemory = parseDouble(info.get("used_memory"));
        double opsPerSec = parseDouble(info.get("instantaneous_ops_per_sec"));
        double hits = parseDouble(info.get("keyspace_hits"));
        double misses = parseDouble(info.get("keyspace_misses"));
        double hitRatio = (hits + misses) > 0 ? (hits * 100.0) / (hits + misses) : 100.0;
        double evictedKeys = parseDouble(info.get("evicted_keys"));

        addMetric(metrics, tid, id, t, "db.connections.active", now, connectedClients);
        addMetric(metrics, tid, id, t, "redis.used_memory_bytes", now, usedMemory);
        addMetric(metrics, tid, id, t, "redis.ops_per_sec", now, opsPerSec);
        addMetric(metrics, tid, id, t, "db.cache.hit_ratio_pct", now, hitRatio);
        addMetric(metrics, tid, id, t, "redis.evicted_keys", now, evictedKeys);

        for (String slowLine : slowCommands) {
            // Format: id|durationUs|cmd
            String[] parts = slowLine.split("\\|", 3);
            if (parts.length == 3) {
                double durMs = parseDouble(parts[1]) / 1000.0;
                String norm = DbmSqlNormalizer.normalizeSql(parts[2]);
                String qid = DbmSqlNormalizer.fingerprint(norm);
                queries.add(new DbmQuerySample(
                        tid, id, t.getDisplayName(), t.getEngine(),
                        qid, norm, 1, durMs, durMs, 0, now
                ));
            }
        }
    }

    private Map<String, String> fetchRedisInfo(DbTargetEntity t, String password, List<String> slowOut) throws IOException {
        Map<String, String> info = new LinkedHashMap<>();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(t.getHost(), t.getPort()), 4000);
            socket.setSoTimeout(4000);
            OutputStream out = socket.getOutputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

            if (password != null && !password.isEmpty()) {
                String authCmd = (t.getUsername() != null && !t.getUsername().isBlank())
                        ? respArray("AUTH", t.getUsername(), password)
                        : respArray("AUTH", password);
                out.write(authCmd.getBytes(StandardCharsets.UTF_8));
                out.flush();
                String authResp = reader.readLine();
                if (authResp == null || authResp.startsWith("-")) {
                    throw new IOException("Redis AUTH failed: " + authResp);
                }
            }

            out.write(respArray("INFO").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String header = reader.readLine();
            if (header == null || !header.startsWith("$")) {
                throw new IOException("Unexpected Redis INFO response: " + header);
            }
            int len = Integer.parseInt(header.substring(1));
            char[] buf = new char[len];
            int read = 0;
            while (read < len) {
                int r = reader.read(buf, read, len - read);
                if (r < 0) break;
                read += r;
            }
            reader.readLine(); // trailing CRLF
            for (String line : new String(buf, 0, read).split("\\r?\\n")) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                int idx = line.indexOf(':');
                if (idx > 0) {
                    info.put(line.substring(0, idx).trim(), line.substring(idx + 1).trim());
                }
            }

            // Optional SLOWLOG GET 10
            out.write(respArray("SLOWLOG", "GET", "10").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String slowHdr = reader.readLine();
            if (slowHdr != null && slowHdr.startsWith("*")) {
                int count = Integer.parseInt(slowHdr.substring(1));
                for (int i = 0; i < count; i++) {
                    Object entry = readRespValue(reader);
                    if (entry instanceof List<?> arr && arr.size() >= 4) {
                        String idStr = String.valueOf(arr.get(0));
                        String durUs = String.valueOf(arr.get(2));
                        String cmd = String.valueOf(arr.get(3));
                        slowOut.add(idStr + "|" + durUs + "|" + cmd);
                    }
                }
            }
        }
        return info;
    }

    private static Object readRespValue(BufferedReader reader) throws IOException {
        String line = reader.readLine();
        if (line == null || line.isEmpty()) return "";
        char prefix = line.charAt(0);
        String body = line.substring(1);
        return switch (prefix) {
            case '+', '-' -> body;
            case ':' -> Long.parseLong(body);
            case '$' -> {
                int len = Integer.parseInt(body);
                if (len < 0) yield null;
                char[] buf = new char[len];
                int read = 0;
                while (read < len) {
                    int r = reader.read(buf, read, len - read);
                    if (r < 0) break;
                    read += r;
                }
                reader.readLine();
                yield new String(buf, 0, read);
            }
            case '*' -> {
                int count = Integer.parseInt(body);
                if (count < 0) yield List.of();
                List<Object> list = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    list.add(readRespValue(reader));
                }
                yield list;
            }
            default -> line;
        };
    }

    private static String respArray(String... args) {
        StringBuilder sb = new StringBuilder("*").append(args.length).append("\r\n");
        for (String a : args) {
            byte[] bytes = a.getBytes(StandardCharsets.UTF_8);
            sb.append("$").append(bytes.length).append("\r\n").append(a).append("\r\n");
        }
        return sb.toString();
    }

    private Connection openPostgres(DbTargetEntity t, String password) throws SQLException {
        String db = (t.getDatabaseName() != null && !t.getDatabaseName().isBlank()) ? t.getDatabaseName() : "postgres";
        String url = "jdbc:postgresql://" + t.getHost() + ":" + t.getPort() + "/" + db
                + "?connectTimeout=4&socketTimeout=4";
        return DriverManager.getConnection(url, t.getUsername(), password);
    }

    private Connection openMariaOrMysql(DbTargetEntity t, String password) throws SQLException {
        String url = "jdbc:mariadb://" + t.getHost() + ":" + t.getPort()
                + "?connectTimeout=4000&socketTimeout=4000&permitMysqlScheme&allowPublicKeyRetrieval=true";
        return DriverManager.getConnection(url, t.getUsername(), password);
    }

    private String decryptPassword(DbTargetEntity t) {
        if (t.getPasswordEncrypted() == null || t.getPasswordEncrypted().isBlank()) {
            return "";
        }
        return crypto.decrypt(t.getPasswordEncrypted());
    }

    private static void addMetric(
            List<DbmMetricSample> out, String tid, String id, DbTargetEntity t, String name, Instant ts, double val) {
        out.add(new DbmMetricSample(tid, id, t.getDisplayName(), t.getEngine(), name, ts, val));
    }

    private static double parseDouble(String val) {
        if (val == null || val.isBlank()) return 0.0;
        try {
            return Double.parseDouble(val);
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    private static String maskTarget(String engine, String username, String host, int port, String dbName) {
        String userPart = (username != null && !username.isBlank()) ? username + "@" : "";
        String dbPart = (dbName != null && !dbName.isBlank()) ? "/" + dbName : "";
        return engine.toLowerCase(Locale.ROOT) + "://" + userPart + host + ":" + port + dbPart;
    }

    private static String sanitizeError(String msg) {
        if (msg == null || msg.isBlank()) return "Connection failed";
        String cleaned = msg.replaceAll("(?i)(password|pwd|secret)\\s*[=:]\\s*[^\\s;&]+", "$1=***");
        return cleaned.length() > 480 ? cleaned.substring(0, 480) : cleaned;
    }

    private static DbTargetResponse toResponse(DbTargetEntity e) {
        return new DbTargetResponse(
                e.getId(),
                e.getEngine(),
                e.getDisplayName(),
                e.getHost(),
                e.getPort(),
                e.getDatabaseName(),
                e.getUsername(),
                e.getPasswordEncrypted() != null && !e.getPasswordEncrypted().isBlank(),
                e.getTargetMasked(),
                e.getScrapeIntervalSec(),
                e.isEnabled(),
                e.isTlsEnabled(),
                e.isProfilingOptIn(),
                e.getLastScrapeAt(),
                e.getLastScrapeStatus(),
                e.getLastScrapeError(),
                e.getPermissionWarnings(),
                e.getCreatedAt(),
                e.getUpdatedAt()
        );
    }
}
