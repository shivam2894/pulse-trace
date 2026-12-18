import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { ThemeProvider } from '../theme/ThemeProvider';
import { apiClient } from '../api/client';
import { InfrastructurePage } from '../pages/InfrastructurePage';
import { LogsPage } from '../pages/LogsPage';
import { RumPage } from '../pages/RumPage';
import { TracesPage } from '../pages/TracesPage';
import {
  buildTraceparent,
  initPulseTraceRum,
  sanitizePath,
  scrubPii,
} from '../rum/pulseTraceRum';

vi.mock('../components/UPlotTimeSeriesChart', () => ({
  UPlotTimeSeriesChart: ({ title }: { title: string }) => (
    <div data-testid="mock-uplot-chart">{title}</div>
  ),
}));

vi.mock('../api/client', async () => {
  const actual = await vi.importActual<typeof import('../api/client')>('../api/client');
  return {
    ...actual,
    apiClient: {
      ...actual.apiClient,
      getInfraHosts: vi.fn(),
      getInfraHostMetrics: vi.fn(),
      getInfraContainers: vi.fn(),
      getInfraContainerMetrics: vi.fn(),
      getInfraTopology: vi.fn(),
      searchLogs: vi.fn(),
      getLogHistogram: vi.fn(),
      getLogsByTrace: vi.fn(),
      getRumOverview: vi.fn(),
      getRumRoutes: vi.fn(),
      getRumErrors: vi.fn(),
      fetchTelemetryServices: vi.fn(),
      fetchTelemetryTraces: vi.fn(),
      fetchTelemetryTraceDetail: vi.fn(),
    },
  };
});

function renderWithProviders(ui: React.ReactElement, initialEntry = '/') {
  const qc = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <ThemeProvider>
      <QueryClientProvider client={qc}>
        <MemoryRouter initialEntries={[initialEntry]}>{ui}</MemoryRouter>
      </QueryClientProvider>
    </ThemeProvider>,
  );
}

