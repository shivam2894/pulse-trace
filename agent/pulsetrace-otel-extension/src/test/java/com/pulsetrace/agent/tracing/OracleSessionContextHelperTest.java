package com.pulsetrace.agent.tracing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OracleSessionContextHelperTest {

    @Test
    void disabledOrNullIsSafeNoOp() {
        assertFalse(OracleSessionContextHelper.applySessionContext(false, null, "trace123", "svc", "/orders"));
        OracleSessionContextHelper.clearSessionContext(false, null);
    }

    @Test
    void sanitizeStripsQueryParamsAndControlChars() {
        assertEquals("/api/orders", OracleSessionContextHelper.sanitize("/api/orders?token=secret", 32));
        assertEquals("orders svc", OracleSessionContextHelper.sanitize("orders\nsvc", 48));
    }
}
