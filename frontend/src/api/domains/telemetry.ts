import { request } from '../core/httpClient';
import type {
  ContainerSummaryItem,
  DashboardConfigPayload,
  DashboardDetailItem,
  DashboardSummaryItem,
  ErrorGroupDetail,
  ErrorGroupSearchResponse,
  HostSummaryItem,
  InfraMetricPointItem,
  InfraTopologyItem,
  JvmOverviewItem,
  JvmServiceOptionItem,
  LogHistogramBucketItem,
  LogRecordItem,
  LogSearchResponseItem,
  QueryExecutionResponse,
  QueryMetadataResponse,
  QuerySpec,
  RumErrorSummaryItem,
  RumOverviewItem,
  RumRoutePerformanceItem,
  ServiceSummaryItem,
  ServiceTimeSeriesResponse,
  TopologyGraphResponse,
  TraceDetail,
  TraceSearchResponse,
  TraceSummaryItem,
} from '../types';

export const telemetryApi = {
  fetchTelemetryServices: (params?: {
    environment?: string;
    search?: string;
    from?: string;
    to?: string;
    compareDayBefore?: boolean;
  }) => {
    const qs = new URLSearchParams();
    if (params?.environment) qs.set('environment', params.environment);
    if (params?.search) qs.set('search', params.search);
    if (params?.from) qs.set('from', params.from);
    if (params?.to) qs.set('to', params.to);
    if (params?.compareDayBefore) qs.set('compareDayBefore', 'true');
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<ServiceSummaryItem[]>(`/telemetry/services${suffix}`);
  },

  fetchTelemetryServiceTimeSeries: (params?: {
    service?: string;
    environment?: string;
    from?: string;
    to?: string;
    compareDayBefore?: boolean;
  }) => {
    const qs = new URLSearchParams();
    if (params?.service) qs.set('service', params.service);
    if (params?.environment) qs.set('environment', params.environment);
    if (params?.from) qs.set('from', params.from);
    if (params?.to) qs.set('to', params.to);
    if (params?.compareDayBefore) qs.set('compareDayBefore', 'true');
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<ServiceTimeSeriesResponse>(`/telemetry/services/timeseries${suffix}`);
  },

  fetchTelemetryTraces: (params?: {
    service?: string;
    environment?: string;
    status?: string;
    minDurationMs?: number;
    search?: string;
    from?: string;
    to?: string;
    limit?: number;
    offset?: number;
  }) => {
    const qs = new URLSearchParams();
    if (params?.service) qs.set('service', params.service);
    if (params?.environment) qs.set('environment', params.environment);
    if (params?.status) qs.set('status', params.status);
    if (params?.minDurationMs !== undefined) qs.set('minDurationMs', String(params.minDurationMs));
    if (params?.search) qs.set('search', params.search);
    if (params?.from) qs.set('from', params.from);
    if (params?.to) qs.set('to', params.to);
    if (params?.limit !== undefined) qs.set('limit', String(params.limit));
    if (params?.offset !== undefined) qs.set('offset', String(params.offset));
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<TraceSearchResponse>(`/telemetry/traces${suffix}`);
  },

  fetchTelemetryTraceDetail: (traceId: string) =>
    request<TraceDetail>(`/telemetry/traces/${encodeURIComponent(traceId)}`),

  fetchTelemetryErrors: (params?: {
    service?: string;
    environment?: string;
    exceptionType?: string;
    search?: string;
    from?: string;
    to?: string;
    limit?: number;
    offset?: number;
  }) => {
    const qs = new URLSearchParams();
    if (params?.service) qs.set('service', params.service);
    if (params?.environment) qs.set('environment', params.environment);
    if (params?.exceptionType) qs.set('exceptionType', params.exceptionType);
    if (params?.search) qs.set('search', params.search);
    if (params?.from) qs.set('from', params.from);
    if (params?.to) qs.set('to', params.to);
    if (params?.limit !== undefined) qs.set('limit', String(params.limit));
    if (params?.offset !== undefined) qs.set('offset', String(params.offset));
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<ErrorGroupSearchResponse>(`/telemetry/errors${suffix}`);
  },

  fetchTelemetryErrorDetail: (
    fingerprint: string,
    params?: { service?: string; environment?: string; from?: string; to?: string }
  ) => {
    const qs = new URLSearchParams();
    if (params?.service) qs.set('service', params.service);
    if (params?.environment) qs.set('environment', params.environment);
    if (params?.from) qs.set('from', params.from);
    if (params?.to) qs.set('to', params.to);
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<ErrorGroupDetail>(`/telemetry/errors/${encodeURIComponent(fingerprint)}${suffix}`);
  },

  fetchTopology: (params?: {
    environment?: string;
    focusService?: string;
    depth?: number;
    dependencyType?: string;
    healthStatus?: string;
    from?: string;
    to?: string;
  }) => {
    const qs = new URLSearchParams();
    if (params?.environment) qs.set('environment', params.environment);
    if (params?.focusService) qs.set('focusService', params.focusService);
    if (params?.depth !== undefined) qs.set('depth', String(params.depth));
    if (params?.dependencyType) qs.set('dependencyType', params.dependencyType);
    if (params?.healthStatus) qs.set('healthStatus', params.healthStatus);
    if (params?.from) qs.set('from', params.from);
    if (params?.to) qs.set('to', params.to);
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<TopologyGraphResponse>(`/topology${suffix}`);
  },

  fetchTopologyTraces: (params?: {
    source?: string;
    target?: string;
    environment?: string;
    from?: string;
    to?: string;
    limit?: number;
  }) => {
    const qs = new URLSearchParams();
    if (params?.source) qs.set('source', params.source);
    if (params?.target) qs.set('target', params.target);
    if (params?.environment) qs.set('environment', params.environment);
    if (params?.from) qs.set('from', params.from);
    if (params?.to) qs.set('to', params.to);
    if (params?.limit !== undefined) qs.set('limit', String(params.limit));
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<TraceSummaryItem[]>(`/topology/traces${suffix}`);
  },

  fetchQueryBuilderMetadata: () =>
    request<QueryMetadataResponse>('/query-builder/metadata'),

  executeQueryBuilder: (spec: QuerySpec) =>
    request<QueryExecutionResponse>('/query-builder/execute', {
      method: 'POST',
      body: JSON.stringify(spec),
    }),

  listDashboards: () => request<DashboardSummaryItem[]>('/dashboards'),
  getDashboard: (id: string) => request<DashboardDetailItem>(`/dashboards/${encodeURIComponent(id)}`),
  createDashboard: (body: {
    name: string;
    description?: string;
    visibility: 'PRIVATE' | 'TENANT';
    config: DashboardConfigPayload;
  }) =>
    request<DashboardDetailItem>('/dashboards', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  updateDashboard: (
    id: string,
    body: {
      name: string;
      description?: string;
      visibility: 'PRIVATE' | 'TENANT';
      config: DashboardConfigPayload;
    }
  ) =>
    request<DashboardDetailItem>(`/dashboards/${encodeURIComponent(id)}`, {
      method: 'PUT',
      body: JSON.stringify(body),
    }),
  deleteDashboard: (id: string) =>
    request<void>(`/dashboards/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  duplicateDashboard: (id: string) =>
    request<DashboardDetailItem>(`/dashboards/${encodeURIComponent(id)}/duplicate`, {
      method: 'POST',
    }),

  // Phase 7: Alerting, Dynamic Baselines, Notifications & Causal RCA

  getInfraHosts: (params?: { search?: string; from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.search) sp.set('search', params.search);
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<HostSummaryItem[]>(`/infra/hosts${qs ? `?${qs}` : ''}`);
  },
  getInfraHostMetrics: (hostName: string, params?: { from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<InfraMetricPointItem[]>(
      `/infra/hosts/${encodeURIComponent(hostName)}/metrics${qs ? `?${qs}` : ''}`,
    );
  },
  getInfraContainers: (params?: { hostName?: string; search?: string; from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.hostName) sp.set('hostName', params.hostName);
    if (params?.search) sp.set('search', params.search);
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<ContainerSummaryItem[]>(`/infra/containers${qs ? `?${qs}` : ''}`);
  },
  getInfraContainerMetrics: (containerName: string, params?: { from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<InfraMetricPointItem[]>(
      `/infra/containers/${encodeURIComponent(containerName)}/metrics${qs ? `?${qs}` : ''}`,
    );
  },
  getInfraTopology: (params?: { from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<InfraTopologyItem>(`/infra/topology${qs ? `?${qs}` : ''}`);
  },
  getJvmServices: (params?: { from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<JvmServiceOptionItem[]>(`/jvm/services${qs ? `?${qs}` : ''}`);
  },
  getJvmOverview: (params?: { serviceName?: string; environment?: string; from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.serviceName) sp.set('serviceName', params.serviceName);
    if (params?.environment) sp.set('environment', params.environment);
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<JvmOverviewItem>(`/jvm/overview${qs ? `?${qs}` : ''}`);
  },

  searchLogs: (params?: {
    service?: string;
    environment?: string;
    severity?: string;
    search?: string;
    traceId?: string;
    spanId?: string;
    hostName?: string;
    attrKey?: string;
    attrValue?: string;
    from?: string;
    to?: string;
    limit?: number;
    offset?: number;
  }) => {
    const sp = new URLSearchParams();
    if (params?.service) sp.set('service', params.service);
    if (params?.environment) sp.set('environment', params.environment);
    if (params?.severity) sp.set('severity', params.severity);
    if (params?.search) sp.set('search', params.search);
    if (params?.traceId) sp.set('traceId', params.traceId);
    if (params?.spanId) sp.set('spanId', params.spanId);
    if (params?.hostName) sp.set('hostName', params.hostName);
    if (params?.attrKey) sp.set('attrKey', params.attrKey);
    if (params?.attrValue) sp.set('attrValue', params.attrValue);
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    if (params?.limit !== undefined) sp.set('limit', String(params.limit));
    if (params?.offset !== undefined) sp.set('offset', String(params.offset));
    const qs = sp.toString();
    return request<LogSearchResponseItem>(`/logs${qs ? `?${qs}` : ''}`);
  },
  getLogHistogram: (params?: {
    service?: string;
    environment?: string;
    severity?: string;
    search?: string;
    from?: string;
    to?: string;
  }) => {
    const sp = new URLSearchParams();
    if (params?.service) sp.set('service', params.service);
    if (params?.environment) sp.set('environment', params.environment);
    if (params?.severity) sp.set('severity', params.severity);
    if (params?.search) sp.set('search', params.search);
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<LogHistogramBucketItem[]>(`/logs/histogram${qs ? `?${qs}` : ''}`);
  },
  getLogsByTrace: (traceId: string, limit = 100) =>
    request<LogRecordItem[]>(`/logs/by-trace/${encodeURIComponent(traceId)}?limit=${limit}`),
  getRumOverview: (params?: { appName?: string; environment?: string; from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.appName) sp.set('appName', params.appName);
    if (params?.environment) sp.set('environment', params.environment);
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<RumOverviewItem>(`/rum/overview${qs ? `?${qs}` : ''}`);
  },
  getRumRoutes: (params?: { appName?: string; environment?: string; from?: string; to?: string; limit?: number }) => {
    const sp = new URLSearchParams();
    if (params?.appName) sp.set('appName', params.appName);
    if (params?.environment) sp.set('environment', params.environment);
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    if (params?.limit !== undefined) sp.set('limit', String(params.limit));
    const qs = sp.toString();
    return request<RumRoutePerformanceItem[]>(`/rum/routes${qs ? `?${qs}` : ''}`);
  },
  getRumErrors: (params?: { appName?: string; environment?: string; from?: string; to?: string; limit?: number }) => {
    const sp = new URLSearchParams();
    if (params?.appName) sp.set('appName', params.appName);
    if (params?.environment) sp.set('environment', params.environment);
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    if (params?.limit !== undefined) sp.set('limit', String(params.limit));
    const qs = sp.toString();
    return request<RumErrorSummaryItem[]>(`/rum/errors${qs ? `?${qs}` : ''}`);
  },
};
