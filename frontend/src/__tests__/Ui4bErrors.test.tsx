import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ErrorsPage } from '../pages/ErrorsPage';
import { ThemeProvider } from '../theme/ThemeProvider';
import { GlobalContextProvider } from '../context/GlobalContext';
import {
  formatErrorTimestamp,
  getEffectiveOccurrences,
  sortErrorGroups,
} from '../utils/errorUtils';
import { apiClient } from '../api/client';

vi.mock('../api/client', () => ({
  apiClient: {
    listEnvironments: vi.fn(),
    fetchTelemetryErrors: vi.fn(),
    fetchTelemetryErrorDetail: vi.fn(),
    listDeployments: vi.fn(),
    getLogsByTrace: vi.fn(),
  },
}));

function renderErrors(initialUrl = '/errors') {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <ThemeProvider>
      <QueryClientProvider client={qc}>
        <MemoryRouter initialEntries={[initialUrl]}>
          <GlobalContextProvider>
            <ErrorsPage />
          </GlobalContextProvider>
        </MemoryRouter>
      </QueryClientProvider>
    </ThemeProvider>,
  );
}

describe('UI-4B — errorUtils & ErrorsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'env-1', name: 'prod', createdAt: '2026-12-23T00:00:00Z' },
    ]);
    vi.mocked(apiClient.fetchTelemetryErrors).mockResolvedValue({
      items: [
        {
          fingerprint: 'fp-123456',
          serviceName: 'checkout-service',
          environment: 'prod',
          exceptionType: 'NullPointerException',
          normalizedMessage: 'Cart null',
          sampleMessage: 'Cart null at line 42',
          culprit: 'CartService.total(CartService.java:42)',
          culpritStatus: 'IDENTIFIED',
          occurrenceCount: 15,
          rollupErrorCount: 42,
          affectedTracesCount: 12,
          firstSeen: '2026-12-23T12:00:00Z',
          lastSeen: '2026-12-23T14:00:00Z',
          latestTraceId: 'trace-err-1',
          trendSeries: [2, 5, 8],
        },
      ],
      limit: 50,
      offset: 0,
      rawScanCapped: true,
      totalRollupErrors: 42,
    });
    vi.mocked(apiClient.fetchTelemetryErrorDetail).mockResolvedValue({
      fingerprint: 'fp-123456',
      serviceName: 'checkout-service',
      environment: 'prod',
      exceptionType: 'NullPointerException',
      normalizedMessage: 'Cart null',
      sampleMessage: 'Cart null at line 42',
      culprit: 'CartService.total(CartService.java:42)',
      culpritStatus: 'IDENTIFIED',
      occurrenceCount: 15,
      affectedTracesCount: 12,
      firstSeen: '2026-12-23T12:00:00Z',
      lastSeen: '2026-12-23T14:00:00Z',
      rawStacktrace: 'java.lang.NullPointerException: Cart null\n\tat CartService.total(CartService.java:42)',
      stackFrames: [
        {
          raw: 'at CartService.total(CartService.java:42)',
          className: 'CartService',
          methodName: 'total',
          fileName: 'CartService.java',
          lineNumber: 42,
          libraryFrame: false,
          culprit: true,
        },
        {
          raw: 'at org.springframework.Framework.invoke(Framework.java:10)',
          className: 'org.springframework.Framework',
          methodName: 'invoke',
          fileName: 'Framework.java',
          lineNumber: 10,
          libraryFrame: true,
          culprit: false,
        },
      ],
      trendSeries: [2, 5, 8],
      occurrences: [
        {
          traceId: 'trace-err-1',
          spanId: 'span-err-1',
          timestamp: '2026-12-23T14:00:00Z',
          serviceName: 'checkout-service',
          environment: 'prod',
          spanName: 'POST /checkout',
          message: 'Cart null at line 42',
          httpMethod: 'POST',
          httpRoute: '/checkout',
          httpStatusCode: '500',
        },
      ],
    });
    vi.mocked(apiClient.listDeployments).mockResolvedValue([]);
    vi.mocked(apiClient.getLogsByTrace).mockResolvedValue([
      {
        timestamp: '2026-12-23T14:00:00Z',
        traceId: 'trace-err-1',
        spanId: 'span-err-1',
        severityText: 'ERROR',
        severityNumber: 17,
        serviceName: 'checkout-service',
        environment: 'prod',
        hostName: 'node-1',
        containerName: 'checkout',
        body: 'NPE during cart calculation',
        resourceAttributes: {},
        logAttributes: {},
      },
    ]);
  });

  it('sorts error groups and formats timestamps safely', () => {
    expect(formatErrorTimestamp(null)).toBe('—');
    const a = {
      fingerprint: 'a',
      serviceName: 's',
      environment: 'prod',
      exceptionType: 'BException',
      normalizedMessage: '',
      sampleMessage: '',
      culpritStatus: 'IDENTIFIED' as const,
      occurrenceCount: 5,
      rollupErrorCount: 20,
      affectedTracesCount: 3,
      firstSeen: '2026-12-23T10:00:00Z',
      lastSeen: '2026-12-23T11:00:00Z',
      trendSeries: [],
    };
    const b = { ...a, fingerprint: 'b', exceptionType: 'AException', occurrenceCount: 10, rollupErrorCount: undefined };
    expect(getEffectiveOccurrences(a)).toBe(20);
    expect(sortErrorGroups([b, a], 'occurrences')[0].fingerprint).toBe('a');
    expect(sortErrorGroups([a, b], 'exceptionType')[0].fingerprint).toBe('b');
  });

  it('renders VirtualizedTable explorer, detail view, honest lifecycle badge, and correlated logs drawer', async () => {
    renderErrors('/errors?env=prod');

    expect(await screen.findByText('NullPointerException')).toBeInTheDocument();
    expect(screen.getByLabelText('Error groups explorer table')).toBeInTheDocument();
    expect(screen.getByText('Showing stack-frame groups from the latest 500 error spans')).toBeInTheDocument();

    fireEvent.click(screen.getByText('NullPointerException'));

    expect(await screen.findByText('Stack Trace & Culprit Analysis')).toBeInTheDocument();
    expect(screen.getByText('Lifecycle API Not Configured')).toBeInTheDocument();
    expect(screen.getByTestId('culprit-frame')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Raw Stack Trace' }));
    expect(screen.getByText(/java\.lang\.NullPointerException: Cart null/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Logs/i }));
    expect(await screen.findByText('NPE during cart calculation')).toBeInTheDocument();
  });

  it('renders error alert with Retry when error search fails', async () => {
    vi.mocked(apiClient.fetchTelemetryErrors).mockRejectedValueOnce({ status: 500, message: 'CH down' });
    renderErrors('/errors');

    expect(await screen.findByText('Failed to load error groups')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('NullPointerException')).toBeInTheDocument();
  });
});
