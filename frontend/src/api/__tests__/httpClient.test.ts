import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiClient, buildQueryString, getCookie, request } from '../index';

describe('httpClient & Modular API Architecture', () => {
  const fetchMock = vi.fn();

  beforeEach(() => {
    vi.stubGlobal('fetch', fetchMock);
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/';
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.resetAllMocks();
  });

  it('uses /api/v1 base URL, credentials: include, and omits XSRF on GET', async () => {
    document.cookie = 'XSRF-TOKEN=csrf-secret-123; path=/';
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ authenticated: true, username: 'admin', permissions: [] }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );

    const session = await apiClient.me();
    expect(session.authenticated).toBe(true);
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/auth/me',
      expect.objectContaining({
        credentials: 'include',
        headers: expect.not.objectContaining({ 'X-XSRF-TOKEN': 'csrf-secret-123' }),
      }),
    );
  });

  it('attaches decoded X-XSRF-TOKEN header on mutating POST/PUT/DELETE requests', async () => {
    document.cookie = 'XSRF-TOKEN=tok%2Bval%3D1; path=/';
    expect(getCookie('XSRF-TOKEN')).toBe('tok+val=1');

    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    await apiClient.logout();

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/auth/logout',
      expect.objectContaining({
        method: 'POST',
        credentials: 'include',
        headers: expect.objectContaining({
          'Content-Type': 'application/json',
          'X-XSRF-TOKEN': 'tok+val=1',
        }),
      }),
    );
  });

  it('normalizes JSON ApiErrorPayload and non-JSON error responses', async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          status: 400,
          code: 'VALIDATION_ERROR',
          message: 'Invalid rule',
          fieldErrors: [{ field: 'name', message: 'must not be blank' }],
        }),
        { status: 400, headers: { 'Content-Type': 'application/json' } },
      ),
    );

    await expect(request('/alerts/rules', { method: 'POST', body: '{}' })).rejects.toEqual({
      status: 400,
      code: 'VALIDATION_ERROR',
      message: 'Invalid rule',
      fieldErrors: [{ field: 'name', message: 'must not be blank' }],
    });

    fetchMock.mockResolvedValueOnce(new Response('Bad Gateway', { status: 502 }));
    await expect(request('/telemetry/services')).rejects.toEqual({
      status: 502,
      code: 'HTTP_ERROR',
      message: 'Request failed with status 502',
    });
  });

  it('forwards AbortSignal for request cancellation', async () => {
    const controller = new AbortController();
    fetchMock.mockImplementationOnce((_url: string, init?: RequestInit) => {
      expect(init?.signal).toBe(controller.signal);
      return Promise.reject(new DOMException('Aborted', 'AbortError'));
    });

    await expect(request('/telemetry/traces', { signal: controller.signal })).rejects.toThrow('Aborted');
  });

  it('serializes query parameters cleanly via buildQueryString', () => {
    expect(buildQueryString()).toBe('');
    expect(
      buildQueryString({
        serviceName: 'orders-api',
        limit: 50,
        includeArchived: false,
        empty: '',
        missing: undefined,
        nil: null,
      }),
    ).toBe('?serviceName=orders-api&limit=50&includeArchived=false');
  });

  it('preserves backward-compatible apiClient domain methods', async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify([]), { status: 200, headers: { 'Content-Type': 'application/json' } }),
    );
    await apiClient.listDbTargets();
    expect(fetchMock).toHaveBeenCalledWith('/api/v1/dbm/targets', expect.any(Object));

    expect(typeof apiClient.fetchTelemetryServices).toBe('function');
    expect(typeof apiClient.listAlertRules).toBe('function');
    expect(typeof apiClient.listFleetRollouts).toBe('function');
    expect(typeof apiClient.listSamlProviders).toBe('function');
    expect(typeof apiClient.listAuditEvents).toBe('function');
  });
});
