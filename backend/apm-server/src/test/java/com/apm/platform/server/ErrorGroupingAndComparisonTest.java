package com.apm.platform.server;

import com.apm.platform.storage.clickhouse.ClickHouseTelemetryQueryService;
import com.apm.platform.storage.clickhouse.ErrorGroupingHelper;
import com.apm.platform.storage.clickhouse.TelemetryDtos.ServiceComparisonDto;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorGroupingAndComparisonTest {

    @Test
    void normalizesDynamicValuesWithoutCollapsingStructure() {
        String a = ErrorGroupingHelper.normalizeMessage(
                "Order 98123 failed at 2026-12-16T10:15:30.123Z for req 550e8400-e29b-41d4-a716-446655440000 from 10.0.1.42");
        String b = ErrorGroupingHelper.normalizeMessage(
                "Order 44512 failed at 2026-12-16T11:22:00.999Z for req 123e4567-e89b-12d3-a456-426614174000 from 192.168.1.9");

        assertThat(a).isEqualTo(b);
        assertThat(a).contains("<num>").contains("<timestamp>").contains("<uuid>").contains("<ip>");
    }

    @Test
    void fingerprintsAreDeterministicAndSeparateDistinctExceptions() {
        String stack = """
                java.lang.IllegalStateException: Order 123 failed
                \tat org.springframework.web.servlet.FrameworkServlet.service(FrameworkServlet.java:885)
                \tat com.acme.orders.OrderService.placeOrder(OrderService.java:42)
                \tat java.base/java.lang.Thread.run(Thread.java:1583)
                """;
        var parsed = ErrorGroupingHelper.parseStackTrace(stack);
        assertThat(parsed.culpritStatus()).isEqualTo("IDENTIFIED");
        assertThat(parsed.culprit()).isEqualTo("OrderService.placeOrder(OrderService.java:42)");
        assertThat(parsed.frames()).hasSize(3);
        assertThat(parsed.frames().get(0).libraryFrame()).isTrue();
        assertThat(parsed.frames().get(1).libraryFrame()).isFalse();
        assertThat(parsed.frames().get(1).culprit()).isTrue();

        String fp1 = ErrorGroupingHelper.computeFingerprint(
                "orders-api", "prod", "java.lang.IllegalStateException",
                ErrorGroupingHelper.normalizeMessage("Order 123 failed"), parsed.culprit());
        String fp2 = ErrorGroupingHelper.computeFingerprint(
                "orders-api", "prod", "java.lang.IllegalStateException",
                ErrorGroupingHelper.normalizeMessage("Order 999 failed"), parsed.culprit());
        String fpDiffType = ErrorGroupingHelper.computeFingerprint(
                "orders-api", "prod", "java.lang.NullPointerException",
                ErrorGroupingHelper.normalizeMessage("Order 999 failed"), parsed.culprit());

        assertThat(fp1).isEqualTo(fp2);
        assertThat(fp1).isNotEqualTo(fpDiffType);
    }

    @Test
    void handlesLibraryOnlyAndMissingStackTracesSafely() {
        var missing = ErrorGroupingHelper.parseStackTrace(null);
        assertThat(missing.culpritStatus()).isEqualTo("UNAVAILABLE");
        assertThat(missing.culprit()).isNull();
        assertThat(missing.frames()).isEmpty();

        String libOnly = """
                java.lang.RuntimeException: boom
                \tat org.springframework.web.filter.OncePerRequestFilter.doFilter(OncePerRequestFilter.java:116)
                \tat java.base/java.lang.Thread.run(Thread.java:1583)
                """;
        var inferred = ErrorGroupingHelper.parseStackTrace(libOnly);
        assertThat(inferred.culpritStatus()).isEqualTo("INFERRED");
        assertThat(inferred.culprit()).isEqualTo("OncePerRequestFilter.doFilter(OncePerRequestFilter.java:116)");
    }

    @Test
    void dayBeforeComparisonHandlesZeroAndPositiveBaselinesSafely() {
        ServiceComparisonDto missing = ClickHouseTelemetryQueryService.buildServiceComparison(
                10, 10.0, 50.0, 120.0, 0, 0, 0.0, 0.0);
        assertThat(missing.available()).isFalse();
        assertThat(missing.requestCountDeltaPct()).isNull();
        assertThat(missing.avgLatencyDeltaPct()).isNull();

        ServiceComparisonDto present = ClickHouseTelemetryQueryService.buildServiceComparison(
                150, 5.0, 60.0, 110.0, 100, 10, 50.0, 100.0);
        assertThat(present.available()).isTrue();
        assertThat(present.requestCountDeltaPct()).isEqualTo(50.0);
        assertThat(present.avgLatencyDeltaPct()).isEqualTo(20.0);
        assertThat(present.p95LatencyDeltaPct()).isEqualTo(10.0);
        assertThat(present.errorRateDeltaPctPoints()).isEqualTo(-5.0);
    }
}
