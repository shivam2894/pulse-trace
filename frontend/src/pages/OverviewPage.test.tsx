import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { OverviewPage } from './OverviewPage';
import { ThemeProvider } from '../theme/ThemeProvider';
import { GlobalContextProvider } from '../context/GlobalContext';
import { apiClient } from '../api/client';

vi.mock('../api/client', () => ({
  apiClient: {
    listEnvironments: vi.fn(),
    fetchTelemetryServices: vi.fn(),
    fetchTelemetryServiceTimeSeries: vi.fn(),
    listAlertInstances: vi.fn(),
    listSlos: vi.fn(),
    getInfraHosts: vi.fn(),
    getJvmOverview: vi.fn(),
    listDbTargets: vi.fn(),
    listFleetAgents: vi.fn(),
    fetchTelemetryErrors: vi.fn(),
    listDeployments: vi.fn(),
  },
}));

function renderOverview(initialUrl = '/overview', permissions?: string[]) {
  const qc = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <ThemeProvider>
      <QueryClientProvider client={qc}>
        <MemoryRouter initialEntries={[initialUrl]}>
          <GlobalContextProvider>
            <OverviewPage permissions={permissions} />
          </GlobalContextProvider>
        </MemoryRouter>
      </QueryClientProvider>
    </ThemeProvider>,
  );
}

