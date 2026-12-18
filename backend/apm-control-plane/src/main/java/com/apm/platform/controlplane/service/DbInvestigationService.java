package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.DbInvestigationDtos.*;
import com.apm.platform.controlplane.domain.DbTargetEntity;
import com.apm.platform.controlplane.repository.DbTargetRepository;
import com.apm.platform.shared.exception.ForbiddenScopeException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import com.apm.platform.storage.clickhouse.ClickHouseDbmService;
import com.apm.platform.storage.clickhouse.DbmDtos.DbmSessionDto;
import com.apm.platform.storage.clickhouse.DbmDtos.DbmTraceSpanLinkDto;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class DbInvestigationService {

    private static final Pattern SELECT_ONLY_PATTERN = Pattern.compile("^\\s*SELECT\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FORBIDDEN_SQL_PATTERN = Pattern.compile(
            "(--|/\\*|;|\\b(INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|CREATE|GRANT|REVOKE|EXEC|EXECUTE|CALL|COPY|MERGE|ANALYZE)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private final DbTargetRepository targetRepository;
    private final ClickHouseDbmService clickHouseDbm;
    private final NotificationSecretCrypto crypto;
    private final AuditService auditService;

    public DbInvestigationService(
            DbTargetRepository targetRepository,
            ClickHouseDbmService clickHouseDbm,
            NotificationSecretCrypto crypto,
            AuditService auditService
    ) {
        this.targetRepository = targetRepository;
        this.clickHouseDbm = clickHouseDbm;
        this.crypto = crypto;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public DbLockAndWaitInvestigationResponse getLockAndWaitInvestigation(
            UUID tenantId, UUID targetId, Instant from, Instant to) {
        DbTargetEntity target = requireOwned(tenantId, targetId);
        String engine = target.getEngine() != null ? target.getEngine().toUpperCase(Locale.ROOT) : "UNKNOWN";
        if ("REDIS".equals(engine)) {
            return new DbLockAndWaitInvestigationResponse(
                    target.getId(),
                    engine,
                    target.getDisplayName(),
                    false,
                    "Redis uses single-threaded command execution; row/table lock chains and relational wait-event blocking graphs are not applicable.",
                    List.of(),
                    List.of(),
                    List.of(),
                    0,
                    0
            );
        }

        List<DbmSessionDto> sessions = clickHouseDbm.getRecentSessions(tenantId, targetId.toString(), from, to, 200);
        return buildInvestigationFromSessions(target, engine, sessions);
    }

    static DbLockAndWaitInvestigationResponse buildInvestigationFromSessions(
            DbTargetEntity target, String engine, List<DbmSessionDto> sessions) {
        Map<String, DbmSessionDto> latestByPid = new LinkedHashMap<>();
        Map<String, WaitAgg> waitAggs = new LinkedHashMap<>();

        for (DbmSessionDto s : sessions) {
            String pid = s.pid() != null && !s.pid().isBlank() ? s.pid() : ("anon-" + latestByPid.size());
            latestByPid.putIfAbsent(pid, s);

            String waitEvent = (s.waitEvent() != null && !s.waitEvent().isBlank()) ? s.waitEvent() : "CPU / Running";
            String category = normalizeWaitCategory(engine, waitEvent);
            WaitAgg agg = waitAggs.computeIfAbsent(waitEvent, k -> new WaitAgg(waitEvent, category));
            agg.sessionCount++;
            if (s.blockingPid() != null && !s.blockingPid().isBlank()) {
                agg.blockedCount++;
            }
            agg.totalDurationMs += s.durationMs();
            agg.maxDurationMs = Math.max(agg.maxDurationMs, s.durationMs());
        }

        Map<String, Integer> blockedCountByBlocker = new HashMap<>();
        List<LockChainEdge> edges = new ArrayList<>();
        Set<String> seenEdges = new HashSet<>();

        for (Map.Entry<String, DbmSessionDto> entry : latestByPid.entrySet()) {
            String pid = entry.getKey();
            DbmSessionDto s = entry.getValue();
            if (s.blockingPid() != null && !s.blockingPid().isBlank() && !s.blockingPid().equals(pid)) {
                String edgeKey = s.blockingPid() + "->" + pid;
                if (seenEdges.add(edgeKey)) {
                    edges.add(new LockChainEdge(s.blockingPid(), pid, s.waitEvent()));
                    blockedCountByBlocker.merge(s.blockingPid(), 1, Integer::sum);
                }
                latestByPid.putIfAbsent(s.blockingPid(), new DbmSessionDto(
                        s.blockingPid(), "", "active", "", "", 0.0, "", "", "", s.timestamp()
                ));
            }
        }

        List<LockChainNode> nodes = new ArrayList<>();
        int rootBlockers = 0;
        int blockedSessions = 0;
        for (Map.Entry<String, DbmSessionDto> entry : latestByPid.entrySet()) {
            String pid = entry.getKey();
            DbmSessionDto s = entry.getValue();
            int blocksCount = blockedCountByBlocker.getOrDefault(pid, 0);
            boolean hasBlocker = s.blockingPid() != null && !s.blockingPid().isBlank() && !s.blockingPid().equals(pid);
            boolean isRoot = blocksCount > 0 && !hasBlocker;
            if (isRoot) rootBlockers++;
            if (hasBlocker) blockedSessions++;

            String waitEvent = s.waitEvent() != null && !s.waitEvent().isBlank() ? s.waitEvent() : "CPU / Running";
            nodes.add(new LockChainNode(
                    pid,
                    s.username(),
                    s.state(),
                    waitEvent,
                    normalizeWaitCategory(engine, waitEvent),
                    s.blockingPid(),
                    s.durationMs(),
                    s.queryId(),
                    s.normalizedSql(),
                    s.traceId(),
                    isRoot,
                    blocksCount
            ));
        }

        List<WaitStateSummaryItem> waitStates = waitAggs.values().stream()
                .map(a -> new WaitStateSummaryItem(
                        a.waitEvent, a.category, a.sessionCount, a.blockedCount,
                        Math.round(a.totalDurationMs * 100.0) / 100.0,
                        Math.round(a.maxDurationMs * 100.0) / 100.0
                ))
                .sorted(Comparator.comparingDouble(WaitStateSummaryItem::totalDurationMs).reversed())
                .toList();

        return new DbLockAndWaitInvestigationResponse(
                target.getId(),
                engine,
                target.getDisplayName(),
                target.isExplainOptIn(),
                null,
                waitStates,
                nodes,
                edges,
                rootBlockers,
                blockedSessions
        );
    }

    static String normalizeWaitCategory(String engine, String waitEvent) {
        if (waitEvent == null || waitEvent.isBlank() || "CPU / Running".equals(waitEvent)) {
            return "CPU";
        }
        String lower = waitEvent.toLowerCase(Locale.ROOT);
        if (lower.contains("lock") || lower.contains("enq:") || lower.contains("lck") || lower.contains("mutex")) {
            return "LOCK";
        }
        if (lower.contains("io") || lower.contains("read") || lower.contains("write") || lower.contains("db file") || lower.contains("pageiolatch")) {
            return "IO";
        }
        if (lower.contains("net") || lower.contains("client") || lower.contains("sql*net") || lower.contains("async_network")) {
            return "NETWORK";
        }
        if (lower.contains("commit") || lower.contains("wal") || lower.contains("log file sync") || lower.contains("writelog")) {
            return "COMMIT_LOG";
        }
        return "OTHER";
    }

    @Transactional(readOnly = true)
    public TraceToSqlCorrelationResponse correlateQueryToTraces(
            UUID tenantId, UUID targetId, String queryId, String normalizedSql, Instant from, Instant to) {
        requireOwned(tenantId, targetId);
        List<DbmTraceSpanLinkDto> traces = clickHouseDbm.findDbTracesForQuery(
                tenantId, targetId.toString(), queryId, normalizedSql, from, to, 25);
        return new TraceToSqlCorrelationResponse(targetId, queryId, normalizedSql, traces);
    }

    @Transactional
    public void setExplainOptIn(UUID tenantId, UUID targetId, boolean enabled, String actor) {
        DbTargetEntity target = requireOwned(tenantId, targetId);
        target.setExplainOptIn(enabled);
        target.setUpdatedAt(Instant.now());
        targetRepository.save(target);
        auditService.record(tenantId, "DBM_EXPLAIN_OPT_IN_CHANGED", "DB_TARGET", targetId, actor,
                Map.of("engine", target.getEngine(), "explainOptIn", enabled));
    }

    @Transactional
    public SafeExplainResponse executeSafeExplain(UUID tenantId, UUID targetId, String rawSql, String actor) {
        DbTargetEntity target = requireOwned(tenantId, targetId);
        if (!target.isExplainOptIn()) {
            throw new ForbiddenScopeException("DBM_EXPLAIN_DISABLED",
                    "Safe EXPLAIN is disabled for target " + target.getDisplayName() + ". Enable explainOptIn explicitly first.");
        }
        String engine = target.getEngine() != null ? target.getEngine().toUpperCase(Locale.ROOT) : "";
        if ("REDIS".equals(engine) || "MONGODB".equals(engine)) {
            throw new IllegalArgumentException("SQL EXPLAIN is not supported for engine " + engine);
        }

        String sanitized = validateReadOnlySelect(rawSql);
        String sqlHash = ApiKeyService.sha256Hex(sanitized);
        long t0 = System.currentTimeMillis();
        String planOutput = runReadOnlyExplainJdbc(target, engine, sanitized);
        long elapsed = System.currentTimeMillis() - t0;

        auditService.record(tenantId, "DBM_SAFE_EXPLAIN_EXECUTED", "DB_TARGET", targetId, actor,
                Map.of("engine", engine, "sqlHash", sqlHash, "elapsedMs", elapsed));

        return new SafeExplainResponse(targetId, engine, sqlHash, planOutput, elapsed, Instant.now());
    }

    static String validateReadOnlySelect(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            throw new IllegalArgumentException("SQL statement must not be empty");
        }
        String trimmed = rawSql.trim();
        if (trimmed.length() > 4000) {
            throw new IllegalArgumentException("SQL statement exceeds 4000 character limit");
        }
        if (!SELECT_ONLY_PATTERN.matcher(trimmed).find()) {
            throw new IllegalArgumentException("Only single SELECT statements are permitted for Safe EXPLAIN");
        }
        if (FORBIDDEN_SQL_PATTERN.matcher(trimmed).find()) {
            throw new IllegalArgumentException("SQL contains forbidden keywords, comments, or multiple statements (EXPLAIN ANALYZE / DML / DDL are strictly prohibited)");
        }
        return trimmed;
    }

    private String runReadOnlyExplainJdbc(DbTargetEntity target, String engine, String selectSql) {
        String password = crypto.decrypt(target.getPasswordEncrypted());
        String jdbcUrl = switch (engine) {
            case "POSTGRESQL" -> "jdbc:postgresql://" + target.getHost() + ":" + target.getPort() + "/"
                    + (target.getDatabaseName() != null ? target.getDatabaseName() : "postgres")
                    + (target.isTlsEnabled() ? "?sslmode=require" : "");
            case "MYSQL", "MARIADB" -> "jdbc:mysql://" + target.getHost() + ":" + target.getPort() + "/"
                    + (target.getDatabaseName() != null ? target.getDatabaseName() : "")
                    + "?connectTimeout=5000&socketTimeout=5000" + (target.isTlsEnabled() ? "&useSSL=true" : "&useSSL=false");
            case "ORACLE" -> "jdbc:oracle:thin:@//" + target.getHost() + ":" + target.getPort() + "/"
                    + (target.getDatabaseName() != null ? target.getDatabaseName() : "ORCL");
            case "SQLSERVER" -> "jdbc:sqlserver://" + target.getHost() + ":" + target.getPort()
                    + (target.getDatabaseName() != null ? ";databaseName=" + target.getDatabaseName() : "")
                    + ";encrypt=" + target.isTlsEnabled() + ";trustServerCertificate=true;loginTimeout=5";
            default -> throw new IllegalArgumentException("Unsupported EXPLAIN engine: " + engine);
        };

        try (Connection conn = DriverManager.getConnection(jdbcUrl, target.getUsername(), password)) {
            conn.setReadOnly(true);
            try (Statement stmt = conn.createStatement()) {
                stmt.setQueryTimeout(5);
                if ("POSTGRESQL".equals(engine)) {
                    try (ResultSet rs = stmt.executeQuery("EXPLAIN (FORMAT JSON) " + selectSql)) {
                        StringBuilder sb = new StringBuilder();
                        while (rs.next()) sb.append(rs.getString(1)).append("\n");
                        return sb.toString().trim();
                    }
                } else if ("MYSQL".equals(engine) || "MARIADB".equals(engine)) {
                    try (ResultSet rs = stmt.executeQuery("EXPLAIN FORMAT=JSON " + selectSql)) {
                        StringBuilder sb = new StringBuilder();
                        while (rs.next()) sb.append(rs.getString(1)).append("\n");
                        return sb.toString().trim();
                    }
                } else if ("SQLSERVER".equals(engine)) {
                    stmt.execute("SET SHOWPLAN_XML ON");
                    try (ResultSet rs = stmt.executeQuery(selectSql)) {
                        StringBuilder sb = new StringBuilder();
                        while (rs.next()) sb.append(rs.getString(1)).append("\n");
                        return sb.toString().trim();
                    } finally {
                        stmt.execute("SET SHOWPLAN_XML OFF");
                    }
                } else {
                    stmt.execute("EXPLAIN PLAN FOR " + selectSql);
                    try (ResultSet rs = stmt.executeQuery("SELECT PLAN_TABLE_OUTPUT FROM TABLE(DBMS_XPLAN.DISPLAY())")) {
                        StringBuilder sb = new StringBuilder();
                        while (rs.next()) sb.append(rs.getString(1)).append("\n");
                        return sb.toString().trim();
                    }
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Safe EXPLAIN execution failed: " + ex.getMessage(), ex);
        }
    }

    private DbTargetEntity requireOwned(UUID tenantId, UUID targetId) {
        return targetRepository.findByIdAndTenantId(targetId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DBM_TARGET_NOT_FOUND", "Database target not found: " + targetId));
    }

    private static final class WaitAgg {
        final String waitEvent;
        final String category;
        long sessionCount = 0;
        long blockedCount = 0;
        double totalDurationMs = 0;
        double maxDurationMs = 0;

        WaitAgg(String waitEvent, String category) {
            this.waitEvent = waitEvent;
            this.category = category;
        }
    }
}
