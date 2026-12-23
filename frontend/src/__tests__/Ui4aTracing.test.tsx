import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { TracesPage } from '../pages/TracesPage';
import { ThemeProvider } from '../theme/ThemeProvider';
import { GlobalContextProvider } from '../context/GlobalContext';
import {
  buildSpanHierarchy,
  computeRelativeTimeline,
  formatDurationMs,
  isErrorSpan,
  sanitizeAttributeValue,
} from '../utils/traceUtils';
import { apiClient } from '../api/client';

vi.mock('../api/client', () => ({
  apiClient: {
    listEnvironments: vi.fn(),
    fetchTelemetryTraces: vi.fn(),
    fetchTelemetryTraceDetail: vi.fn(),
    getLogsByTrace: vi.fn(),
    correlateTraceProfile: vi.fn(),
  },
}));

function renderTraces(initialUrl = '/traces') {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <ThemeProvider>
      <QueryClientProvider client={qc}>
        <MemoryRouter initialEntries={[initialUrl]}>
          <GlobalContextProvider>
            <TracesPage />
          </GlobalContextProvider>
        </MemoryRouter>
      </QueryClientProvider>
    </ThemeProvider>,
  );
}

describe('UI-4A — traceUtils & TracesPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'env-1', name: 'prod', createdAt: '2026-12-23T00:00:00Z' },
    ]);
    vi.mocked(apiClient.fetchTelemetryTraces).mockResolvedValue({
      items: [
        {
          traceId: 'trace-1111222233334444',
          rootServiceName: 'checkout-service',
          rootSpanName: 'POST /checkout',
          environment: 'prod',
          startTime: '2026-12-23T14:00:00Z',
          durationMs: 245.5,
          spanCount: 2,
          errorCount: 1,
        },
      ],
      limit: 50,
      offset: 0,
    });
    vi.mocked(apiClient.fetchTelemetryTraceDetail).mockResolvedValue({
      traceId: 'trace-1111222233334444',
      rootServiceName: 'checkout-service',
      rootSpanName: 'POST /checkout',
      startTime: '2026-12-23T14:00:00Z',
      totalDurationMs: 245.5,
      spanCount: 2,
      errorCount: 1,
      spans: [
        {
          spanId: 'span-root',
          parentSpanId: '',
          serviceName: 'checkout-service',
          spanName: 'POST /checkout',
          spanKind: 'SERVER',
          startTime: '2026-12-23T14:00:00Z',
          offsetMs: 0,
          durationMs: 245.5,
          statusCode: 'Ok',
          resourceAttributes: { 'pulsetrace.service': 'checkout-service' },
          spanAttributes: { 'http.method': 'POST', authorization: 'Bearer super-secret-jwt' },
          events: [],
        },
        {
          spanId: 'span-db',
          parentSpanId: 'span-root',
          serviceName: 'orders-db',
          spanName: 'SELECT orders',
          spanKind: 'CLIENT',
          startTime: '2026-12-23T14:00:00.050Z',
          offsetMs: 50,
          durationMs: 120.0,
          statusCode: 'Error',
          statusMessage: 'Connection pool exhausted',
          resourceAttributes: {},
          spanAttributes: { 'db.system': 'postgresql' },
          events: [],
        },
      ],
    });
    vi.mocked(apiClient.getLogsByTrace).mockResolvedValue([
      {
        timestamp: '2026-12-23T14:00:00.060Z',
        traceId: 'trace-1111222233334444',
        spanId: 'span-db',
        severityText: 'ERROR',
        severityNumber: 17,
        serviceName: 'orders-db',
        environment: 'prod',
        hostName: 'node-1',
        containerName: 'orders',
        body: 'HikariPool-1 - Connection is not available',
        resourceAttributes: {},
        logAttributes: {},
      },
    ]);
    vi.mocked(apiClient.correlateTraceProfile).mockResolvedValue({
      serviceName: 'checkout-service',
      profileType: 'cpu',
      fromMs: 1000,
      toMs: 2000,
      correlationMode: 'EXACT_SPAN',
      correlationLabel: 'Exact Span Correlation',
      explanation: 'Matched async-profiler samples by span_id.',
      totalSamples: 420,
      topHotspots: [{ functionName: 'OrderService.submit', selfValue: 35, totalValue: 52, pctOfTotal: 52 }],
    });
  });

  it('formats durations, builds span hierarchy with orphan detection, and masks sensitive attributes', () => {
    expect(formatDurationMs(0.45)).toBe('450 µs');
    expect(formatDurationMs(125.5)).toBe('125.50 ms');
    expect(formatDurationMs(1850)).toBe('1.85 s');
    expect(sanitizeAttributeValue('authorization', 'Bearer abc')).toBe('•••••••• (masked)');
    expect(sanitizeAttributeValue('http.method', 'GET')).toBe('GET');

    const { leftPct, widthPct } = computeRelativeTimeline(50, 100, 200);
    expect(leftPct).toBe(25);
    expect(widthPct).toBe(50);

    const tree = buildSpanHierarchy([
      {
        spanId: 'child',
        parentSpanId: 'missing-parent',
        serviceName: 'svc',
        spanName: 'orphan-op',
        spanKind: 'INTERNAL',
        startTime: '2026-12-23T00:00:00Z',
        offsetMs: 10,
        durationMs: 20,
        statusCode: 'Error',
        resourceAttributes: {},
        spanAttributes: {},
        events: [],
      },
    ]);
    expect(tree[0].isOrphan).toBe(true);
    expect(isErrorSpan(tree[0].span)).toBe(true);
  });

  it('renders Traces Explorer using VirtualizedTable and opens Trace Detail with masked secrets & correlations', async () => {
    renderTraces('/traces?env=prod');

    expect(await screen.findByText('POST /checkout')).toBeInTheDocument();
    expect(screen.getByLabelText('Traces explorer table')).toBeInTheDocument();

    fireEvent.click(screen.getByText('POST /checkout'));

    expect(await screen.findByText('Flame Graph (Synchronized)')).toBeInTheDocument();
    expect(await screen.findByText('Exact Span Correlation')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: /Correlated Logs/i }));
    expect(await screen.findByText('HikariPool-1 - Connection is not available')).toBeInTheDocument();

    // Jump to failed span and verify error banner
    fireEvent.click(screen.getByRole('button', { name: 'Next Error Span' }));
    expect(await screen.findByText('Connection pool exhausted')).toBeInTheDocument();
  });

  it('renders error alert with Retry when trace search fails', async () => {
    vi.mocked(apiClient.fetchTelemetryTraces).mockRejectedValueOnce({ status: 500, message: 'CH down' });
    renderTraces('/traces');

    expect(await screen.findByText('Failed to search traces')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('POST /checkout')).toBeInTheDocument();
  });
});
