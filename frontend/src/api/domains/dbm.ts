import { request } from '../core/httpClient';
import type {
  CreateDbTargetPayload,
  DbConnectionTestResult,
  DbLockAndWaitInvestigationResponse,
  DbTargetItem,
  DbmOverviewItem,
  DbmQuerySummaryItem,
  DbmSessionItem,
  SafeExplainResponse,
  TraceToSqlCorrelationResponse,
  UpdateDbTargetPayload,
} from '../types';

export const dbmApi = {
  listDbTargets: () => request<DbTargetItem[]>('/dbm/targets'),
  createDbTarget: (payload: CreateDbTargetPayload) =>
    request<DbTargetItem>('/dbm/targets', { method: 'POST', body: JSON.stringify(payload) }),
  updateDbTarget: (id: string, payload: UpdateDbTargetPayload) =>
    request<DbTargetItem>(`/dbm/targets/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  deleteDbTarget: (id: string) =>
    request<void>(`/dbm/targets/${id}`, { method: 'DELETE' }),
  testDbTarget: (id: string) =>
    request<DbConnectionTestResult>(`/dbm/targets/${id}/test`, { method: 'POST' }),
  scrapeDbTargetNow: (id: string) =>
    request<DbTargetItem>(`/dbm/targets/${id}/scrape`, { method: 'POST' }),
  getDbOverview: (id: string, params?: { engine?: string; from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.engine) sp.set('engine', params.engine);
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<DbmOverviewItem>(`/dbm/targets/${id}/overview${qs ? `?${qs}` : ''}`);
  },
  getDbQueries: (id: string, params?: { from?: string; to?: string; limit?: number }) => {
    const sp = new URLSearchParams();
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    if (params?.limit) sp.set('limit', String(params.limit));
    const qs = sp.toString();
    return request<DbmQuerySummaryItem[]>(`/dbm/targets/${id}/queries${qs ? `?${qs}` : ''}`);
  },
  getDbSessions: (id: string, params?: { from?: string; to?: string; limit?: number }) => {
    const sp = new URLSearchParams();
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    if (params?.limit) sp.set('limit', String(params.limit));
    const qs = sp.toString();
    return request<DbmSessionItem[]>(`/dbm/targets/${id}/sessions${qs ? `?${qs}` : ''}`);
  },
  getDbLocksAndWaits: (id: string, params?: { from?: string; to?: string }) => {
    const sp = new URLSearchParams();
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    const qs = sp.toString();
    return request<DbLockAndWaitInvestigationResponse>(
      `/dbm/investigation/targets/${id}/locks-and-waits${qs ? `?${qs}` : ''}`,
    );
  },
  getDbTraceLinks: (id: string, params: { queryId?: string; normalizedSql?: string }) => {
    const sp = new URLSearchParams();
    if (params.queryId) sp.set('queryId', params.queryId);
    if (params.normalizedSql) sp.set('normalizedSql', params.normalizedSql);
    return request<TraceToSqlCorrelationResponse>(
      `/dbm/investigation/targets/${id}/trace-links?${sp.toString()}`,
    );
  },
  setDbExplainOptIn: (id: string, enabled: boolean) =>
    request<{ targetId: string; explainOptIn: boolean }>(`/dbm/investigation/targets/${id}/explain-opt-in`, {
      method: 'PATCH',
      body: JSON.stringify({ enabled }),
    }),
  runDbSafeExplain: (id: string, sql: string) =>
    request<SafeExplainResponse>(`/dbm/investigation/targets/${id}/explain`, {
      method: 'POST',
      body: JSON.stringify({ sql }),
    }),
};
