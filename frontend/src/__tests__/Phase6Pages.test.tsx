import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { App } from '../App';
import { apiClient } from '../api/client';

vi.mock('react-grid-layout', () => ({
  ResponsiveGridLayout: ({ children }: { children: React.ReactNode }) => (
    <div data-testid="mock-grid-layout">{children}</div>
  ),
  useContainerWidth: () => ({
    width: 1200,
    containerRef: { current: null },
    mounted: true,
  }),
}));

vi.mock('../components/UPlotTimeSeriesChart', () => ({
  UPlotTimeSeriesChart: () => <div data-testid="mock-uplot-chart" />,
}));

vi.mock('cytoscape', () => {
  const mockElements = {
    removeClass: vi.fn(),
    addClass: vi.fn(),
    remove: vi.fn(),
  };
  const mockCy = {
    on: vi.fn(),
    destroy: vi.fn(),
    fit: vi.fn(),
    zoom: vi.fn(() => 1),
    elements: vi.fn(() => mockElements),
    $: vi.fn(() => ({ addClass: vi.fn() })),
    layout: vi.fn(() => ({ run: vi.fn() })),
  };
  return {
    default: vi.fn(() => mockCy),
  };
});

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
      fetchTelemetryServices: vi.fn(),
      fetchTelemetryServiceTimeSeries: vi.fn(),
      fetchTelemetryTraces: vi.fn(),
      fetchTelemetryTraceDetail: vi.fn(),
      fetchTelemetryErrors: vi.fn(),
      fetchTelemetryErrorDetail: vi.fn(),
      fetchTopology: vi.fn(),
      fetchTopologyTraces: vi.fn(),
      fetchQueryBuilderMetadata: vi.fn(),
      executeQueryBuilder: vi.fn(),
      listDashboards: vi.fn(),
      getDashboard: vi.fn(),
      createDashboard: vi.fn(),
      updateDashboard: vi.fn(),
      deleteDashboard: vi.fn(),
      duplicateDashboard: vi.fn(),
    },
  };
});

const SAMPLE_TOPOLOGY = {
  nodes: [
    {
      id: 'svcA',
      label: 'svcA',
      nodeType: 'SERVICE' as const,
      environment: 'prod',
      requestCount: 1200,
      rpm: 20,
      avgLatencyMs: 42.5,
      p95LatencyMs: 110.2,
      errorCount: 6,
      errorRate: 0.005,
      health: 'HEALTHY' as const,
    },
    {
      id: 'orders_db',
      label: 'orders_db',
      nodeType: 'DATABASE' as const,
      environment: 'prod',
      requestCount: 900,
      rpm: 15,
      avgLatencyMs: 12.1,
      p95LatencyMs: 35.0,
      errorCount: 0,
      errorRate: 0,
      health: 'HEALTHY' as const,
    },
  ],
  edges: [
    {
      id: 'svcA->orders_db::DATABASE',
      source: 'svcA',
      target: 'orders_db',
      environment: 'prod',
      dependencyType: 'DATABASE' as const,
      protocol: 'postgresql',
      requestCount: 900,
      rpm: 15,
      avgLatencyMs: 12.1,
      p95LatencyMs: 35.0,
      errorCount: 0,
      errorRate: 0,
      health: 'HEALTHY' as const,
    },
  ],
  healthThresholds: 'ERROR >= 5% or P95 >= 2000ms; DEGRADED >= 1% or P95 >= 500ms',
  sampling: null,
};

const SAMPLE_METADATA = {
  dataSources: [
    {
      id: 'SERVICE_RED' as const,
      label: 'Service RED Metrics',
      description: 'Service throughput, error rate, and latency percentiles.',
      dimensions: ['service_name', 'environment'],
    metrics: [
      { id: 'request_count', label: 'Request Count', unit: 'count', allowedAggregations: ['SUM', 'AVG'] as const },
      { id: 'p95_duration_ms', label: 'P95 Latency', unit: 'ms', allowedAggregations: ['P95', 'AVG'] as const },
    ],
    },
  ],
  environments: ['prod'],
  services: ['svcA'],
};

