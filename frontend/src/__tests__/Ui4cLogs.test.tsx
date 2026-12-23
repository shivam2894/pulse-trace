import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { LogsPage } from '../pages/LogsPage';
import { ThemeProvider } from '../theme/ThemeProvider';
import { GlobalContextProvider } from '../context/GlobalContext';
import {
  extractErrorFingerprint,
  formatLogTimestamp,
  normalizeSeverity,
  sanitizeLogAttributes,
  severityTagColor,
} from '../utils/logUtils';
import { apiClient } from '../api/client';

vi.mock('../api/client', () => ({
  apiClient: {
    listEnvironments: vi.fn(),
    searchLogs: vi.fn(),
    getLogHistogram: vi.fn(),
  },
}));

function renderLogs(initialUrl = '/logs') {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <ThemeProvider>
      <QueryClientProvider client={qc}>
        <MemoryRouter initialEntries={[initialUrl]}>
          <GlobalContextProvider>
            <LogsPage />
          </GlobalContextProvider>
        </MemoryRouter>
      </QueryClientProvider>
    </ThemeProvider>,
  );
}

describe('UI-4C — logUtils & LogsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'env-1', name: 'prod', createdAt: '2026-12-23T00:00:00Z' },
    ]);
    vi.mocked(apiClient.searchLogs).mockResolvedValue({
      logs: [
        {
          timestamp: '2026-12-23T14:00:00.123Z',
          traceId: 'trace-log-9999',
          spanId: 'span-log-1111',
          severityText: 'ERROR',
          severityNumber: 17,
          serviceName: 'checkout-service',
          environment: 'prod',
          hostName: 'prod-node-1',
          containerName: 'checkout',
          body: 'Payment failed for order #8821',
          resourceAttributes: { 'service.version': '2.4.1' },
          logAttributes: {
            'error.fingerprint': 'fp-err-8821',
            authorization: 'Bearer secret-token',
          },
        },
      ],
      totalCount: 1,
      nextOffset: 1,
      hasMore: false,
    });
    vi.mocked(apiClient.getLogHistogram).mockResolvedValue([
      {
        bucket: '2026-12-23T14:00:00Z',
        traceCount: 0,
        debugCount: 0,
        infoCount: 10,
        warnCount: 2,
        errorCount: 1,
        fatalCount: 0,
      },
    ]);
  });

  it('normalizes severities, formats timestamps with ms, extracts error fingerprints, and masks secrets', () => {
    expect(normalizeSeverity('warning')).toBe('WARN');
    expect(normalizeSeverity('critical')).toBe('FATAL');
    expect(severityTagColor('ERROR')).toBe('red');
    expect(formatLogTimestamp(null)).toBe('—');
    expect(formatLogTimestamp('2026-12-23T14:00:00.123Z')).toMatch(/\.\d{3}$/);

    expect(
      extractErrorFingerprint({
        logAttributes: { 'error.fingerprint': 'fp-1' },
        resourceAttributes: {},
      }),
    ).toBe('fp-1');
    expect(
      extractErrorFingerprint({ logAttributes: {}, resourceAttributes: {} }),
    ).toBeNull();

    const masked = sanitizeLogAttributes({ token: 'abc', http_method: 'GET' });
    expect(masked.token).toBe('•••••••• (masked)');
    expect(masked.http_method).toBe('GET');
  });

  it('renders Logs Explorer, forwards Span/Attr filters, and opens LogDetailInspector with correlations', async () => {
    renderLogs('/logs?env=prod');

    expect(await screen.findByText('Payment failed for order #8821')).toBeInTheDocument();
    expect(screen.getByLabelText('Log records virtualized table')).toBeInTheDocument();

    fireEvent.change(screen.getByPlaceholderText('Span ID'), { target: { value: 'span-log-1111' } });
    await waitFor(() => {
      expect(apiClient.searchLogs).toHaveBeenCalledWith(
        expect.objectContaining({ spanId: 'span-log-1111', environment: 'prod' }),
      );
    });

    fireEvent.click(await screen.findByText('Payment failed for order #8821'));

    expect(await screen.findByText('Log Record Details')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /View Trace/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /View Error Group/i })).toBeInTheDocument();
    expect(screen.getByText(/•••••••• \(masked\)/)).toBeInTheDocument();
  });

  it('renders error alert with Retry when searchLogs fails', async () => {
    vi.mocked(apiClient.searchLogs).mockRejectedValueOnce({ status: 500, message: 'CH down' });
    renderLogs('/logs');

    expect(await screen.findByText('Failed to search logs')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Payment failed for order #8821')).toBeInTheDocument();
  });
});
