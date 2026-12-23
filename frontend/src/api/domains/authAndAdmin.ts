import { request } from '../core/httpClient';
import type {
  AdminSession,
  AgentConfig,
  AgentInstanceItem,
  ApiKeySummary,
  ApplicationItem,
  AuditPageItem,
  AuthProvidersResponse,
  CreateApiKeyResponse,
  CreatedScimTokenResponse,
  EnvironmentItem,
  SamlIdpItem,
  SamlIdpPayload,
  ScimTokenItem,
  UserSummaryItem,
} from '../types';

export const authAndAdminApi = {
  getAuthProviders: () => request<AuthProvidersResponse>('/auth/providers'),
  login: (username: string, password: string) =>
    request<AdminSession>('/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    }),
  logout: () => request<void>('/auth/logout', { method: 'POST' }),
  me: () => request<AdminSession>('/auth/me'),

  listUsers: () => request<UserSummaryItem[]>('/users'),
  createUser: (body: {
    username: string;
    email?: string;
    displayName?: string;
    password?: string;
    authProvider?: string;
    roles: string[];
    applicationIds?: string[];
  }) =>
    request<UserSummaryItem>('/users', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  updateUserRoles: (userId: string, roles: string[]) =>
    request<UserSummaryItem>(`/users/${userId}/roles`, {
      method: 'PUT',
      body: JSON.stringify({ roles }),
    }),
  disableUser: (userId: string) =>
    request<UserSummaryItem>(`/users/${userId}/disable`, { method: 'POST' }),
  enableUser: (userId: string) =>
    request<UserSummaryItem>(`/users/${userId}/enable`, { method: 'POST' }),
  updateUserApplications: (userId: string, applicationIds: string[]) =>
    request<UserSummaryItem>(`/users/${userId}/applications`, {
      method: 'PUT',
      body: JSON.stringify({ applicationIds }),
    }),

  listEnvironments: () => request<EnvironmentItem[]>('/environments'),
  createEnvironment: (name: string) =>
    request<EnvironmentItem>('/environments', {
      method: 'POST',
      body: JSON.stringify({ name }),
    }),

  listApplications: (params?: { environment?: string; includeArchived?: boolean }) => {
    const qs = new URLSearchParams();
    if (params?.environment) qs.set('environment', params.environment);
    if (params?.includeArchived) qs.set('includeArchived', 'true');
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<ApplicationItem[]>(`/applications${suffix}`);
  },
  getApplication: (id: string) => request<ApplicationItem>(`/applications/${id}`),
  registerApplication: (body: {
    name: string;
    serviceName: string;
    language: string;
    environment?: string;
    description?: string;
  }) =>
    request<ApplicationItem>('/applications', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  updateApplication: (id: string, body: { name?: string; description?: string }) =>
    request<ApplicationItem>(`/applications/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(body),
    }),
  archiveApplication: (id: string) =>
    request<void>(`/applications/${id}`, { method: 'DELETE' }),
  associateEnvironment: (id: string, environmentName: string) =>
    request<ApplicationItem>(`/applications/${id}/environments`, {
      method: 'POST',
      body: JSON.stringify({ environmentName }),
    }),

  listApiKeys: (appId: string) =>
    request<ApiKeySummary[]>(`/applications/${appId}/api-keys`),
  createApiKey: (appId: string, body: { label: string; environmentName?: string }) =>
    request<CreateApiKeyResponse>(`/applications/${appId}/api-keys`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  revokeApiKey: (keyId: string) =>
    request<void>(`/api-keys/${keyId}/revoke`, { method: 'POST' }),

  listAgents: (appId: string, environment?: string) => {
    const qs = environment ? `?environment=${encodeURIComponent(environment)}` : '';
    return request<AgentInstanceItem[]>(`/applications/${appId}/agents${qs}`);
  },
  getAgentConfig: (appId: string, environment: string) =>
    request<AgentConfig>(`/applications/${appId}/environments/${encodeURIComponent(environment)}/config`),
  updateAgentConfig: (
    appId: string,
    environment: string,
    body: {
      samplingRate: number;
      slowRequestThresholdMs: number;
      captureSqlParameters: boolean;
      urlNormalizationRules: string[];
    }
  ) =>
    request<AgentConfig>(`/applications/${appId}/environments/${encodeURIComponent(environment)}/config`, {
      method: 'PUT',
      body: JSON.stringify(body),
    }),

  listSamlProviders: () => request<SamlIdpItem[]>('/identity/saml/providers'),
  createSamlProvider: (body: SamlIdpPayload) =>
    request<SamlIdpItem>('/identity/saml/providers', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  updateSamlProvider: (id: string, body: Partial<SamlIdpPayload>) =>
    request<SamlIdpItem>(`/identity/saml/providers/${id}`, {
      method: 'PUT',
      body: JSON.stringify(body),
    }),
  rotateSamlCertificate: (id: string, newSigningCertPem: string, keepPreviousAsSecondary: boolean) =>
    request<SamlIdpItem>(`/identity/saml/providers/${id}/rotate-certificate`, {
      method: 'POST',
      body: JSON.stringify({ newSigningCertPem, keepPreviousAsSecondary }),
    }),
  deleteSamlProvider: (id: string) =>
    request<void>(`/identity/saml/providers/${id}`, { method: 'DELETE' }),

  listScimTokens: () => request<ScimTokenItem[]>('/identity/scim/tokens'),
  createScimToken: (body: { name: string; expiresInDays?: number }) =>
    request<CreatedScimTokenResponse>('/identity/scim/tokens', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  rotateScimToken: (tokenId: string) =>
    request<CreatedScimTokenResponse>(`/identity/scim/tokens/${tokenId}/rotate`, {
      method: 'POST',
    }),
  revokeScimToken: (tokenId: string) =>
    request<ScimTokenItem>(`/identity/scim/tokens/${tokenId}/revoke`, {
      method: 'POST',
    }),

  listAuditEvents: (params?: {
    from?: string;
    to?: string;
    action?: string;
    actor?: string;
    resourceType?: string;
    resourceId?: string;
    outcome?: string;
    q?: string;
    page?: number;
    size?: number;
    sort?: 'asc' | 'desc';
  }) => {
    const sp = new URLSearchParams();
    if (params?.from) sp.set('from', params.from);
    if (params?.to) sp.set('to', params.to);
    if (params?.action) sp.set('action', params.action);
    if (params?.actor) sp.set('actor', params.actor);
    if (params?.resourceType) sp.set('resourceType', params.resourceType);
    if (params?.resourceId) sp.set('resourceId', params.resourceId);
    if (params?.outcome) sp.set('outcome', params.outcome);
    if (params?.q) sp.set('q', params.q);
    if (params?.page !== undefined) sp.set('page', String(params.page));
    if (params?.size !== undefined) sp.set('size', String(params.size));
    if (params?.sort) sp.set('sort', params.sort);
    const qs = sp.toString();
    return request<AuditPageItem>(`/audit${qs ? `?${qs}` : ''}`);
  },
};
