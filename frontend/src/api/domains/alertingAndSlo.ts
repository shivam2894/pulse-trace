import { request } from '../core/httpClient';
import type {
  AlertEvaluationResultItem,
  AlertHistoryItem,
  AlertInstanceItem,
  AlertRuleCreatePayload,
  AlertRuleItem,
  AlertSignalItem,
  BaselinePreviewItem,
  CreateSyntheticMonitorPayload,
  DeploymentMarkerItem,
  DeploymentMarkerPayload,
  DeploymentRegressionItem,
  NotificationChannelItem,
  NotificationDeliveryItem,
  RcaAnalysisItem,
  SloCreatePayload,
  SloHistoryItem,
  SloItem,
  SloStatusItem,
  SyntheticMonitorItem,
  SyntheticMonitorStatsItem,
  UpdateSyntheticMonitorPayload,
} from '../types';

export const alertingAndSloApi = {
  fetchAlertSignals: () => request<AlertSignalItem[]>('/alerts/signals'),
  listAlertRules: () => request<AlertRuleItem[]>('/alerts/rules'),
  createAlertRule: (body: AlertRuleCreatePayload) =>
    request<AlertRuleItem>('/alerts/rules', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  updateAlertRule: (id: string, body: AlertRuleCreatePayload) =>
    request<AlertRuleItem>(`/alerts/rules/${encodeURIComponent(id)}`, {
      method: 'PUT',
      body: JSON.stringify(body),
    }),
  deleteAlertRule: (id: string) =>
    request<void>(`/alerts/rules/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  evaluateAlertRule: (id: string) =>
    request<AlertEvaluationResultItem>(`/alerts/rules/${encodeURIComponent(id)}/evaluate`, {
      method: 'POST',
    }),
  evaluateAllAlerts: () =>
    request<AlertEvaluationResultItem[]>('/alerts/evaluate-all', { method: 'POST' }),
  listAlertInstances: (state?: string) => {
    const qs = state ? `?state=${encodeURIComponent(state)}` : '';
    return request<AlertInstanceItem[]>(`/alerts/instances${qs}`);
  },
  acknowledgeAlertInstance: (id: string, note?: string) =>
    request<AlertInstanceItem>(`/alerts/instances/${encodeURIComponent(id)}/acknowledge`, {
      method: 'POST',
      body: JSON.stringify({ note }),
    }),
  resolveAlertInstance: (id: string, note?: string) =>
    request<AlertInstanceItem>(`/alerts/instances/${encodeURIComponent(id)}/resolve`, {
      method: 'POST',
      body: JSON.stringify({ note }),
    }),
  silenceAlertInstance: (id: string, durationMinutes: number, reason?: string) =>
    request<AlertInstanceItem>(`/alerts/instances/${encodeURIComponent(id)}/silence`, {
      method: 'POST',
      body: JSON.stringify({ durationMinutes, reason }),
    }),
  listAlertHistory: (instanceId?: string) => {
    const qs = instanceId ? `?instanceId=${encodeURIComponent(instanceId)}` : '';
    return request<AlertHistoryItem[]>(`/alerts/history${qs}`);
  },
  previewBaseline: (params: {
    signal: string;
    service?: string;
    environment?: string;
    method?: string;
    sensitivity?: number;
    windowHours?: number;
    minDataPoints?: number;
  }) => {
    const sp = new URLSearchParams({ signal: params.signal });
    if (params.service) sp.set('service', params.service);
    if (params.environment) sp.set('environment', params.environment);
    if (params.method) sp.set('method', params.method);
    if (params.sensitivity !== undefined) sp.set('sensitivity', String(params.sensitivity));
    if (params.windowHours !== undefined) sp.set('windowHours', String(params.windowHours));
    if (params.minDataPoints !== undefined) sp.set('minDataPoints', String(params.minDataPoints));
    return request<BaselinePreviewItem>(`/alerts/baseline-preview?${sp.toString()}`);
  },
  listNotificationChannels: () => request<NotificationChannelItem[]>('/notifications/channels'),
  createNotificationChannel: (body: {
    name: string;
    channelType: 'WEBHOOK' | 'SLACK' | 'PAGERDUTY' | 'EMAIL' | 'ALERTMANAGER';
    config: Record<string, string>;
    enabled?: boolean;
    rateLimitPerHour?: number;
  }) =>
    request<NotificationChannelItem>('/notifications/channels', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  deleteNotificationChannel: (id: string) =>
    request<void>(`/notifications/channels/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  testNotificationChannel: (id: string) =>
    request<NotificationDeliveryItem>(`/notifications/channels/${encodeURIComponent(id)}/test`, {
      method: 'POST',
    }),
  listNotificationDeliveries: () => request<NotificationDeliveryItem[]>('/notifications/deliveries'),
  analyzeRca: (params: { service: string; environment?: string; from?: string; to?: string }) => {
    const sp = new URLSearchParams({ service: params.service });
    if (params.environment) sp.set('environment', params.environment);
    if (params.from) sp.set('from', params.from);
    if (params.to) sp.set('to', params.to);
    return request<RcaAnalysisItem>(`/rca/analyze?${sp.toString()}`);
  },

  listSyntheticMonitors: () => request<SyntheticMonitorItem[]>('/synthetics/monitors'),
  createSyntheticMonitor: (payload: CreateSyntheticMonitorPayload) =>
    request<SyntheticMonitorItem>('/synthetics/monitors', { method: 'POST', body: JSON.stringify(payload) }),
  updateSyntheticMonitor: (id: string, payload: UpdateSyntheticMonitorPayload) =>
    request<SyntheticMonitorItem>(`/synthetics/monitors/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  deleteSyntheticMonitor: (id: string) =>
    request<void>(`/synthetics/monitors/${id}`, { method: 'DELETE' }),
  runSyntheticMonitorNow: (id: string) =>
    request<SyntheticMonitorItem>(`/synthetics/monitors/${id}/run`, { method: 'POST' }),
  getSyntheticMonitorRuns: (id: string, params?: { from?: string; to?: string; limit?: number }) => {
    const sp = new URLSearchParams();
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    if (params?.limit) sp.set('limit', String(params.limit));
    const qs = sp.toString();
    return request<SyntheticMonitorStatsItem>(`/synthetics/monitors/${id}/runs${qs ? `?${qs}` : ''}`);
  },

  listSlos: () => request<SloItem[]>('/slos'),
  createSlo: (body: SloCreatePayload) =>
    request<SloItem>('/slos', { method: 'POST', body: JSON.stringify(body) }),
  updateSlo: (id: string, body: SloCreatePayload) =>
    request<SloItem>(`/slos/${encodeURIComponent(id)}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteSlo: (id: string) =>
    request<void>(`/slos/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  getSloStatus: (id: string) => request<SloStatusItem>(`/slos/${encodeURIComponent(id)}/status`),
  getSloHistory: (id: string) => request<SloHistoryItem>(`/slos/${encodeURIComponent(id)}/history`),
  evaluateSlo: (id: string) =>
    request<SloStatusItem>(`/slos/${encodeURIComponent(id)}/evaluate`, { method: 'POST' }),
  listDeployments: (params?: { serviceName?: string; environment?: string; limit?: number }) => {
    const sp = new URLSearchParams();
    if (params?.serviceName) sp.set('serviceName', params.serviceName);
    if (params?.environment) sp.set('environment', params.environment);
    if (params?.limit !== undefined) sp.set('limit', String(params.limit));
    const qs = sp.toString();
    return request<DeploymentMarkerItem[]>(`/releases/deployments${qs ? `?${qs}` : ''}`);
  },
  createDeployment: (body: DeploymentMarkerPayload) =>
    request<DeploymentMarkerItem>('/releases/deployments', { method: 'POST', body: JSON.stringify(body) }),
  analyzeDeploymentRegression: (id: string, windowMinutes = 30) =>
    request<DeploymentRegressionItem>(
      `/releases/deployments/${encodeURIComponent(id)}/regression?windowMinutes=${windowMinutes}`,
    ),
};
