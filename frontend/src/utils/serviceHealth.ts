import type { ServiceSummaryItem } from '../api/client';
import type { StatusKind } from '../components/StatusBadge';

export type ServiceHealthLevel = 'HEALTHY' | 'DEGRADED' | 'CRITICAL' | 'NO_DATA';

export interface ServiceHealthMeta {
  level: ServiceHealthLevel;
  statusKind: StatusKind;
  label: string;
}

/**
 * Classifies a monitored service strictly from real RED telemetry fields:
 * - Zero requests -> NO_DATA (never treated as healthy)
 * - errorRate >= 5% -> CRITICAL
 * - errorRate >= 1% or p95LatencyMs >= 1000ms -> DEGRADED
 * - Otherwise -> HEALTHY
 */
export function classifyServiceHealth(
  service: Pick<ServiceSummaryItem, 'requestCount' | 'errorRate' | 'p95LatencyMs'>,
): ServiceHealthMeta {
  if (service.requestCount <= 0) {
    return { level: 'NO_DATA', statusKind: 'ARCHIVED', label: 'No Data' };
  }
  if (service.errorRate >= 5) {
    return { level: 'CRITICAL', statusKind: 'ERROR', label: 'Critical' };
  }
  if (service.errorRate >= 1 || service.p95LatencyMs >= 1000) {
    return { level: 'DEGRADED', statusKind: 'DEGRADED', label: 'Degraded' };
  }
  return { level: 'HEALTHY', statusKind: 'HEALTHY', label: 'Healthy' };
}