describe('Phase 6 — Topology & Custom Dashboards', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.history.pushState({}, '', '/');
    vi.mocked(apiClient.me).mockResolvedValue({ username: 'admin', authenticated: true });
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'e1', name: 'prod', createdAt: '2026-12-16T00:00:00Z' },
    ]);
    vi.mocked(apiClient.listApplications).mockResolvedValue([]);
  });

  it('renders Service Topology map, KPI cards, and handles empty state', async () => {
    window.history.pushState({}, '', '/topology');
    vi.mocked(apiClient.fetchTopology).mockResolvedValueOnce(SAMPLE_TOPOLOGY);

    render(<App />);

    await waitFor(() => {
      expect(screen.getByText('Telemetry-derived service, database, cache, and external dependency map')).toBeInTheDocument();
      expect(screen.getByTestId('topology-graph-canvas')).toBeInTheDocument();
      expect(screen.getByText('Dependency Graph (Cytoscape.js)')).toBeInTheDocument();
      expect(screen.getByText('Degraded / Error Nodes')).toBeInTheDocument();
    });
    expect(apiClient.fetchTopology).toHaveBeenCalledTimes(1);
  });

  it('shows empty state on Service Topology when no nodes or edges are returned', async () => {
    window.history.pushState({}, '', '/topology');
    vi.mocked(apiClient.fetchTopology).mockResolvedValue({
      nodes: [],
      edges: [],
      healthThresholds: 'ERROR >= 5% or P95 >= 2000ms; DEGRADED >= 1% or P95 >= 500ms',
      sampling: null,
    });

    render(<App />);

    await waitFor(() => {
      expect(screen.getByText(/no topology nodes or edges discovered/i)).toBeInTheDocument();
    });
  });

  it('renders Custom Dashboards list and creates a new dashboard', async () => {
    window.history.pushState({}, '', '/dashboards');
    const createdDashboard = {
      id: 'dash-1',
      name: 'SLO Overview',
      description: 'Core service health',
      visibility: 'TENANT' as const,
      ownerUsername: 'admin',
      isOwner: true,
      config: {
        defaultTimeRange: '24h',
        panels: [],
      },
      createdAt: '2026-12-16T00:00:00Z',
      updatedAt: '2026-12-16T00:00:00Z',
    };

    vi.mocked(apiClient.listDashboards).mockResolvedValue([]);
    vi.mocked(apiClient.fetchQueryBuilderMetadata).mockResolvedValue(SAMPLE_METADATA as any);
    vi.mocked(apiClient.createDashboard).mockResolvedValue(createdDashboard as any);
    vi.mocked(apiClient.getDashboard).mockResolvedValue(createdDashboard as any);

    render(<App />);

    await waitFor(() => {
      expect(screen.getAllByText('Custom Dashboards').length).toBeGreaterThan(0);
      expect(screen.getByText(/no dashboards created yet/i)).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: /new dashboard/i }));
    const nameInput = await screen.findByPlaceholderText('Production Service Overview');
    fireEvent.change(nameInput, { target: { value: 'SLO Overview' } });
    fireEvent.click(screen.getByRole('button', { name: 'OK' }));

    await waitFor(() => {
      expect(apiClient.createDashboard).toHaveBeenCalledTimes(1);
    });
  }, 15000);

  it('previews a Safe Query Builder panel, adds it to dashboard, and saves', async () => {
    window.history.pushState({}, '', '/dashboards/dash-1');
    const existingDashboard = {
      id: 'dash-1',
      name: 'SLO Overview',
      description: 'Core service health',
      visibility: 'TENANT' as const,
      ownerUsername: 'admin',
      isOwner: true,
      config: {
        defaultTimeRange: '24h',
        panels: [],
      },
      createdAt: '2026-12-16T00:00:00Z',
      updatedAt: '2026-12-16T00:00:00Z',
    };

    vi.mocked(apiClient.fetchQueryBuilderMetadata).mockResolvedValue(SAMPLE_METADATA as any);
    vi.mocked(apiClient.getDashboard).mockResolvedValue(existingDashboard as any);
    vi.mocked(apiClient.executeQueryBuilder).mockResolvedValue({
      dataSource: 'SERVICE_RED',
      metric: 'request_count',
      aggregation: 'SUM',
      unit: 'count',
      resolutionUsed: '1m',
      explanation: 'Safe parameterized ClickHouse query on SERVICE_RED',
      executionMs: 12,
      series: [{ name: 'svcA', timestamps: ['2026-12-16T10:00:00Z'], values: [1200] }],
      rows: [{ label: 'svcA', value: 1200 }],
      scalarValue: 1200,
    } as any);
    vi.mocked(apiClient.updateDashboard).mockResolvedValue({
      ...existingDashboard,
      config: {
        defaultTimeRange: '24h',
        panels: [
          {
            id: 'panel-1',
            title: 'New Telemetry Panel',
            type: 'LINE',
            x: 0,
            y: 0,
            w: 6,
            h: 4,
            query: {
              dataSource: 'SERVICE_RED',
              metric: 'request_count',
              aggregation: 'SUM',
              groupBy: ['service_name', 'time'],
              filters: [],
              limit: 20,
            },
          },
        ],
      },
    } as any);

    render(<App />);

    await waitFor(() => {
      expect(screen.getByText('SLO Overview')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /add panel/i })).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: /add panel/i }));
    const runPreviewBtn = await screen.findByRole('button', { name: /run preview/i });
    fireEvent.click(runPreviewBtn);

    await waitFor(() => {
      expect(apiClient.executeQueryBuilder).toHaveBeenCalled();
      expect(screen.getByText(/Safe parameterized ClickHouse query/i)).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole('button', { name: /save panel/i }));
    await waitFor(() => {
      expect(screen.getByRole('button', { name: /save dashboard/i })).toBeEnabled();
    });

    fireEvent.click(screen.getByRole('button', { name: /save dashboard/i }));
    await waitFor(() => {
      expect(apiClient.updateDashboard).toHaveBeenCalledTimes(1);
    });
  }, 30000);
});
