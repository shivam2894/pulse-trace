package com.apm.platform.controlplane.api.dto;

import com.apm.platform.storage.clickhouse.DbmDtos.DbmTraceSpanLinkDto;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class DbInvestigationDtos {
    private DbInvestigationDtos() {}

    public record WaitStateSummaryItem(
            String waitEvent,
            String waitCategory,
            long sessionCount,
            long blockedCount,
            double totalDurationMs,
            double maxDurationMs
    ) {}

    public record LockChainNode(
            String pid,
            String username,
            String state,
            String waitEvent,
            String waitCategory,
            String blockingPid,
            double durationMs,
            String queryId,
            String normalizedSql,
            String traceId,
            boolean isRootBlocker,
            int blockedSessionsCount
    ) {}

    public record LockChainEdge(
            String blockerPid,
            String blockedPid,
            String waitEvent
    ) {}

    public record DbLockAndWaitInvestigationResponse(
            UUID targetId,
            String engine,
            String displayName,
            boolean explainOptIn,
            String capabilityNote,
            List<WaitStateSummaryItem> waitStates,
            List<LockChainNode> nodes,
            List<LockChainEdge> edges,
            int rootBlockerCount,
            int blockedSessionCount
    ) {}

    public record TraceToSqlCorrelationResponse(
            UUID targetId,
            String queryId,
            String normalizedSql,
            List<DbmTraceSpanLinkDto> traces
    ) {}

    public record ExplainOptInRequest(
            boolean enabled
    ) {}

    public record SafeExplainRequest(
            @NotBlank @Size(max = 4000) String sql
    ) {}

    public record SafeExplainResponse(
            UUID targetId,
            String engine,
            String sqlHash,
            String explainPlan,
            long elapsedMs,
            Instant executedAt
    ) {}
}
