import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { ThemeProvider } from '../theme/ThemeProvider';
import { apiClient } from '../api/client';
import { DatabasesPage } from '../pages/DatabasesPage';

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
      listDbTargets: vi.fn(),
      getDbOverview: vi.fn(),
      getDbQueries: vi.fn(),
      getDbSessions: vi.fn(),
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

describe('Phase 9 M2 — Independent Database Monitoring Page', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders targets, KPIs, pg_stat_statements warning, top SQL, and sessions tabs', async () => {
    vi.mocked(apiClient.listDbTargets).mockResolvedValue([
      {
        id: 'db-1',
        engine: 'POSTGRESQL',
        displayName: 'orders-pg',
        host: 'localhost',
        port: 5433,
        databaseName: 'apm_control',
        username: 'pg_monitor',
        hasPassword: true,
        targetMasked: 'postgresql://pg_monitor@localhost:5433/apm_control',
        scrapeIntervalSec: 15,
        enabled: true,
        lastScrapeAt: '2026-12-16T16:30:00Z',
        lastScrapeStatus: 'OK',
        lastScrapeError: null,
        createdAt: '2026-12-16T16:00:00Z',
        updatedAt: '2026-12-16T16:30:00Z',
      },
    ]);
    vi.mocked(apiClient.getDbOverview).mockResolvedValue({
      targetId: 'db-1',
      engine: 'POSTGRESQL',
      latestMetrics: {
        'db.connections.active': 6,
        'db.cache.hit_ratio_pct': 99.4,
        'db.sessions.active': 2,
        'db.sessions.blocked': 1,
        'db.pg_stat_statements.available': 0,
      },
      timeseries: [
        { timestamp: '2026-12-16T16:30:00Z', metricName: 'db.connections.active', value: 6 },
      ],
    });
    vi.mocked(apiClient.getDbQueries).mockResolvedValue([
      {
        queryId: 'a1b2c3d4',
        normalizedSql: 'SELECT * FROM orders WHERE id = ?',
        totalCalls: 42,
        totalTimeMs: 185.5,
        meanTimeMs: 4.42,
        totalRows: 42,
        lastSeen: '2026-12-16T16:30:00Z',
      },
    ]);
    vi.mocked(apiClient.getDbSessions).mockResolvedValue([
      {
        pid: '1234',
        username: 'app_user',
        state: 'active',
        waitEvent: 'Lock',
        blockingPid: '1100',
        durationMs: 420.5,
        queryId: 'a1b2c3d4',
        normalizedSql: 'UPDATE orders SET status = ? WHERE id = ?',
        traceId: '0123456789abcdef0123456789abcdef',
        timestamp: '2026-12-16T16:30:00Z',
      },
    ]);

    renderWithProviders(<DatabasesPage />);

    await waitFor(
      () => {
        expect(screen.getByText('orders-pg')).toBeInTheDocument();
        expect(
          screen.getByText('pg_stat_statements is not enabled on this PostgreSQL target'),
        ).toBeInTheDocument();
      },
      { timeout: 5000 },
    );

    fireEvent.click(screen.getByText(/Top Normalized SQL/));
    await waitFor(
      () => {
        expect(screen.getByText('SELECT * FROM orders WHERE id = ?')).toBeInTheDocument();
      },
      { timeout: 4000 },
    );

    fireEvent.click(screen.getByText(/Sessions & Locks/));
    await waitFor(
      () => {
        expect(screen.getByText('1100')).toBeInTheDocument();
      },
      { timeout: 4000 },
    );
  });
});
