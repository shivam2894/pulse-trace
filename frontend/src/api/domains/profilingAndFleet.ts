import { request } from '../core/httpClient';
import type {
  CreateFleetRolloutRequest,
  DeploymentProfileComparisonItem,
  FleetRolloutDetail,
  FleetRolloutSummary,
  ProfileComparisonItem,
  ProfilingStatusItem,
  ProfilingTypeEntry,
  PyroscopeFlamegraphResponse,
  TraceProfileCorrelationItem,
  UnifiedFleetAgentDetail,
  UnifiedFleetInventoryResponse,
} from '../types';

export const profilingAndFleetApi = {

  listFleetAgents: (params?: { search?: string; agentType?: string; status?: string }) => {
    const qs = new URLSearchParams();
    if (params?.search) qs.set('search', params.search);
    if (params?.agentType && params.agentType !== 'ALL') qs.set('agentType', params.agentType);
    if (params?.status && params.status !== 'ALL') qs.set('status', params.status);
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<UnifiedFleetInventoryResponse>(`/fleet/agents${suffix}`);
  },
  getFleetAgent: (agentId: string) =>
    request<UnifiedFleetAgentDetail>(`/fleet/agents/${agentId}`),
  updateFleetAgentConfig: (agentId: string, configYaml: string) =>
    request<UnifiedFleetAgentDetail>(`/fleet/agents/${agentId}/config`, {
      method: 'PUT',
      body: JSON.stringify({ configYaml }),
    }),
  listFleetRollouts: () => request<FleetRolloutSummary[]>('/fleet/rollouts'),
  getFleetRollout: (rolloutId: string) =>
    request<FleetRolloutDetail>(`/fleet/rollouts/${rolloutId}`),
  createFleetRollout: (body: CreateFleetRolloutRequest) =>
    request<FleetRolloutDetail>('/fleet/rollouts', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  startFleetRollout: (rolloutId: string) =>
    request<FleetRolloutDetail>(`/fleet/rollouts/${rolloutId}/start`, { method: 'POST' }),
  pauseFleetRollout: (rolloutId: string) =>
    request<FleetRolloutDetail>(`/fleet/rollouts/${rolloutId}/pause`, { method: 'POST' }),
  resumeFleetRollout: (rolloutId: string) =>
    request<FleetRolloutDetail>(`/fleet/rollouts/${rolloutId}/resume`, { method: 'POST' }),
  cancelFleetRollout: (rolloutId: string) =>
    request<FleetRolloutDetail>(`/fleet/rollouts/${rolloutId}/cancel`, { method: 'POST' }),
  rollbackFleetRollout: (rolloutId: string, reason?: string) =>
    request<FleetRolloutDetail>(`/fleet/rollouts/${rolloutId}/rollback`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),


  getProfilingStatus: () => request<ProfilingStatusItem>('/profiling/status'),
  listProfilingLabelValues: (labelName: string, from?: number, to?: number) => {
    const sp = new URLSearchParams({ labelName });
    if (from !== undefined) sp.set('from', String(from));
    if (to !== undefined) sp.set('to', String(to));
    return request<{ names?: string[] }>(`/profiling/label-values?${sp.toString()}`);
  },
  listProfilingTypes: (from?: number, to?: number) => {
    const sp = new URLSearchParams();
    if (from !== undefined) sp.set('from', String(from));
    if (to !== undefined) sp.set('to', String(to));
    const q = sp.toString();
    return request<{ profileTypes?: ProfilingTypeEntry[] }>(`/profiling/profile-types${q ? `?${q}` : ''}`);
  },
  getProfilingFlamegraph: (params: {
    profileType?: string;
    serviceName: string;
    environment?: string;
    spanId?: string;
    traceId?: string;
    from?: number;
    to?: number;
    maxNodes?: number;
  }) => {
    const sp = new URLSearchParams({ serviceName: params.serviceName });
    if (params.profileType) sp.set('profileType', params.profileType);
    if (params.environment) sp.set('environment', params.environment);
    if (params.spanId) sp.set('spanId', params.spanId);
    if (params.traceId) sp.set('traceId', params.traceId);
    if (params.from !== undefined) sp.set('from', String(params.from));
    if (params.to !== undefined) sp.set('to', String(params.to));
    if (params.maxNodes !== undefined) sp.set('maxNodes', String(params.maxNodes));
    return request<PyroscopeFlamegraphResponse>(`/profiling/flamegraph?${sp.toString()}`);
  },
  compareProfiles: (params: {
    profileType?: string;
    serviceName: string;
    environment?: string;
    baselineFrom: number;
    baselineTo: number;
    comparisonFrom: number;
    comparisonTo: number;
    maxNodes?: number;
  }) => {
    const sp = new URLSearchParams({
      serviceName: params.serviceName,
      baselineFrom: String(params.baselineFrom),
      baselineTo: String(params.baselineTo),
      comparisonFrom: String(params.comparisonFrom),
      comparisonTo: String(params.comparisonTo),
    });
    if (params.profileType) sp.set('profileType', params.profileType);
    if (params.environment) sp.set('environment', params.environment);
    if (params.maxNodes !== undefined) sp.set('maxNodes', String(params.maxNodes));
    return request<ProfileComparisonItem>(`/profiling/compare?${sp.toString()}`);
  },
  correlateTraceProfile: (params: {
    profileType?: string;
    serviceName: string;
    environment?: string;
    spanId?: string;
    traceId?: string;
    from?: number;
    to?: number;
  }) => {
    const sp = new URLSearchParams({ serviceName: params.serviceName });
    if (params.profileType) sp.set('profileType', params.profileType);
    if (params.environment) sp.set('environment', params.environment);
    if (params.spanId) sp.set('spanId', params.spanId);
    if (params.traceId) sp.set('traceId', params.traceId);
    if (params.from !== undefined) sp.set('from', String(params.from));
    if (params.to !== undefined) sp.set('to', String(params.to));
    return request<TraceProfileCorrelationItem>(`/profiling/trace-correlation?${sp.toString()}`);
  },
  compareDeploymentProfile: (params: {
    profileType?: string;
    serviceName: string;
    environment?: string;
    deployedAt: string;
    windowMinutes?: number;
  }) => {
    const sp = new URLSearchParams({
      serviceName: params.serviceName,
      deployedAt: params.deployedAt,
    });
    if (params.profileType) sp.set('profileType', params.profileType);
    if (params.environment) sp.set('environment', params.environment);
    if (params.windowMinutes !== undefined) sp.set('windowMinutes', String(params.windowMinutes));
    return request<DeploymentProfileComparisonItem>(`/profiling/deployment-comparison?${sp.toString()}`);
  },
};
