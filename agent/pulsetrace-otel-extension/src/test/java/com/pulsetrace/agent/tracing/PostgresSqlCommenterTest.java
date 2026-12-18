package com.pulsetrace.agent.tracing;

import com.pulsetrace.agent.config.PulseTraceAgentConfig;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PostgresSqlCommenterTest {

    @Test
    void sqlCommenterIsDisabledByDefaultAndLeavesSqlUnchanged() {
        PulseTraceAgentConfig cfg = PulseTraceAgentConfig.load(k -> null, Map.of());
        assertFalse(cfg.sqlCommenterEnabled(), "sqlcommenter.enabled must default to false");

        String sql = "SELECT id FROM orders WHERE customer_id = ?";
        String out = PostgresSqlCommenter.appendCommentIfEnabled(
                cfg.sqlCommenterEnabled(),
                "jdbc:postgresql://localhost:5432/app",
                sql,
                "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01",
                "/api/orders");
        assertEquals(sql, out);
    }

    @Test
    void sqlCommenterAppendsSafeCommentWhenEnabledForPostgresOnly() {
        PulseTraceAgentConfig cfg = PulseTraceAgentConfig.load(
                k -> "sqlcommenter.enabled".equals(k) ? "true" : null,
                Map.of());
        assertTrue(cfg.sqlCommenterEnabled());

        String sql = "SELECT id FROM orders WHERE status = ?";
        String tp = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        String pgOut = PostgresSqlCommenter.appendCommentIfEnabled(
                true, "jdbc:postgresql://localhost:5432/app", sql, tp, "/api/orders?token=secret*/drop");
        assertTrue(pgOut.endsWith("/*traceparent='" + tp + "',route='/api/orders'*/"));
        assertFalse(pgOut.contains("secret"));

        // Non-PostgreSQL (e.g. Oracle/MySQL) must remain untouched
        String oraOut = PostgresSqlCommenter.appendCommentIfEnabled(
                true, "jdbc:oracle:thin:@//localhost:1521/ORCL", sql, tp, "/api/orders");
        assertEquals(sql, oraOut);
    }
}
