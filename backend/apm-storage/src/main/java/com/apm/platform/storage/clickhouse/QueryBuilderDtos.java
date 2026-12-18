package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.TelemetryDtos.SamplingMetadataDto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class QueryBuilderDtos {
    private QueryBuilderDtos() {}

    public record QueryFilterDto(
            String field,
            String operator, // EQ | NEQ | CONTAINS
            String value
    ) {}

    public record QuerySpecRequest(
            String dataSource,  // SERVICE_RED | ERROR_COUNTS | JVM_METRICS
            String metric,
            String aggregation, // SUM | AVG | MIN | MAX | P95 | RATE
            List<String> groupBy,
            List<QueryFilterDto> filters,
            Instant from,
            Instant to,
            String resolution,  // AUTO | 1m | 10m | 1h
            Integer limit
    ) {}

    public record QuerySeriesDto(
            String name,
            List<String> timestamps,
            List<Double> values
    ) {}

    public record QueryExecutionResponse(
            Double scalarValue,
            List<QuerySeriesDto> series,
            List<Map<String, Object>> rows,
            String explanation,
            long executionMs,
            String resolutionUsed,
            SamplingMetadataDto sampling
    ) {}

    public record MetricOptionDto(
            String id,
            String label,
            String unit,
            List<String> allowedAggregations
    ) {}

    public record DataSourceMetadataDto(
            String id,
            String label,
            List<MetricOptionDto> metrics,
            List<String> dimensions
    ) {}

    public record QueryMetadataResponse(
            List<DataSourceMetadataDto> dataSources,
            List<String> operators
    ) {}
}
