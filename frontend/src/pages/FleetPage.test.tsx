import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { FleetPage } from './FleetPage';
import { apiClient } from '../api/client';

vi.mock('../api/client', () => ({
  apiClient: {
    listFleetAgents: vi.fn(),
    getFleetAgent: vi.fn(),
    updateFleetAgentConfig: vi.fn(),
    listFleetRollouts: vi.fn(),
    getFleetRollout: vi.fn(),
    createFleetRollout: vi.fn(),
    startFleetRollout: vi.fn(),
    pauseFleetRollout: vi.fn(),
    resumeFleetRollout: vi.fn(),
    cancelFleetRollout: vi.fn(),
    rollbackFleetRollout: vi.fn(),
  },
}));

const renderPage = (permissions?: string[]) => {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <FleetPage permissions={permissions} />
    </QueryClientProvider>,
  );
};

describe('FleetPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    (apiClient.listFleetRollouts as ReturnType<typeof vi.fn>).mockResolvedValue([]);
    (apiClient.listFleetAgents as ReturnType<typeof vi.fn>).mockResolvedValue({
      overview: {
        totalAgents: 2,
        onlineAgents: 1,
        staleAgents: 0,
        offlineAgents: 1,
        configFailures: 1,
        byType: { JAVA_AGENT: 1, OTEL_SUPERVISOR: 1 },
        byProtocol: { HTTP_ETAG: 1, OPAMP: 1 },
      },
      agents: [
        {
          id: 'java-1',
          instanceUid: 'jvm-inst-1',
          agentName: 'Orders App (jvm-inst-1)',
          agentType: 'JAVA_AGENT',
          protocol: 'HTTP_ETAG',
          applicationName: 'Orders App',
          environmentName: 'prod',
          agentVersion: '0.1.0',
          connectionStatus: 'ONLINE',
          healthStatus: 'HEALTHY',
          configStatus: 'APPLIED',
          lastSeenAt: '2026-12-18T10:00:00Z',
          registeredAt: '2026-12-18T09:00:00Z',
        },
        {
          id: 'opamp-1',
          instanceUid: '01945000-0000-7000-8000-000000000001',
          agentName: 'edge-collector-1',
          agentType: 'OTEL_SUPERVISOR',
          protocol: 'OPAMP',
          serviceIdentity: 'otelcol-contrib',
          environmentName: 'prod',
          agentVersion: '0.167.0',
          connectionStatus: 'OFFLINE',
          healthStatus: 'UNHEALTHY',
          configStatus: 'FAILED',
          lastConfigError: 'invalid receiver yaml',
          lastSeenAt: '2026-12-18T09:50:00Z',
          registeredAt: '2026-12-18T09:00:00Z',
        },
      ],
    });
    (apiClient.getFleetAgent as ReturnType<typeof vi.fn>).mockResolvedValue({
      id: 'opamp-1',
      instanceUid: '01945000-0000-7000-8000-000000000001',
      agentName: 'edge-collector-1',
      agentType: 'OTEL_SUPERVISOR',
      protocol: 'OPAMP',
      serviceIdentity: 'otelcol-contrib',
      environmentName: 'prod',
      hostName: 'node-1',
      agentVersion: '0.167.0',
      runtimePlatform: 'linux/amd64',
      connectionStatus: 'OFFLINE',
      healthStatus: 'UNHEALTHY',
      configStatus: 'FAILED',
      lastConfigError: 'invalid receiver yaml',
      desiredConfigHash: 'hash-new',
      effectiveConfigHash: 'hash-old',
      desiredConfigYaml: 'receivers:\n  otlp: {}',
      capabilities: { acceptsRemoteConfig: true, reportsHealth: true },
      lastSeenAt: '2026-12-18T09:50:00Z',
      registeredAt: '2026-12-18T09:00:00Z',
      updatedAt: '2026-12-18T09:55:00Z',
    });
  });

  it('renders overview metrics and unified Java + OpAMP inventory', async () => {
    renderPage(['APPLICATION_READ', 'AGENT_CONFIG_MANAGE']);
    expect(await screen.findByText('Orders App (jvm-inst-1)')).toBeInTheDocument();
    expect(screen.getByText('edge-collector-1')).toBeInTheDocument();
    expect(screen.getByText('Total Agents')).toBeInTheDocument();
    expect(screen.getByText('Config Failures')).toBeInTheDocument();
  });

  it('opens agent details with config error and respects read-only permissions', async () => {
    renderPage(['APPLICATION_READ']);
    const row = await screen.findByText('edge-collector-1');
    fireEvent.click(row);

    await waitFor(() => {
      expect(screen.getByText('Configuration Application Failed')).toBeInTheDocument();
    });
    expect(screen.getByText('invalid receiver yaml')).toBeInTheDocument();
    expect(screen.getByText('Read-Only')).toBeInTheDocument();
  });
});
