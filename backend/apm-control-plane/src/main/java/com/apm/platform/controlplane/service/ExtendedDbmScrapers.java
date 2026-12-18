package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.domain.DbTargetEntity;
import com.apm.platform.storage.clickhouse.DbmDtos.DbmMetricSample;
import com.apm.platform.storage.clickhouse.DbmDtos.DbmQuerySample;
import com.apm.platform.storage.clickhouse.DbmDtos.DbmSessionSample;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;

import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Phase 13B isolated scrapers for Oracle Database, Microsoft SQL Server, and MongoDB.
 * Enforces strict connect/query timeouts and surfaces missing-permission warnings without
 * silently reporting unavailable metrics as zero.
 */
final class ExtendedDbmScrapers {

    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int QUERY_TIMEOUT_SEC = 5;

    private ExtendedDbmScrapers() {
    }

    static void testConnection(DbTargetEntity t, String password) throws Exception {
        switch (t.getEngine()) {
            case "ORACLE" -> {
                try (Connection c = openOracle(t, password);
                     Statement st = c.createStatement()) {
                    st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                    try (ResultSet rs = st.executeQuery("SELECT 1 FROM DUAL")) {
                        rs.next();
                    }
                }
            }
            case "SQLSERVER" -> {
                try (Connection c = openSqlServer(t, password);
                     Statement st = c.createStatement()) {
                    st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                    try (ResultSet rs = st.executeQuery("SELECT 1")) {
                        rs.next();
                    }
                }
            }
            case "MONGODB" -> {
                try (MongoClient client = openMongo(t, password)) {
                    Document ping = client.getDatabase("admin").runCommand(new Document("ping", 1));
                    if (ping.getDouble("ok") == null && ping.getInteger("ok", 0) != 1) {
                        throw new IllegalStateException("MongoDB ping failed");
                    }
                }
            }
            default -> throw new IllegalArgumentException("Unsupported extended DBM engine: " + t.getEngine());
        }
    }