describe('Phase 8 Pages & Browser RUM SDK', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders InfrastructurePage with hosts, containers, and topology tabs', async () => {
    vi.mocked(apiClient.getInfraHosts).mockResolvedValue([
      {
        hostName: 'pulsetrace-local-host',
        cpuUtilizationPct: 42.5,
        memoryUtilizationPct: 61.2,
        load1m: 1.15,
        load5m: 1.05,
        load15m: 0.95,
        diskIoBytes: 1048576,
        networkIoBytes: 2097152,
        networkErrors: 0,
        processCount: null,
        containerCount: 2,
        services: ['checkout-service'],
        lastSeen: '2026-12-16T10:00:00Z',
      },
    ]);
    vi.mocked(apiClient.getInfraContainers).mockResolvedValue([
      {
        containerId: 'c1',
        containerName: 'apm-otel-collector',
        hostName: 'pulsetrace-local-host',
        imageName: 'otel/opentelemetry-collector-contrib',
        cpuUtilizationPct: 12.4,
        memoryPercent: 25.0,
        memoryUsageBytes: 134217728,
        memoryLimitBytes: 536870912,
        rxBytes: 102400,
        txBytes: 204800,
        droppedPackets: 0,
        serviceName: 'checkout-service',
        lastSeen: '2026-12-16T10:00:00Z',
      },
    ]);
    vi.mocked(apiClient.getInfraTopology).mockResolvedValue({
      hosts: [],
      containers: [],
      serviceLinks: [
        {
          serviceName: 'checkout-service',
          hostName: 'pulsetrace-local-host',
          containerId: 'c1',
          containerName: 'apm-otel-collector',
        },
      ],
    });
    vi.mocked(apiClient.getInfraHostMetrics).mockResolvedValue([
      {
        timestamp: '2026-12-16T10:00:00Z',
        metricName: 'system.cpu.utilization',
        avgValue: 42.5,
        minValue: 30,
        maxValue: 55,
      },
    ]);

    renderWithProviders(<InfrastructurePage />, '/infrastructure');

    await waitFor(() => {
      expect(screen.getByText('pulsetrace-local-host')).toBeInTheDocument();
    });
    expect(screen.getByText('42.5%')).toBeInTheDocument();
    expect(screen.getByText('Unavailable')).toBeInTheDocument();
    expect(screen.getByText('Host Telemetry Scope')).toBeInTheDocument();

    // Click host row to open metrics drawer
    fireEvent.click(screen.getByText('pulsetrace-local-host'));
    await waitFor(() => {
      expect(screen.getByText('Host Metrics: pulsetrace-local-host')).toBeInTheDocument();
    });

    // Switch to Containers tab
    fireEvent.click(screen.getByText(/Containers \(1\)/));
    await waitFor(() => {
      expect(screen.getByText('apm-otel-collector')).toBeInTheDocument();
    });
  });

  it('renders InfrastructurePage error alert on failure', async () => {
    vi.mocked(apiClient.getInfraHosts).mockRejectedValue({ message: 'ClickHouse offline' });
    vi.mocked(apiClient.getInfraContainers).mockResolvedValue([]);
    vi.mocked(apiClient.getInfraTopology).mockResolvedValue({
      hosts: [],
      containers: [],
      serviceLinks: [],
    });

    renderWithProviders(<InfrastructurePage />, '/infrastructure');

    await waitFor(() => {
      expect(screen.getByText('Failed to load infrastructure telemetry')).toBeInTheDocument();
      expect(screen.getByText('ClickHouse offline')).toBeInTheDocument();
    });
  });

  it('renders LogsPage with pagination, histogram, and detail drawer', async () => {
    vi.mocked(apiClient.searchLogs).mockResolvedValue({
      logs: [
        {
          timestamp: '2026-12-16T10:01:00Z',
          traceId: '0123456789abcdef0123456789abcdef',
          spanId: '0123456789abcdef',
          severityText: 'ERROR',
          severityNumber: 17,
          serviceName: 'checkout-service',
          environment: 'production',
          hostName: 'pulsetrace-local-host',
          containerName: 'checkout-1',
          body: 'Payment gateway timeout after 5000ms',
          resourceAttributes: { 'service.name': 'checkout-service' },
          logAttributes: { 'http.status_code': '504' },
        },
      ],
      totalCount: 65,
      nextOffset: 50,
      hasMore: true,
    });
    vi.mocked(apiClient.getLogHistogram).mockResolvedValue([
      {
        bucket: '2026-12-16T10:01:00Z',
        traceCount: 0,
        debugCount: 2,
        infoCount: 10,
        warnCount: 3,
        errorCount: 1,
        fatalCount: 0,
      },
    ]);

    renderWithProviders(<LogsPage />, '/logs');

    await waitFor(() => {
      expect(screen.getByText('Payment gateway timeout after 5000ms')).toBeInTheDocument();
    });

    // Click row to open log detail drawer with View Trace button
    fireEvent.click(screen.getByText('Payment gateway timeout after 5000ms'));
    await waitFor(() => {
      expect(screen.getByText('Log Record Details')).toBeInTheDocument();
      expect(screen.getByText('View Trace')).toBeInTheDocument();
    });

    // Paginate to next page
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() => {
      expect(apiClient.searchLogs).toHaveBeenLastCalledWith(
        expect.objectContaining({ offset: 50, limit: 50 }),
      );
    });
  }, 15000);

  it('renders RumPage with Core Web Vitals, routes, and JS errors', async () => {
    vi.mocked(apiClient.getRumOverview).mockResolvedValue({
      appName: 'storefront-web',
      environment: 'production',
      pageViews: 1200,
      jsErrors: 3,
      jsErrorRatePct: 0.25,
      vitals: [
        {
          vitalName: 'LCP',
          p75Value: 1850,
          avgValue: 1620,
          sampleCount: 12,
          goodPct: 88,
          poorPct: 4,
          rating: 'good',
        },
        {
          vitalName: 'CLS',
          p75Value: 0.04,
          avgValue: 0.03,
          sampleCount: 400,
          goodPct: 95,
          poorPct: 1,
          rating: 'good',
        },
      ],
      timeseries: [
        {
          bucket: '2026-12-16T10:00:00Z',
          pageViews: 600,
          jsErrors: 2,
          lcpP75Ms: 1850,
          inpP75Ms: 95,
          clsP75: 0.04,
        },
      ],
      browsers: [{ name: 'Chrome', count: 900, sharePct: 75 }],
      devices: [{ name: 'desktop', count: 1000, sharePct: 83.3 }],
    });
    vi.mocked(apiClient.getRumRoutes).mockResolvedValue([
      {
        route: '/checkout',
        pageViews: 450,
        lcpP75Ms: 1900,
        inpP75Ms: 110,
        clsP75: 0.05,
        ttfbAvgMs: 120,
        jsErrors: 2,
      },
    ]);
    vi.mocked(apiClient.getRumErrors).mockResolvedValue([
      {
        errorMessage: 'TypeError: Cannot read properties of undefined',
        route: '/checkout',
        browserName: 'Chrome',
        occurrences: 2,
        lastSeen: '2026-12-16T10:05:00Z',
        sampleTraceId: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
      },
    ]);

    renderWithProviders(<RumPage />, '/rum');

    await waitFor(() => {
      expect(screen.getByText('Core Web Vitals (p75)')).toBeInTheDocument();
      expect(screen.getByText('Low sample (n=12 < 30)')).toBeInTheDocument();
      expect(screen.getByText('Stable (n=400)')).toBeInTheDocument();
      expect(screen.getAllByText('/checkout').length).toBeGreaterThan(0);
      expect(
        screen.getByText('TypeError: Cannot read properties of undefined'),
      ).toBeInTheDocument();
    });
  });

  it('opens View Logs for Trace drawer inside TracesPage', async () => {
    vi.mocked(apiClient.fetchTelemetryServices).mockResolvedValue([]);
    vi.mocked(apiClient.fetchTelemetryTraceDetail).mockResolvedValue({
      traceId: 'trace-1234',
      rootServiceName: 'checkout-service',
      rootSpanName: 'POST /api/checkout',
      totalDurationMs: 145.2,
      startTime: '2026-12-16T10:01:00Z',
      spanCount: 1,
      errorCount: 1,
      spans: [
        {
          spanId: 'span-1',
          parentSpanId: '',
          serviceName: 'checkout-service',
          spanName: 'POST /api/checkout',
          spanKind: 'SERVER',
          statusCode: 'Error',
          statusMessage: 'Gateway timeout',
          offsetMs: 0,
          durationMs: 145.2,
          startTime: '2026-12-16T10:01:00Z',
          spanAttributes: {},
          resourceAttributes: {},
          events: [],
        },
      ],
    });
    vi.mocked(apiClient.getLogsByTrace).mockResolvedValue([
      {
        timestamp: '2026-12-16T10:01:00Z',
        traceId: 'trace-1234',
        spanId: 'span-1',
        severityText: 'ERROR',
        severityNumber: 17,
        serviceName: 'checkout-service',
        environment: 'production',
        hostName: 'host-1',
        containerName: 'c-1',
        body: 'Correlated log entry for checkout failure',
        resourceAttributes: {},
        logAttributes: {},
      },
    ]);

    renderWithProviders(<TracesPage />, '/traces?traceId=trace-1234');

    await waitFor(() => {
      expect(screen.getByText('View Logs for Trace')).toBeInTheDocument();
    });
    fireEvent.click(screen.getByText('View Logs for Trace'));

    await waitFor(() => {
      expect(screen.getByText('Correlated log entry for checkout failure')).toBeInTheDocument();
    });
  });

  it('scrubs PII, formats traceparent, and flushes RUM events via pulseTraceRum', async () => {
    expect(scrubPii('User alice@example.com failed with Bearer secret123')).toBe(
      'User [REDACTED_EMAIL] failed with Bearer [REDACTED_TOKEN]',
    );
    expect(sanitizePath('/orders/42/items?token=abc')).toBe('/orders/:id/items');
    const tp = buildTraceparent();
    expect(tp.traceparent).toMatch(/^00-[0-9a-f]{32}-[0-9a-f]{16}-01$/);

    const fetchMock = vi.fn().mockResolvedValue({ ok: true, status: 202 });
    vi.stubGlobal('fetch', fetchMock);

    const rum = initPulseTraceRum({
      appName: 'pulsetrace-ui',
      environment: 'test',
      apiKey: 'pt_test_key',
      flushIntervalMs: 60000,
      enableFetchInstrumentation: false,
    });

    rum.trackPageView('/orders/99?secret=1');
    rum.trackError(new Error('Failed for bob@corp.com'));
    expect(rum.getQueueSize()).toBe(2);

    await rum.flush();
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe('/api/v1/rum/ingest');
    expect((init as RequestInit).headers).toMatchObject({
      'X-APM-API-Key': 'pt_test_key',
    });
    const parsed = JSON.parse((init as RequestInit).body as string);
    expect(parsed.events[0].route).toBe('/orders/:id');
    expect(parsed.events[1].errorMessage).toBe('Failed for [REDACTED_EMAIL]');

    rum.stop();
    vi.unstubAllGlobals();
  });
});
