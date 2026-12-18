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
      fetchTelemetryServices: vi.fn(),
      fetchTelemetryServiceTimeSeries: vi.fn(),
      fetchTelemetryTraces: vi.fn(),
      fetchTelemetryTraceDetail: vi.fn(),
      fetchTelemetryErrors: vi.fn(),
      fetchTelemetryErrorDetail: vi.fn(),
    },
  };
});

describe('Phase 4 Pages (Errors & Service Inventory Enhancements)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiClient.me).mockResolvedValue({ username: 'admin', authenticated: true });
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'e1', name: 'prod', createdAt: '2026-12-16T00:00:00Z' },
    ]);
  });

  it('renders Day-before deltas, missing-comparison fallback, and uPlot time-series section on /services', async () => {
    window.history.pushState({}, '', '/services');
    vi.mocked(apiClient.fetchTelemetryServices).mockResolvedValue([
      {
        serviceName: 'orders-api',
        environment: 'prod',
        requestCount: 150,
        errorCount: 3,
        errorRate: 2.0,
        avgLatencyMs: 42.3,
        p95LatencyMs: 118.4,
        throughputSeries: [10, 20, 30],
        dayBefore: {
          previousRequestCount: 100,
          previousErrorCount: 5,
          previousErrorRate: 5.0,
          previousAvgLatencyMs: 50.0,
          previousP95LatencyMs: 100.0,
          requestCountDeltaPct: 50.0,
          avgLatencyDeltaPct: -15.4,
          p95LatencyDeltaPct: 18.4,
          errorRateDeltaPctPoints: -3.0,
          available: true,
        },
      },
      {
        serviceName: 'new-svc',
        environment: 'prod',
        requestCount: 10,
        errorCount: 0,
        errorRate: 0.0,
        avgLatencyMs: 5.0,
        p95LatencyMs: 8.0,
        throughputSeries: [10],
        dayBefore: {
          previousRequestCount: 0,
          previousErrorCount: 0,
          previousErrorRate: 0,
          previousAvgLatencyMs: 0,
          previousP95LatencyMs: 0,
          available: false,
        },
      },
    ]);
    vi.mocked(apiClient.fetchTelemetryServiceTimeSeries).mockResolvedValue({
      serviceName: 'all-services',
      environment: 'all',
      bucketSeconds: 3600,
      points: [
        { timestamp: '2026-12-16T08:00:00Z', requestCount: 40, errorCount: 1, errorRate: 2.5, avgLatencyMs: 30, p95LatencyMs: 80 },
        { timestamp: '2026-12-16T09:00:00Z', requestCount: 110, errorCount: 2, errorRate: 1.8, avgLatencyMs: 45, p95LatencyMs: 120 },
      ],
      dayBeforePoints: [
        { timestamp: '2026-12-16T08:00:00Z', requestCount: 30, errorCount: 2, errorRate: 6.6, avgLatencyMs: 35, p95LatencyMs: 90 },
        { timestamp: '2026-12-16T09:00:00Z', requestCount: 70, errorCount: 3, errorRate: 4.2, avgLatencyMs: 55, p95LatencyMs: 100 },
      ],
    });

    render(<App />);

    await waitFor(() => expect(screen.getByText('orders-api')).toBeInTheDocument());
    expect(screen.getByText('+50.0% vs 24h ago')).toBeInTheDocument();
    expect(screen.getAllByText('No prior-day data').length).toBeGreaterThan(0);
    expect(screen.getByTestId('uplot-chart-request-throughput')).toBeInTheDocument();
    expect(screen.getByTestId('uplot-chart-latency-trends')).toBeInTheDocument();
    expect(screen.getByTestId('uplot-chart-failed-request-rate')).toBeInTheDocument();
  });

  it('renders Error Investigation list, culprit highlighting, and collapsible library frames', async () => {
    window.history.pushState({}, '', '/errors');
    vi.mocked(apiClient.fetchTelemetryErrors).mockResolvedValue({
      items: [
        {
          fingerprint: 'abc123def4567890',
          serviceName: 'apm-sample-app',
          environment: 'prod',
          exceptionType: 'java.lang.IllegalStateException',
          normalizedMessage: 'Simulated APM application exception',
          sampleMessage: 'Simulated APM application exception',
          culprit: 'WorkloadController.appError(WorkloadController.java:65)',
          culpritStatus: 'IDENTIFIED',
          occurrenceCount: 4,
          affectedTracesCount: 4,
          firstSeen: '2026-12-16 09:40:00',
          lastSeen: '2026-12-16 09:45:00',
          latestTraceId: 'e46a4b6c4c0902684f935082adf158e7',
          trendSeries: [1, 0, 2, 1],
        },
      ],
      limit: 50,
      offset: 0,
    });
    vi.mocked(apiClient.fetchTelemetryErrorDetail).mockResolvedValue({
      fingerprint: 'abc123def4567890',
      serviceName: 'apm-sample-app',
      environment: 'prod',
      exceptionType: 'java.lang.IllegalStateException',
      normalizedMessage: 'Simulated APM application exception',
      sampleMessage: 'Simulated APM application exception',
      culprit: 'WorkloadController.appError(WorkloadController.java:65)',
      culpritStatus: 'IDENTIFIED',
      occurrenceCount: 4,
      affectedTracesCount: 4,
      firstSeen: '2026-12-16 09:40:00',
      lastSeen: '2026-12-16 09:45:00',
      rawStacktrace: 'java.lang.IllegalStateException: Simulated APM application exception\n\tat com.research.apm.WorkloadController.appError(WorkloadController.java:65)',
      stackFrames: [
        {
          raw: 'at com.research.apm.WorkloadController.appError(WorkloadController.java:65)',
          className: 'com.research.apm.WorkloadController',
          methodName: 'appError',
          fileName: 'WorkloadController.java',
          lineNumber: 65,
          libraryFrame: false,
          culprit: true,
        },
        {
          raw: 'at org.springframework.web.servlet.FrameworkServlet.service(FrameworkServlet.java:885)',
          className: 'org.springframework.web.servlet.FrameworkServlet',
          methodName: 'service',
          fileName: 'FrameworkServlet.java',
          lineNumber: 885,
          libraryFrame: true,
          culprit: false,
        },
      ],
      trendSeries: [1, 0, 2, 1],
      occurrences: [
        {
          traceId: 'e46a4b6c4c0902684f935082adf158e7',
          spanId: 'span-1',
          timestamp: '2026-12-16 09:45:00',
          serviceName: 'apm-sample-app',
          environment: 'prod',
          spanName: 'GET /api/error',
          message: 'Simulated APM application exception',
          httpMethod: 'GET',
          httpRoute: '/api/error',
          httpStatusCode: '500',
        },
      ],
    });

    render(<App />);

    await waitFor(
      () => expect(screen.getByText('java.lang.IllegalStateException')).toBeInTheDocument(),
      { timeout: 4000 }
    );
    expect(screen.getByLabelText('error-trend-sparkline')).toBeInTheDocument();

    fireEvent.click(screen.getByText('java.lang.IllegalStateException'));

    await waitFor(() => expect(screen.getByText('Stack Trace & Culprit Analysis')).toBeInTheDocument());
    expect(screen.getByTestId('culprit-frame')).toBeInTheDocument();
    expect(screen.queryByTestId('library-frame')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('switch', { name: 'Show library frames' }));
    await waitFor(() => expect(screen.getByTestId('library-frame')).toBeInTheDocument());
  }, 15000);
});
