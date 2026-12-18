import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { DatabasesPage } from './DatabasesPage';
import { apiClient } from '../api/client';

vi.mock('../api/client', () => ({
  apiClient: {
    listDbTargets: vi.fn(),
    getDbOverview: vi.fn(),
    getDbQueries: vi.fn(),
    getDbSessions: vi.fn(),
    getDbLocksAndWaits: vi.fn(),
    getDbTraceLinks: vi.fn(),
    setDbExplainOptIn: vi.fn(),
    runDbSafeExplain: vi.fn(),
    createDbTarget: vi.fn(),
    deleteDbTarget: vi.fn(),
    testDbTarget: vi.fn(),
    scrapeDbTargetNow: vi.fn(),
  },
}));

const renderPage = () => {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <MemoryRouter>
      <QueryClientProvider client={qc}>
        <DatabasesPage />
      </QueryClientProvider>
    </MemoryRouter>,
  );
};

describe('DatabasesPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    (apiClient.listDbTargets as ReturnType<typeof vi.fn>).mockResolvedValue([
      {
        id: 'db-1',
        engine: 'POSTGRESQL',
        displayName: 'orders-pg',
        targetMasked: '10.0.0.5:5432/orders',
        scrapeIntervalSec: 30,
        enabled: true,
        tlsEnabled: false,
        profilingOptIn: false,
        lastScrapeStatus: 'OK',
      },
    ]);
    (apiClient.getDbOverview as ReturnType<typeof vi.fn>).mockResolvedValue({
      targetId: 'db-1',
      engine: 'POSTGRESQL',
      latestMetrics: {},
      timeseries: [],
    });
    (apiClient.getDbQueries as ReturnType<typeof vi.fn>).mockResolvedValue([
      {
        queryId: 'q-123',
        normalizedSql: 'SELECT * FROM orders WHERE id = ?',
        totalCalls: 42,
        totalTimeMs: 420.5,
        meanTimeMs: 10.01,
        totalRows: 42,
        lastSeen: '2026-12-18T10:00:00Z',
      },
    ]);
    (apiClient.getDbSessions as ReturnType<typeof vi.fn>).mockResolvedValue([]);
    (apiClient.getDbLocksAndWaits as ReturnType<typeof vi.fn>).mockResolvedValue({
      targetId: 'db-1',
      engine: 'POSTGRESQL',
      displayName: 'orders-pg',
      explainOptIn: true,
      capabilityNote: null,
      waitStates: [
        {
          waitEvent: 'Lock:relation',
          waitCategory: 'LOCK',
          sessionCount: 2,
          blockedCount: 1,
          totalDurationMs: 1500,
          maxDurationMs: 1200,
        },
      ],
      nodes: [],
      edges: [{ blockerPid: '101', blockedPid: '102', waitEvent: 'Lock:relation' }],
      rootBlockerCount: 1,
      blockedSessionCount: 1,
    });
  });

  it('renders wait states, blocking chains, and safe explain tab', async () => {
    renderPage();

    await waitFor(() => {
      expect(screen.getByText('orders-pg')).toBeTruthy();
    });

    const waitTab = screen.getByText(/Wait States & Lock Chains/);
    fireEvent.click(waitTab);

    await waitFor(() => {
      expect(screen.getByText('PID 101')).toBeTruthy();
      expect(screen.getByText('PID 102')).toBeTruthy();
    });

    const explainTab = screen.getByText('Safe EXPLAIN (Opt-In)');
    fireEvent.click(explainTab);

    await waitFor(() => {
      expect(screen.getByText('Run Safe EXPLAIN')).toBeTruthy();
    });
  });
});