    // =========================================================================
    // ORACLE SCRAPER
    // =========================================================================
    static String scrapeOracle(
            DbTargetEntity t,
            String password,
            Instant now,
            List<DbmMetricSample> metrics,
            List<DbmQuerySample> queries,
            List<DbmSessionSample> sessions) throws SQLException {
        String tid = t.getTenantId().toString();
        String id = t.getId().toString();
        List<String> permWarnings = new ArrayList<>();

        try (Connection c = openOracle(t, password)) {
            addMetric(metrics, tid, id, t, "db_up", now, 1.0);

            // 1. Instance uptime
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery(
                        "SELECT ROUND((SYSDATE - startup_time) * 86400) AS uptime_sec FROM v$instance")) {
                    if (rs.next()) {
                        addMetric(metrics, tid, id, t, "uptime_seconds", now, rs.getDouble("uptime_sec"));
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("v$instance: " + safeMsg(e));
            }

            // 2. Sessions & Blocking
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT
                          COUNT(*) AS total_sessions,
                          SUM(CASE WHEN status = 'ACTIVE' THEN 1 ELSE 0 END) AS active_sessions,
                          SUM(CASE WHEN status = 'INACTIVE' THEN 1 ELSE 0 END) AS inactive_sessions,
                          SUM(CASE WHEN blocking_session IS NOT NULL THEN 1 ELSE 0 END) AS blocked_sessions,
                          COUNT(DISTINCT blocking_session) AS blocking_sessions,
                          SUM(CASE WHEN wait_class <> 'Idle' THEN 1 ELSE 0 END) AS waiting_sessions,
                          SUM(CASE WHEN status = 'ACTIVE' AND last_call_et > 5 THEN 1 ELSE 0 END) AS long_running_sessions
                        FROM v$session
                        WHERE type = 'USER'
                        """)) {
                    if (rs.next()) {
                        addMetric(metrics, tid, id, t, "total_sessions", now, rs.getDouble("total_sessions"));
                        addMetric(metrics, tid, id, t, "active_sessions", now, rs.getDouble("active_sessions"));
                        addMetric(metrics, tid, id, t, "inactive_sessions", now, rs.getDouble("inactive_sessions"));
                        addMetric(metrics, tid, id, t, "blocked_sessions", now, rs.getDouble("blocked_sessions"));
                        addMetric(metrics, tid, id, t, "blocking_sessions", now, rs.getDouble("blocking_sessions"));
                        addMetric(metrics, tid, id, t, "waiting_sessions", now, rs.getDouble("waiting_sessions"));
                        addMetric(metrics, tid, id, t, "long_running_sessions", now, rs.getDouble("long_running_sessions"));
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("v$session: " + safeMsg(e));
            }

            // 3. Session utilization (v$resource_limit)
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT current_utilization,
                               CASE WHEN limit_value IN ('UNLIMITED', '0') THEN 0 ELSE TO_NUMBER(limit_value) END AS max_limit
                        FROM v$resource_limit
                        WHERE resource_name = 'sessions'
                        """)) {
                    if (rs.next()) {
                        double cur = rs.getDouble("current_utilization");
                        double max = rs.getDouble("max_limit");
                        if (max > 0) {
                            addMetric(metrics, tid, id, t, "session_utilization_pct", now, (cur * 100.0) / max);
                        }
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("v$resource_limit: " + safeMsg(e));
            }

            // 4. System statistics (v$sysstat)
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT name, value FROM v$sysstat
                        WHERE name IN (
                          'session logical reads', 'physical reads', 'redo size',
                          'user commits', 'parse count (total)', 'execute count', 'CPU used by this session'
                        )
                        """)) {
                    double logicalReads = 0;
                    double physicalReads = 0;
                    while (rs.next()) {
                        String name = rs.getString("name");
                        double val = rs.getDouble("value");
                        switch (name) {
                            case "session logical reads" -> {
                                logicalReads = val;
                                addMetric(metrics, tid, id, t, "logical_reads", now, val);
                            }
                            case "physical reads" -> {
                                physicalReads = val;
                                addMetric(metrics, tid, id, t, "physical_reads", now, val);
                            }
                            case "redo size" -> addMetric(metrics, tid, id, t, "redo_size_bytes", now, val);
                            case "user commits" -> addMetric(metrics, tid, id, t, "user_commits", now, val);
                            case "parse count (total)" -> addMetric(metrics, tid, id, t, "parse_count", now, val);
                            case "execute count" -> addMetric(metrics, tid, id, t, "execute_count", now, val);
                            case "CPU used by this session" -> addMetric(metrics, tid, id, t, "cpu_used_cs", now, val);
                            default -> {}
                        }
                    }
                    if (logicalReads > 0) {
                        double hitRatio = Math.max(0.0, (1.0 - (physicalReads / logicalReads)) * 100.0);
                        addMetric(metrics, tid, id, t, "buffer_cache_hit_ratio", now, hitRatio);
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("v$sysstat: " + safeMsg(e));
            }

            // 5. Tablespace utilization (DBA_TABLESPACES / DBA_DATA_FILES / DBA_FREE_SPACE)
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT
                          SUM(df.bytes) / (1024*1024) AS total_mb,
                          NVL(SUM(fs.free_bytes), 0) / (1024*1024) AS free_mb
                        FROM (SELECT tablespace_name, SUM(bytes) AS bytes FROM dba_data_files GROUP BY tablespace_name) df
                        LEFT JOIN (SELECT tablespace_name, SUM(bytes) AS free_bytes FROM dba_free_space GROUP BY tablespace_name) fs
                          ON df.tablespace_name = fs.tablespace_name
                        """)) {
                    if (rs.next()) {
                        double totalMb = rs.getDouble("total_mb");
                        double freeMb = rs.getDouble("free_mb");
                        addMetric(metrics, tid, id, t, "tablespace_total_mb", now, totalMb);
                        addMetric(metrics, tid, id, t, "tablespace_free_mb", now, freeMb);
                        if (totalMb > 0) {
                            addMetric(metrics, tid, id, t, "tablespace_used_pct", now, ((totalMb - freeMb) * 100.0) / totalMb);
                        }
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("dba_tablespaces/data_files: " + safeMsg(e));
            }

            // 6. Top SQL (v$sqlstats)
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT sql_id, sql_text, executions, elapsed_time, cpu_time, buffer_gets, disk_reads, rows_processed
                        FROM (
                          SELECT sql_id, sql_text, executions, elapsed_time, cpu_time, buffer_gets, disk_reads, rows_processed
                          FROM v$sqlstats
                          WHERE executions > 0
                          ORDER BY elapsed_time DESC
                        )
                        WHERE ROWNUM <= 20
                        """)) {
                    while (rs.next()) {
                        String rawSql = rs.getString("sql_text");
                        String norm = DbmSqlNormalizer.normalizeForEngine("ORACLE", rawSql);
                        String qid = rs.getString("sql_id");
                        if (qid == null || qid.isBlank()) qid = DbmSqlNormalizer.fingerprint(norm);
                        long execs = Math.max(1L, rs.getLong("executions"));
                        double totalMs = rs.getDouble("elapsed_time") / 1000.0;
                        queries.add(new DbmQuerySample(
                                tid, id, t.getDisplayName(), "ORACLE", qid, norm,
                                execs, totalMs, totalMs / execs, rs.getLong("rows_processed"), now));
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("v$sqlstats: " + safeMsg(e));
            }

            // 7. Active / Waiting User Sessions + Oracle Trace Correlation (CLIENT_IDENTIFIER / MODULE / ACTION)
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT s.sid, s.username, s.status, s.event, s.blocking_session,
                               s.last_call_et * 1000 AS duration_ms,
                               s.client_identifier, s.module, s.action,
                               q.sql_id, q.sql_text
                        FROM v$session s
                        LEFT JOIN v$sqlstats q ON s.sql_id = q.sql_id
                        WHERE s.type = 'USER' AND (s.status = 'ACTIVE' OR s.blocking_session IS NOT NULL)
                        FETCH FIRST 30 ROWS ONLY
                        """)) {
                    while (rs.next()) {
                        String norm = DbmSqlNormalizer.normalizeForEngine("ORACLE", rs.getString("sql_text"));
                        String clientId = rs.getString("client_identifier");
                        String traceId = (clientId != null && clientId.matches("[a-fA-F0-9]{32}")) ? clientId.toLowerCase(Locale.ROOT) : "";
                        String waitEvt = rs.getString("event");
                        if (rs.getString("module") != null) {
                            waitEvt = (waitEvt != null ? waitEvt : "") + " [" + rs.getString("module") + "]";
                        }
                        sessions.add(new DbmSessionSample(
                                tid, id, t.getDisplayName(), "ORACLE",
                                String.valueOf(rs.getLong("sid")),
                                nonNull(rs.getString("username")),
                                nonNull(rs.getString("status")),
                                waitEvt != null ? waitEvt.trim() : "",
                                rs.getObject("blocking_session") != null ? String.valueOf(rs.getLong("blocking_session")) : "",
                                rs.getDouble("duration_ms"),
                                nonNull(rs.getString("sql_id")),
                                norm,
                                traceId,
                                now));
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("v$session_detail: " + safeMsg(e));
            }
        }
        return permWarnings.isEmpty() ? null : String.join("; ", permWarnings);
    }

    // =========================================================================
    // MICROSOFT SQL SERVER SCRAPER
    // =========================================================================
    static String scrapeSqlServer(
            DbTargetEntity t,
            String password,
            Instant now,
            List<DbmMetricSample> metrics,
            List<DbmQuerySample> queries,
            List<DbmSessionSample> sessions) throws SQLException {
        String tid = t.getTenantId().toString();
        String id = t.getId().toString();
        List<String> permWarnings = new ArrayList<>();

        try (Connection c = openSqlServer(t, password)) {
            addMetric(metrics, tid, id, t, "db_up", now, 1.0);

            // 1. Instance uptime & memory
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery(
                        "SELECT DATEDIFF(SECOND, sqlserver_start_time, GETDATE()) AS uptime_sec, cpu_count, physical_memory_kb / 1024.0 AS memory_mb FROM sys.dm_os_sys_info")) {
                    if (rs.next()) {
                        addMetric(metrics, tid, id, t, "uptime_seconds", now, rs.getDouble("uptime_sec"));
                        addMetric(metrics, tid, id, t, "cpu_count", now, rs.getDouble("cpu_count"));
                        addMetric(metrics, tid, id, t, "physical_memory_mb", now, rs.getDouble("memory_mb"));
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("sys.dm_os_sys_info: " + safeMsg(e));
            }

            // 2. Sessions, Blocked Requests & Locks
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT
                          (SELECT COUNT(*) FROM sys.dm_exec_sessions WHERE is_user_process = 1) AS active_connections,
                          (SELECT COUNT(*) FROM sys.dm_exec_requests WHERE blocking_session_id > 0) AS blocked_requests,
                          (SELECT COUNT(DISTINCT blocking_session_id) FROM sys.dm_exec_requests WHERE blocking_session_id > 0) AS blocking_sessions,
                          (SELECT COUNT(*) FROM sys.dm_tran_locks) AS active_locks
                        """)) {
                    if (rs.next()) {
                        addMetric(metrics, tid, id, t, "active_connections", now, rs.getDouble("active_connections"));
                        addMetric(metrics, tid, id, t, "blocked_requests", now, rs.getDouble("blocked_requests"));
                        addMetric(metrics, tid, id, t, "blocking_sessions", now, rs.getDouble("blocking_sessions"));
                        addMetric(metrics, tid, id, t, "active_locks", now, rs.getDouble("active_locks"));
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("dm_exec_sessions/tran_locks: " + safeMsg(e));
            }

            // 3. Database Size & I/O Latency
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT
                          SUM(CAST(size AS BIGINT)) * 8.0 / 1024.0 AS db_size_mb
                        FROM sys.master_files
                        """)) {
                    if (rs.next()) {
                        addMetric(metrics, tid, id, t, "database_size_mb", now, rs.getDouble("db_size_mb"));
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("sys.master_files: " + safeMsg(e));
            }

            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT
                          SUM(io_stall) AS total_io_stall_ms,
                          SUM(num_of_reads + num_of_writes) AS total_ios
                        FROM sys.dm_io_virtual_file_stats(NULL, NULL)
                        """)) {
                    if (rs.next()) {
                        double stall = rs.getDouble("total_io_stall_ms");
                        double ios = rs.getDouble("total_ios");
                        addMetric(metrics, tid, id, t, "io_stall_ms", now, stall);
                        if (ios > 0) {
                            addMetric(metrics, tid, id, t, "io_latency_ms", now, stall / ios);
                        }
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("dm_io_virtual_file_stats: " + safeMsg(e));
            }

            // 4. Accumulated Wait Statistics
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT TOP 10 wait_type, waiting_tasks_count, wait_time_ms
                        FROM sys.dm_os_wait_stats
                        WHERE wait_type NOT LIKE 'SLEEP%' AND waiting_tasks_count > 0
                        ORDER BY wait_time_ms DESC
                        """)) {
                    double totalWaitMs = 0;
                    long totalWaitTasks = 0;
                    while (rs.next()) {
                        totalWaitMs += rs.getDouble("wait_time_ms");
                        totalWaitTasks += rs.getLong("waiting_tasks_count");
                    }
                    addMetric(metrics, tid, id, t, "wait_time_ms", now, totalWaitMs);
                    addMetric(metrics, tid, id, t, "wait_count", now, totalWaitTasks);
                }
            } catch (SQLException e) {
                permWarnings.add("dm_os_wait_stats: " + safeMsg(e));
            }

            // 5. Top Queries
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT TOP 20
                          CONVERT(VARCHAR(64), qs.query_hash, 2) AS query_hash_hex,
                          st.text AS sql_text,
                          qs.execution_count,
                          qs.total_elapsed_time / 1000.0 AS total_ms,
                          qs.total_rows
                        FROM sys.dm_exec_query_stats qs
                        CROSS APPLY sys.dm_exec_sql_text(qs.sql_handle) st
                        WHERE qs.execution_count > 0
                        ORDER BY qs.total_elapsed_time DESC
                        """)) {
                    while (rs.next()) {
                        String norm = DbmSqlNormalizer.normalizeForEngine("SQLSERVER", rs.getString("sql_text"));
                        String qid = rs.getString("query_hash_hex");
                        if (qid == null || qid.isBlank()) qid = DbmSqlNormalizer.fingerprint(norm);
                        long execs = Math.max(1L, rs.getLong("execution_count"));
                        double totalMs = rs.getDouble("total_ms");
                        queries.add(new DbmQuerySample(
                                tid, id, t.getDisplayName(), "SQLSERVER", qid, norm,
                                execs, totalMs, totalMs / execs, rs.getLong("total_rows"), now));
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("dm_exec_query_stats: " + safeMsg(e));
            }

            // 6. Active & Blocked Requests
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);
                try (ResultSet rs = st.executeQuery("""
                        SELECT TOP 30
                          r.session_id,
                          s.login_name,
                          r.status,
                          r.wait_type,
                          r.blocking_session_id,
                          r.total_elapsed_time AS duration_ms,
                          st.text AS sql_text
                        FROM sys.dm_exec_requests r
                        JOIN sys.dm_exec_sessions s ON r.session_id = s.session_id
                        OUTER APPLY sys.dm_exec_sql_text(r.sql_handle) st
                        WHERE s.is_user_process = 1
                        ORDER BY r.total_elapsed_time DESC
                        """)) {
                    while (rs.next()) {
                        String norm = DbmSqlNormalizer.normalizeForEngine("SQLSERVER", rs.getString("sql_text"));
                        int blk = rs.getInt("blocking_session_id");
                        sessions.add(new DbmSessionSample(
                                tid, id, t.getDisplayName(), "SQLSERVER",
                                String.valueOf(rs.getInt("session_id")),
                                nonNull(rs.getString("login_name")),
                                nonNull(rs.getString("status")),
                                nonNull(rs.getString("wait_type")),
                                blk > 0 ? String.valueOf(blk) : "",
                                rs.getDouble("duration_ms"),
                                DbmSqlNormalizer.fingerprint(norm),
                                norm,
                                "",
                                now));
                    }
                }
            } catch (SQLException e) {
                permWarnings.add("dm_exec_requests: " + safeMsg(e));
            }
        }
        return permWarnings.isEmpty() ? null : String.join("; ", permWarnings);
    }

    // =========================================================================
    // MONGODB SCRAPER
    // =========================================================================
    static String scrapeMongoDb(
            DbTargetEntity t,
            String password,
            Instant now,
            List<DbmMetricSample> metrics,
            List<DbmQuerySample> queries,
            List<DbmSessionSample> sessions) {
        String tid = t.getTenantId().toString();
        String id = t.getId().toString();
        List<String> permWarnings = new ArrayList<>();

        try (MongoClient client = openMongo(t, password)) {
            MongoDatabase adminDb = client.getDatabase("admin");
            Document ss = adminDb.runCommand(new Document("serverStatus", 1));
            addMetric(metrics, tid, id, t, "db_up", now, 1.0);
            addMetric(metrics, tid, id, t, "uptime_seconds", now, toDouble(ss.get("uptime")));

            Document conns = ss.get("connections", Document.class);
            if (conns != null) {
                double cur = toDouble(conns.get("current"));
                double avail = toDouble(conns.get("available"));
                addMetric(metrics, tid, id, t, "connections_current", now, cur);
                addMetric(metrics, tid, id, t, "connections_available", now, avail);
                if (cur + avail > 0) {
                    addMetric(metrics, tid, id, t, "connection_utilization_pct", now, (cur * 100.0) / (cur + avail));
                }
            }

            Document ops = ss.get("opcounters", Document.class);
            if (ops != null) {
                addMetric(metrics, tid, id, t, "op_insert", now, toDouble(ops.get("insert")));
                addMetric(metrics, tid, id, t, "op_query", now, toDouble(ops.get("query")));
                addMetric(metrics, tid, id, t, "op_update", now, toDouble(ops.get("update")));
                addMetric(metrics, tid, id, t, "op_delete", now, toDouble(ops.get("delete")));
                addMetric(metrics, tid, id, t, "op_command", now, toDouble(ops.get("command")));
            }

            Document wt = ss.get("wiredTiger", Document.class);
            if (wt != null) {
                Document cache = wt.get("cache", Document.class);
                if (cache != null) {
                    double usedBytes = toDouble(cache.get("bytes currently in the cache"));
                    double maxBytes = toDouble(cache.get("maximum bytes configured"));
                    double evicted = toDouble(cache.get("pages evicted by application threads"));
                    addMetric(metrics, tid, id, t, "wt_cache_used_mb", now, usedBytes / (1024.0 * 1024.0));
                    addMetric(metrics, tid, id, t, "wt_cache_evictions", now, evicted);
                    if (maxBytes > 0) {
                        addMetric(metrics, tid, id, t, "wt_cache_used_pct", now, (usedBytes * 100.0) / maxBytes);
                    }
                }
            }

            // Target DB stats
            String dbName = (t.getDatabaseName() == null || t.getDatabaseName().isBlank()) ? "admin" : t.getDatabaseName();
            try {
                Document ds = client.getDatabase(dbName).runCommand(new Document("dbStats", 1));
                addMetric(metrics, tid, id, t, "db_size_mb", now, toDouble(ds.get("dataSize")) / (1024.0 * 1024.0));
                addMetric(metrics, tid, id, t, "storage_size_mb", now, toDouble(ds.get("storageSize")) / (1024.0 * 1024.0));
                addMetric(metrics, tid, id, t, "collections_count", now, toDouble(ds.get("collections")));
                addMetric(metrics, tid, id, t, "indexes_count", now, toDouble(ds.get("indexes")));
                addMetric(metrics, tid, id, t, "objects_count", now, toDouble(ds.get("objects")));
            } catch (Exception e) {
                permWarnings.add("dbStats: " + safeMsg(e));
            }

            // Replica set status (graceful on standalone)
            try {
                Document rs = adminDb.runCommand(new Document("replSetGetStatus", 1));
                List<Document> members = rs.getList("members", Document.class);
                if (members != null && !members.isEmpty()) {
                    java.util.Date primaryOptime = null;
                    java.util.Date maxSecondaryLagOptime = null;
                    int healthy = 0;
                    for (Document m : members) {
                        if (m.getInteger("health", 0) == 1) healthy++;
                        int state = m.getInteger("state", 0);
                        java.util.Date optimeDate = m.getDate("optimeDate");
                        if (state == 1 && optimeDate != null) {
                            primaryOptime = optimeDate;
                        } else if (state == 2 && optimeDate != null) {
                            if (maxSecondaryLagOptime == null || optimeDate.before(maxSecondaryLagOptime)) {
                                maxSecondaryLagOptime = optimeDate;
                            }
                        }
                    }
                    addMetric(metrics, tid, id, t, "replset_members_healthy", now, healthy);
                    if (primaryOptime != null && maxSecondaryLagOptime != null) {
                        double lagSec = Math.max(0.0, (primaryOptime.getTime() - maxSecondaryLagOptime.getTime()) / 1000.0);
                        addMetric(metrics, tid, id, t, "replication_lag_sec", now, lagSec);
                    }
                }
            } catch (Exception ignored) {
                // Standalone MongoDB returns "not running with --replSet" — not a permission error
            }

            // $currentOp for active operations
            try {
                Document curOp = adminDb.runCommand(new Document("currentOp", 1).append("active", true));
                List<Document> inprog = curOp.getList("inprog", Document.class);
                if (inprog != null) {
                    for (Document op : inprog) {
                        String opName = op.getString("op");
                        String ns = op.getString("ns");
                        Document cmd = op.get("command", Document.class);
                        if (cmd != null && cmd.containsKey("currentOp")) continue;
                        String rawCmd = (opName != null ? opName : "cmd") + " " + (ns != null ? ns : "") + " " + (cmd != null ? cmd.toJson() : "");
                        String norm = DbmSqlNormalizer.normalizeForEngine("MONGODB", rawCmd);
                        double ms = toDouble(op.get("microsecs_running")) / 1000.0;
                        sessions.add(new DbmSessionSample(
                                tid, id, t.getDisplayName(), "MONGODB",
                                String.valueOf(op.get("opid")),
                                "",
                                Boolean.TRUE.equals(op.getBoolean("waitingForLock")) ? "waitingForLock" : "active",
                                Boolean.TRUE.equals(op.getBoolean("waitingForLock")) ? "Lock" : "",
                                "",
                                ms,
                                DbmSqlNormalizer.fingerprint(norm),
                                norm,
                                "",
                                now));
                    }
                }
            } catch (Exception e) {
                permWarnings.add("currentOp: " + safeMsg(e));
            }

            // Opt-in system.profile slow operation inspection (NEVER enabled automatically)
            if (t.isProfilingOptIn()) {
                try {
                    MongoDatabase targetDb = client.getDatabase(dbName);
                    for (Document prof : targetDb.getCollection("system.profile")
                            .find()
                            .sort(new Document("ts", -1))
                            .limit(20)) {
                        String opName = prof.getString("op");
                        String ns = prof.getString("ns");
                        Document cmd = prof.get("command", Document.class);
                        String rawCmd = (opName != null ? opName : "cmd") + " " + (ns != null ? ns : "") + " " + (cmd != null ? cmd.toJson() : "");
                        String norm = DbmSqlNormalizer.normalizeForEngine("MONGODB", rawCmd);
                        double millis = toDouble(prof.get("millis"));
                        long nreturned = (long) toDouble(prof.get("nreturned"));
                        queries.add(new DbmQuerySample(
                                tid, id, t.getDisplayName(), "MONGODB",
                                DbmSqlNormalizer.fingerprint(norm), norm,
                                1L, millis, millis, nreturned, now));
                    }
                } catch (Exception e) {
                    permWarnings.add("system.profile: " + safeMsg(e));
                }
            }
        }
        return permWarnings.isEmpty() ? null : String.join("; ", permWarnings);
    }

    private static Connection openOracle(DbTargetEntity t, String password) throws SQLException {
        String service = (t.getDatabaseName() == null || t.getDatabaseName().isBlank()) ? "FREEPDB1" : t.getDatabaseName();
        String url = "jdbc:oracle:thin:@//" + t.getHost() + ":" + t.getPort() + "/" + service;
        Properties props = new Properties();
        props.setProperty("user", t.getUsername());
        props.setProperty("password", password);
        props.setProperty("oracle.net.CONNECT_TIMEOUT", String.valueOf(CONNECT_TIMEOUT_MS));
        props.setProperty("oracle.jdbc.ReadTimeout", String.valueOf(QUERY_TIMEOUT_SEC * 1000));
        return DriverManager.getConnection(url, props);
    }

    private static Connection openSqlServer(DbTargetEntity t, String password) throws SQLException {
        StringBuilder sb = new StringBuilder("jdbc:sqlserver://")
                .append(t.getHost()).append(":").append(t.getPort())
                .append(";loginTimeout=").append(CONNECT_TIMEOUT_MS / 1000)
                .append(";socketTimeout=").append(QUERY_TIMEOUT_SEC * 1000)
                .append(";encrypt=").append(t.isTlsEnabled())
                .append(";trustServerCertificate=").append(!t.isTlsEnabled());
        if (t.getDatabaseName() != null && !t.getDatabaseName().isBlank()) {
            sb.append(";databaseName=").append(t.getDatabaseName());
        }
        return DriverManager.getConnection(sb.toString(), t.getUsername(), password);
    }

    private static MongoClient openMongo(DbTargetEntity t, String password) {
        MongoClientSettings.Builder builder = MongoClientSettings.builder()
                .applyToClusterSettings(c -> c
                        .hosts(List.of(new ServerAddress(t.getHost(), t.getPort())))
                        .serverSelectionTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
                .applyToSocketSettings(s -> s
                        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        .readTimeout(QUERY_TIMEOUT_SEC * 1000, TimeUnit.MILLISECONDS));
        if (t.isTlsEnabled()) {
            builder.applyToSslSettings(ssl -> ssl.enabled(true));
        }
        if (t.getUsername() != null && !t.getUsername().isBlank()) {
            builder.credential(MongoCredential.createCredential(
                    t.getUsername(), "admin", password != null ? password.toCharArray() : new char[0]));
        }
        // Check if host is a full URI
        if (t.getHost().startsWith("mongodb://") || t.getHost().startsWith("mongodb+srv://")) {
            builder = MongoClientSettings.builder()
                    .applyConnectionString(new ConnectionString(t.getHost()))
                    .applyToClusterSettings(c -> c.serverSelectionTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
                    .applyToSocketSettings(s -> s.connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            .readTimeout(QUERY_TIMEOUT_SEC * 1000, TimeUnit.MILLISECONDS));
        }
        return MongoClients.create(builder.build());
    }

    private static void addMetric(
            List<DbmMetricSample> out, String tid, String id, DbTargetEntity t, String name, Instant ts, double val) {
        out.add(new DbmMetricSample(tid, id, t.getDisplayName(), t.getEngine(), name, ts, val));
    }

    private static double toDouble(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        return 0.0;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static String safeMsg(Exception e) {
        String m = e.getMessage();
        if (m == null) return e.getClass().getSimpleName();
        return m.length() > 140 ? m.substring(0, 140) : m;
    }
}