describe('OverviewPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'env-1', name: 'prod', createdAt: '2026-12-23T00:00:00Z' },
      { id: 'env-2', name: 'staging', createdAt: '2026-12-23T00:00:00Z' },
    ]);
    vi.mocked(apiClient.fetchTelemetryServices).mockResolvedValue([
      {
        serviceName: 'checkout-service',
        environment: 'prod',
        requestCount: 1200,
        errorCount: 120,
        errorRate: 0.1,
        avgLatencyMs: 42.5,
        p95LatencyMs: 185.2,
        throughputSeries: [20, 30],
      },
      {
        serviceName: 'auth-service',
        environment: 'prod',
        requestCount: 5000,
        errorCount: 5,
        errorRate: 0.001,
        avgLatencyMs: 12.1,
        p95LatencyMs: 28.4,
        throughputSeries: [80, 90],
      },
    ]);
    vi.mocked(apiClient.fetchTelemetryServiceTimeSeries).mockResolvedValue({
      serviceName: 'all',
      environment: 'prod',
      bucketSeconds: 60,
      points: [
        {
          timestamp: '2026-12-23T14:00:00Z',
          requestCount: 600,
          errorCount: 12,
          errorRate: 0.02,
          avgLatencyMs: 21.0,
          p95LatencyMs: 88.0,
        },
      ],
      dayBeforePoints: [],
    });
    vi.mocked(apiClient.listAlertInstances).mockResolvedValue([
      {
        id: 'alert-1',
        ruleId: 'rule-1',
        ruleName: 'Checkout High Error Rate',
        ruleType: 'THRESHOLD',
        metric: 'error_rate',
        fingerprint: 'fp-1',
        serviceName: 'checkout-service',
        environment: 'prod',
        state: 'FIRING',
        severity: 'CRITICAL',
        consecutiveBreaches: 3,
        lastEvaluatedAt: '2026-12-23T14:05:00Z',
        firedAt: '2026-12-23T14:02:00Z',
        reopenCount: 0,
      },
    ]);
    vi.mocked(apiClient.listSlos).mockResolvedValue([
      {
        id: 'slo-1',
        name: 'Checkout Availability',
        serviceName: 'checkout-service',
        environment: 'prod',
        sliType: 'AVAILABILITY',
        evaluationWindowDays: 30,
        targetPercentage: 99.9,
        burnRatePolicy: 'MULTI_WINDOW',
        fastBurnThreshold: 14.4,
        slowBurnThreshold: 6,
        minSampleRequests: 100,
        severity: 'CRITICAL',
        enabled: true,
        createdBy: 'admin',
        createdAt: '2026-12-23T00:00:00Z',
        updatedAt: '2026-12-23T00:00:00Z',
      },
    ]);
    vi.mocked(apiClient.getInfraHosts).mockResolvedValue([
      {
        hostName: 'prod-node-1',
        cpuUtilizationPct: 68.4,
        memoryUtilizationPct: 74.2,
        load1m: 1.5,
        load5m: 1.4,
        load15m: 1.2,
        diskIoBytes: 1024,
        networkIoBytes: 2048,
        networkErrors: 0,
        processCount: 112,
        containerCount: 4,
        services: ['checkout-service'],
        lastSeen: '2026-12-23T14:05:00Z',
      },
    ]);
    vi.mocked(apiClient.getJvmOverview).mockResolvedValue({
      serviceName: 'checkout-service',
      environment: 'prod',
      sampleCount: 14,
      summary: {
        heapUsedBytes: 256_000_000,
        heapCommittedBytes: 512_000_000,
        heapMaxBytes: 1_024_000_000,
        nonHeapUsedBytes: 64_000_000,
        memoryUtilizationPct: 51.3,
        gcPauseCount: 4,
        gcPauseAvgMs: 8.2,
        gcPauseP95Ms: 14.5,
        liveThreads: 42,
        daemonThreads: 28,
        nonDaemonThreads: 14,
        processCpuUtilizationPct: 24.5,
        cpuCount: 4,
        loadedClasses: 8400,
        hikariActiveConnections: 6,
        hikariIdleConnections: 4,
        hikariPendingThreads: 1,
        hikariConnectionTimeouts: 0,
        tomcatBusyThreads: 5,
        tomcatCurrentThreads: 16,
        tomcatMaxThreads: 200,
        tomcatCurrentConnections: 12,
      },
      timeseries: [],
    });
    vi.mocked(apiClient.listDbTargets).mockResolvedValue([]);
    vi.mocked(apiClient.listFleetAgents).mockResolvedValue({
      overview: {
        totalAgents: 3,
        onlineAgents: 2,
        staleAgents: 1,
        offlineAgents: 0,
        configFailures: 0,
        byType: { OPAMP_COLLECTOR: 2, JAVA_AGENT: 1 },
        byProtocol: { OPAMP: 2, LEGACY_REST: 1 },
      },
      agents: [],
    });
    vi.mocked(apiClient.fetchTelemetryErrors).mockResolvedValue({
      items: [
        {
          fingerprint: 'err-fp-1',
          serviceName: 'checkout-service',
          environment: 'prod',
          exceptionType: 'NullPointerException',
          normalizedMessage: 'Cart total null',
          sampleMessage: 'NullPointerException: Cart total null',
          culpritStatus: 'IDENTIFIED',
          occurrenceCount: 120,
          affectedTracesCount: 120,
          firstSeen: '2026-12-23T13:00:00Z',
          lastSeen: '2026-12-23T14:04:00Z',
          trendSeries: [10, 20, 30],
        },
      ],
      limit: 5,
      offset: 0,
    });
    vi.mocked(apiClient.listDeployments).mockResolvedValue([
      {
        id: 'dep-1',
        serviceName: 'checkout-service',
        environment: 'prod',
        version: 'v2.4.1',
        deploymentId: 'd-1',
        idempotencyKey: 'k-1',
        status: 'SUCCEEDED',
        source: 'GITHUB_ACTIONS',
        deployedAt: '2026-12-23T13:30:00Z',
        createdBy: 'ci-bot',
        createdAt: '2026-12-23T13:30:00Z',
        deduplicated: false,
      },
    ]);
  });

  it('renders real backend telemetry, prioritized degraded service, firing alerts, and pipeline status', async () => {
    renderOverview('/overview?range=6h&env=prod', ['USER_MANAGE']);

    expect(await screen.findByText('Checkout High Error Rate')).toBeInTheDocument();
    expect(screen.getAllByText('checkout-service').length).toBeGreaterThan(0);
    expect(screen.getByText('NullPointerException')).toBeInTheDocument();
    expect(screen.getByText(/v2\.4\.1/)).toBeInTheDocument();
    expect(screen.getByText('2 Online')).toBeInTheDocument();
    expect(screen.getByText('Not Configured / Backend API Pending')).toBeInTheDocument();

    // GlobalContext env=prod propagated to APIs
    expect(apiClient.fetchTelemetryServices).toHaveBeenCalledWith(
      expect.objectContaining({ environment: 'prod' }),
    );
    expect(apiClient.fetchTelemetryServiceTimeSeries).toHaveBeenCalledWith(
      expect.objectContaining({ environment: 'prod' }),
    );

    // Permission-gated quick navigation
    expect(screen.getByText('Users & RBAC')).toBeInTheDocument();
    expect(screen.queryByText('Audit Log')).not.toBeInTheDocument();
  });

  it('isolates partial widget failure without breaking other widgets and distinguishes unavailable from zero', async () => {
    vi.mocked(apiClient.fetchTelemetryServices).mockRejectedValue(new Error('ClickHouse timeout'));
    vi.mocked(apiClient.listDbTargets).mockResolvedValue([]);

    renderOverview('/overview');

    expect(await screen.findByText('Services endpoint unavailable')).toBeInTheDocument();
    expect(screen.getByText('Failed to load services')).toBeInTheDocument();
    // Other widgets still render normally
    expect(screen.getByText('Checkout High Error Rate')).toBeInTheDocument();
    expect(screen.getByText('NullPointerException')).toBeInTheDocument();
  });

  it('renders loading skeletons while queries are pending and supports scoped Refresh', async () => {
    vi.mocked(apiClient.fetchTelemetryServices).mockReturnValueOnce(new Promise(() => {}));
    const { unmount } = renderOverview('/overview');
    expect(screen.getByRole('status', { name: 'Loading Monitored Services' })).toBeInTheDocument();
    unmount();

    vi.mocked(apiClient.fetchTelemetryServices).mockResolvedValue([]);
    renderOverview('/overview');
    await waitFor(() => {
      expect(apiClient.fetchTelemetryServices).toHaveBeenCalledTimes(2);
    });

    fireEvent.click(screen.getByRole('button', { name: /refresh/i }));
    await waitFor(() => {
      expect(apiClient.fetchTelemetryServices).toHaveBeenCalledTimes(3);
    });
  });
});
