import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { ThemeProvider } from '../theme/ThemeProvider';
import { apiClient } from '../api/client';
import { SyntheticsPage } from '../pages/SyntheticsPage';

vi.mock('../api/client', async () => {
  const actual = await vi.importActual<typeof import('../api/client')>('../api/client');
  return {
    ...actual,
    apiClient: {
      ...actual.apiClient,
      listSyntheticMonitors: vi.fn(),
      getSyntheticMonitorRuns: vi.fn(),
    },
  };
});

function renderWithProviders(ui: React.ReactElement) {
  const qc = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <ThemeProvider>
      <QueryClientProvider client={qc}>
        <MemoryRouter>{ui}</MemoryRouter>
      </QueryClientProvider>
    </ThemeProvider>,
  );
}

describe('Phase 9 M3 — Synthetic Monitoring Page', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders synthetic monitors, uptime/P95 KPIs, and execution history', async () => {
    vi.mocked(apiClient.listSyntheticMonitors).mockResolvedValue([
      {
        id: 'mon-1',
        name: 'checkout-http-health',
        monitorType: 'HTTP',
        targetUrl: 'https://example.com/health',
        httpMethod: 'GET',
        hasCustomHeaders: false,
        scheduleIntervalSec: 60,
        timeoutMs: 10000,
        assertions: { expectedStatus: 200 },
        enabled: true,
        lastRunAt: '2026-12-16T16:45:00Z',
        lastStatus: 'PASS',
        lastLatencyMs: 42.3,
        lastError: null,
        createdAt: '2026-12-16T16:00:00Z',
        updatedAt: '2026-12-16T16:45:00Z',
      },
    ]);
    vi.mocked(apiClient.getSyntheticMonitorRuns).mockResolvedValue({
      monitorId: 'mon-1',
      totalRuns: 10,
      passedRuns: 10,
      failedRuns: 0,
      uptimePct: 100.0,
      p95LatencyMs: 48.5,
      recentRuns: [
        {
          runId: 'run-1',
          monitorId: 'mon-1',
          monitorName: 'checkout-http-health',
          monitorType: 'HTTP',
          targetUrl: 'https://example.com/health',
          status: 'PASS',
          failureCategory: 'NONE',
          latencyMs: 42.3,
          httpStatus: 200,
          stepDiagnostics: '[{"step":"status","passed":true}]',
          consoleErrors: '[]',
          traceId: '0123456789abcdef0123456789abcdef',
          timestamp: '2026-12-16T16:45:00Z',
        },
      ],
    });

    renderWithProviders(<SyntheticsPage />);

    await waitFor(
      () => {
        expect(screen.getByText('checkout-http-health')).toBeInTheDocument();
        expect(screen.getByText('Execution History: checkout-http-health')).toBeInTheDocument();
        expect(screen.getByText('200')).toBeInTheDocument();
      },
      { timeout: 5000 },
    );
  });
});
