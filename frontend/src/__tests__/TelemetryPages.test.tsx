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

describe('Phase 3 Telemetry Pages (M3 & M4)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiClient.me).mockResolvedValue({ username: 'admin', authenticated: true });
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'e1', name: 'default', createdAt: '2026-12-16T00:00:00Z' },
    ]);
    vi.mocked(apiClient.fetchTelemetryServiceTimeSeries).mockResolvedValue({
      serviceName: 'all-services',
      environment: 'all',
      bucketSeconds: 3600,
      points: [],
      dayBeforePoints: [],
    });
  });

  it('renders Service Inventory with RED metrics and throughput sparklines', async () => {
    window.history.pushState({}, '', '/services');
    vi.mocked(apiClient.fetchTelemetryServices).mockResolvedValue([
      {
        serviceName: 'orders-api',
        environment: 'default',
        requestCount: 120,
        errorCount: 3,
        errorRate: 2.5,
        avgLatencyMs: 42.3,
        p95LatencyMs: 118.4,
        throughputSeries: [10, 22, 18, 30, 40],
      },
    ]);

    render(<App />);

    await waitFor(() => expect(screen.getByText('orders-api')).toBeInTheDocument());
    expect(screen.getByText('42.30 ms')).toBeInTheDocument();
    expect(screen.getByText('118.40 ms')).toBeInTheDocument();
    expect(screen.getByText('2.50%')).toBeInTheDocument();
    expect(screen.getByLabelText('throughput-sparkline')).toBeInTheDocument();
  });

  it('shows error state on Service Inventory failure', async () => {
    window.history.pushState({}, '', '/services');
    vi.mocked(apiClient.fetchTelemetryServices).mockRejectedValue({
      status: 500,
      code: 'QUERY_ERROR',
      message: 'ClickHouse unavailable',
    });

    render(<App />);

    await waitFor(() => expect(screen.getByText('Failed to load service inventory')).toBeInTheDocument());
    expect(screen.getByText('ClickHouse unavailable')).toBeInTheDocument();
  });

  it('renders Trace Investigation with synchronized Flame Graph, Waterfall, and Span Details', async () => {
    window.history.pushState({}, '', '/traces?traceId=trace-abc-123');
    vi.mocked(apiClient.fetchTelemetryTraces).mockResolvedValue({ items: [], limit: 50, offset: 0 });
    vi.mocked(apiClient.fetchTelemetryTraceDetail).mockResolvedValue({
      traceId: 'trace-abc-123',
      rootServiceName: 'orders-api',
      rootSpanName: 'GET /api/orders',
      startTime: '2026-12-16T09:00:00Z',
      totalDurationMs: 85.5,
      spanCount: 2,
      errorCount: 1,
      spans: [
        {
          spanId: 'span-root',
          parentSpanId: '',
          serviceName: 'orders-api',
          spanName: 'GET /api/orders',
          spanKind: 'Server',
          startTime: '2026-12-16T09:00:00Z',
          offsetMs: 0,
          durationMs: 85.5,
          statusCode: 'Ok',
          resourceAttributes: { 'pulsetrace.tenant.id': '00000000-0000-0000-0000-000000000001' },
          spanAttributes: { 'http.request.method': 'GET', 'http.response.status_code': '200' },
          events: [],
        },
        {
          spanId: 'span-sql',
          parentSpanId: 'span-root',
          serviceName: 'orders-api',
          spanName: 'SELECT orders',
          spanKind: 'Client',
          startTime: '2026-12-16T09:00:00.010Z',
          offsetMs: 10,
          durationMs: 25.2,
          statusCode: 'Error',
          statusMessage: 'SQL timeout',
          resourceAttributes: { 'pulsetrace.tenant.id': '00000000-0000-0000-0000-000000000001' },
          spanAttributes: { 'db.system': 'postgresql', 'db.statement': 'SELECT * FROM orders WHERE id = ?' },
          events: [
            {
              timestamp: '2026-12-16T09:00:00.035Z',
              name: 'exception',
              attributes: { 'exception.type': 'java.sql.SQLTimeoutException', 'exception.message': 'Query timed out' },
            },
          ],
        },
      ],
    });

    render(<App />);

    await waitFor(() => expect(screen.getByText('Flame Graph (Synchronized)')).toBeInTheDocument());
    expect(screen.getByText('Span Timeline Waterfall')).toBeInTheDocument();

    // Initially root span is selected showing HTTP attributes
    expect(screen.getByText('HTTP Attributes')).toBeInTheDocument();

    // Click child SQL span in Flame Graph -> updates Span Details to show SQL & exception
    fireEvent.click(screen.getByTestId('flame-span-span-sql'));
    await waitFor(() => expect(screen.getByText('Database / SQL Attributes')).toBeInTheDocument());
    expect(screen.getByText('SELECT * FROM orders WHERE id = ?')).toBeInTheDocument();
    expect(screen.getByText('java.sql.SQLTimeoutException')).toBeInTheDocument();
  });
});
