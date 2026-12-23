import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ServicesPage } from '../pages/ServicesPage';
import { ServiceDetailPage } from '../pages/ServiceDetailPage';
import { TopologyPage } from '../pages/TopologyPage';
import { ThemeProvider } from '../theme/ThemeProvider';
import { GlobalContextProvider } from '../context/GlobalContext';
import { classifyServiceHealth } from '../utils/serviceHealth';
import { apiClient } from '../api/client';

vi.mock('../api/client', () => ({
  apiClient: {
    listEnvironments: vi.fn(),
    fetchTelemetryServices: vi.fn(),
    fetchTelemetryServiceTimeSeries: vi.fn(),
    listDeployments: vi.fn(),
    fetchTopology: vi.fn(),
    fetchTopologyTraces: vi.fn(),
    fetchTelemetryErrors: vi.fn(),
  },
}));

function renderWithRouter(initialUrl: string, element: React.ReactNode, path = '*') {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <ThemeProvider>
      <QueryClientProvider client={qc}>
        <MemoryRouter initialEntries={[initialUrl]}>
          <GlobalContextProvider>
            <Routes>
              <Route path={path} element={element} />
              <Route path="/services/:serviceName" element={<ServiceDetailPage />} />
            </Routes>
          </GlobalContextProvider>
        </MemoryRouter>
      </QueryClientProvider>
    </ThemeProvider>,
  );
}

describe('UI-3A — Service Hub, Service Detail & Topology', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'env-1', name: 'prod', createdAt: '2026-12-23T00:00:00Z' },
    ]);
    vi.mocked(apiClient.fetchTelemetryServices).mockResolvedValue([
      {
        serviceName: 'checkout-service',
        environment: 'prod',
        requestCount: 1200,
        errorCount: 72,
        errorRate: 6.0,
        avgLatencyMs: 42.0,
        p95LatencyMs: 185.0,
        throughputSeries: [20, 30],
      },
      {
        serviceName: 'idle-worker',
        environment: 'prod',
        requestCount: 0,
        errorCount: 0,
        errorRate: 0,
        avgLatencyMs: 0,
        p95LatencyMs: 0,
        throughputSeries: [],
      },
    ]);
    vi.mocked(apiClient.fetchTelemetryServiceTimeSeries).mockResolvedValue({
      serviceName: 'checkout-service',
      environment: 'prod',
      bucketSeconds: 60,
      points: [
        {
          timestamp: '2026-12-23T14:00:00Z',
          requestCount: 300,
          errorCount: 18,
          errorRate: 6.0,
          avgLatencyMs: 42.0,
          p95LatencyMs: 185.0,
        },
      ],
      dayBeforePoints: [],
    });
    vi.mocked(apiClient.listDeployments).mockResolvedValue([]);
    vi.mocked(apiClient.fetchTelemetryErrors).mockResolvedValue({ items: [], limit: 5, offset: 0 });
    vi.mocked(apiClient.fetchTopology).mockResolvedValue({
      nodes: [
        {
          id: 'api-gateway',
          label: 'api-gateway',
          nodeType: 'SERVICE',
          environment: 'prod',
          requestCount: 2000,
          errorCount: 2,
          errorRate: 0.1,
          rpm: 33.3,
          avgLatencyMs: 15.0,
          p95LatencyMs: 40.0,
          health: 'HEALTHY',
        },
        {
          id: 'checkout-service',
          label: 'checkout-service',
          nodeType: 'SERVICE',
          environment: 'prod',
          requestCount: 1200,
          errorCount: 72,
          errorRate: 6.0,
          rpm: 20.0,
          avgLatencyMs: 42.0,
          p95LatencyMs: 185.0,
          health: 'ERROR',
        },
      ],
      edges: [
        {
          id: 'e1',
          source: 'api-gateway',
          target: 'checkout-service',
          environment: 'prod',
          dependencyType: 'SERVICE',
          protocol: 'HTTP',
          requestCount: 1200,
          errorCount: 72,
          errorRate: 6.0,
          rpm: 20.0,
          avgLatencyMs: 42.0,
          p95LatencyMs: 185.0,
          health: 'ERROR',
        },
      ],
      healthThresholds: 'errorRate >= 5% ERROR',
    });
    vi.mocked(apiClient.fetchTopologyTraces).mockResolvedValue([]);
  });

  it('classifies service health accurately without treating zero traffic as healthy', () => {
    expect(classifyServiceHealth({ requestCount: 0, errorRate: 0, p95LatencyMs: 0 }).level).toBe('NO_DATA');
    expect(classifyServiceHealth({ requestCount: 100, errorRate: 6.0, p95LatencyMs: 100 }).level).toBe('CRITICAL');
    expect(classifyServiceHealth({ requestCount: 100, errorRate: 1.5, p95LatencyMs: 100 }).level).toBe('DEGRADED');
    expect(classifyServiceHealth({ requestCount: 100, errorRate: 0.2, p95LatencyMs: 120 }).level).toBe('HEALTHY');
  });

  it('renders ServicesPage health badges and navigates to dedicated ServiceDetailPage', async () => {
    renderWithRouter('/services?env=prod', <ServicesPage />, '/services');

    expect(await screen.findByText('Critical')).toBeInTheDocument();
    expect(screen.getByText('No Data')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'checkout-service' }));
    expect(await screen.findByText('Golden Signal Trends')).toBeInTheDocument();
    expect(await screen.findByText('P50/P99 not exposed by summary DTO')).toBeInTheDocument();
    expect(screen.getByText('Service Dependencies (1-Hop)')).toBeInTheDocument();
  });

  it('renders TopologyPage accessible Dependencies Table and empty-topology state', async () => {
    const { unmount } = renderWithRouter('/topology', <TopologyPage />);
    expect(await screen.findByText('Dependencies Table (1)')).toBeInTheDocument();
    expect(screen.getByText('HTTP')).toBeInTheDocument();
    unmount();

    vi.mocked(apiClient.fetchTopology).mockResolvedValueOnce({
      nodes: [],
      edges: [],
      healthThresholds: '',
    });
    renderWithRouter('/topology', <TopologyPage />);
    expect(
      await screen.findByText(
        'Topology Data Unavailable — No topology nodes or edges discovered for the selected window.',
      ),
    ).toBeInTheDocument();
  });
});
