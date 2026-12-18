import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { App } from '../App';
import { apiClient } from '../api/client';

vi.mock('../api/client', async () => {
  const actual = await vi.importActual<typeof import('../api/client')>('../api/client');
  return {
    ...actual,
    apiClient: {
      me: vi.fn(),
      login: vi.fn(),
      logout: vi.fn(),
      listEnvironments: vi.fn(),
      createEnvironment: vi.fn(),
      listApplications: vi.fn(),
      getApplication: vi.fn(),
      registerApplication: vi.fn(),
      updateApplication: vi.fn(),
      archiveApplication: vi.fn(),
      associateEnvironment: vi.fn(),
      listApiKeys: vi.fn(),
      createApiKey: vi.fn(),
      revokeApiKey: vi.fn(),
      listAgents: vi.fn(),
      getAgentConfig: vi.fn(),
      updateAgentConfig: vi.fn(),
    },
  };
});

describe('PulseTrace Frontend Console (M5)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.history.pushState({}, '', '/applications');
  });

  it('shows login page when unauthenticated and signs in', async () => {
    vi.mocked(apiClient.me).mockRejectedValueOnce({ status: 401, code: 'UNAUTHORIZED', message: 'Auth required' });
    vi.mocked(apiClient.login).mockResolvedValueOnce({ username: 'admin', authenticated: true });
    vi.mocked(apiClient.me).mockResolvedValue({ username: 'admin', authenticated: true });
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([{ id: 'e1', name: 'default', createdAt: '2026-12-16T00:00:00Z' }]);
    vi.mocked(apiClient.listApplications).mockResolvedValue([]);

    render(<App />);

    await waitFor(() => expect(screen.getByText(/Sign in with your administrator credentials/i)).toBeInTheDocument());

    fireEvent.change(screen.getByPlaceholderText('admin'), { target: { value: 'admin' } });
    fireEvent.change(screen.getByPlaceholderText('Enter password'), { target: { value: 'secret' } });
    fireEvent.click(screen.getByRole('button', { name: /Sign In/i }));

    await waitFor(() => expect(apiClient.login).toHaveBeenCalledWith('admin', 'secret'));
  });

  it('renders four first-class observability sections and applications table', async () => {
    vi.mocked(apiClient.me).mockResolvedValue({ username: 'admin', authenticated: true });
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([{ id: 'e1', name: 'default', createdAt: '2026-12-16T00:00:00Z' }]);
    vi.mocked(apiClient.listApplications).mockResolvedValue([
      {
        id: 'app-1',
        tenantId: 't1',
        name: 'Orders API',
        serviceName: 'orders-api',
        language: 'java',
        status: 'ACTIVE',
        environments: ['default'],
        createdAt: '2026-12-16T00:00:00Z',
        updatedAt: '2026-12-16T00:00:00Z',
      },
    ]);

    render(<App />);

    await waitFor(() => expect(screen.getByText('Orders API')).toBeInTheDocument());
    expect(screen.getByText('Service Inventory')).toBeInTheDocument();
    expect(screen.getByText('Trace Investigation')).toBeInTheDocument();
    expect(screen.getByText('Error Investigation')).toBeInTheDocument();
    expect(screen.getByText('JVM & Pool Diagnostics')).toBeInTheDocument();
    expect(screen.getByText('Signed in as admin')).toBeInTheDocument();
  });

  it('renders application detail with API keys, agents, and central config', async () => {
    window.history.pushState({}, '', '/applications/app-1');
    vi.mocked(apiClient.me).mockResolvedValue({ username: 'admin', authenticated: true });
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([{ id: 'e1', name: 'default', createdAt: '2026-12-16T00:00:00Z' }]);
    vi.mocked(apiClient.getApplication).mockResolvedValue({
      id: 'app-1',
      tenantId: 't1',
      name: 'Orders API',
      serviceName: 'orders-api',
      language: 'java',
      status: 'ACTIVE',
      environments: ['default'],
      createdAt: '2026-12-16T00:00:00Z',
      updatedAt: '2026-12-16T00:00:00Z',
    });
    vi.mocked(apiClient.listApiKeys).mockResolvedValue([
      { id: 'k1', label: 'prod', keyPrefix: 'pt_12345678', environmentName: 'default', status: 'ACTIVE', createdAt: '2026-12-16T00:00:00Z' },
    ]);
    vi.mocked(apiClient.listAgents).mockResolvedValue([
      {
        id: 'ag1',
        instanceId: 'inst-1',
        environmentName: 'default',
        hostName: 'node-1',
        agentVersion: '2.34.0',
        runtimeVersion: '21.0.13',
        status: 'ONLINE',
        lastHeartbeatAt: '2026-12-16T00:00:00Z',
        registeredAt: '2026-12-16T00:00:00Z',
      },
    ]);
    vi.mocked(apiClient.getAgentConfig).mockResolvedValue({
      versionEtag: 'abc123def456',
      samplingRate: 0.5,
      slowRequestThresholdMs: 300,
      captureSqlParameters: false,
      urlNormalizationRules: ['/api/orders/*'],
    });

    render(<App />);

    await waitFor(() => expect(screen.getByText('Orders API')).toBeInTheDocument());
    expect(screen.getByText('pt_12345678...')).toBeInTheDocument();
    expect(screen.getByText('Agent Instances (1)')).toBeInTheDocument();
    expect(screen.getByText('Central Configuration')).toBeInTheDocument();
  });
});
