import React from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { vi, describe, it, expect, beforeEach } from 'vitest';
import { SlosPage } from './SlosPage';
import { apiClient } from '../api/client';

vi.mock('../components/UPlotTimeSeriesChart', () => ({
  UPlotTimeSeriesChart: ({ title }: { title: string }) => <div data-testid="uplot-chart">{title}</div>,
}));

describe('SlosPage', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('renders SLO error budget, multi-window burn rates, and insufficient data state', async () => {
    vi.spyOn(apiClient, 'listSlos').mockResolvedValue([
      {
        id: 'slo-1',
        name: 'Checkout Availability',
        serviceName: 'checkout-svc',
        environment: 'prod',
        sliType: 'AVAILABILITY',
        evaluationWindowDays: 30,
        targetPercentage: 99.9,
        burnRatePolicy: 'MULTI_WINDOW_SRE',
        fastBurnThreshold: 14.4,
        slowBurnThreshold: 6.0,
        minSampleRequests: 20,
        severity: 'CRITICAL',
        enabled: true,
        createdBy: 'admin',
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z',
      },
    ]);

    vi.spyOn(apiClient, 'getSloStatus').mockResolvedValue({
      slo: {
        id: 'slo-1',
        name: 'Checkout Availability',
        serviceName: 'checkout-svc',
        environment: 'prod',
        sliType: 'AVAILABILITY',
        evaluationWindowDays: 30,
        targetPercentage: 99.9,
        burnRatePolicy: 'MULTI_WINDOW_SRE',
        fastBurnThreshold: 14.4,
        slowBurnThreshold: 6.0,
        minSampleRequests: 20,
        severity: 'CRITICAL',
        enabled: true,
        createdBy: 'admin',
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z',
      },
      healthState: 'INSUFFICIENT_DATA',
      alertState: 'OK',
      errorBudget: {
        totalBudgetPercent: 0.1,
        consumedBudgetPercent: null,
        remainingBudgetPercent: null,
        budgetConsumptionRatioPercent: null,
        totalSamples: 2,
        badSamples: 0,
        goodSamples: 2,
        currentSliPercent: 100,
        sufficientData: false,
      },
      currentBurnRate: null,
      burnWindows: [
        {
          label: '5m / 1h',
          shortWindowMinutes: 5,
          longWindowMinutes: 60,
          shortBurnRate: null,
          longBurnRate: null,
          threshold: 14.4,
          breaching: false,
          shortSamples: 0,
          longSamples: 2,
        },
      ],
      evaluatedAt: '2026-12-17T00:00:00Z',
      explanation: 'Observed 2 samples; minimum required is 20',
    });

    vi.spyOn(apiClient, 'getSloHistory').mockResolvedValue({
      sloId: 'slo-1',
      windowDays: 30,
      points: [],
    });

    vi.spyOn(apiClient, 'listDeployments').mockResolvedValue([
      {
        id: 'dep-1',
        serviceName: 'checkout-svc',
        environment: 'prod',
        version: 'v1.1.0',
        deploymentId: 'dep-1',
        idempotencyKey: 'idem-1',
        status: 'COMPLETED',
        source: 'github-actions',
        deployedAt: '2026-12-17T00:00:00Z',
        createdBy: 'admin',
        createdAt: '2026-12-17T00:00:00Z',
        deduplicated: false,
      },
    ]);

    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={qc}>
        <MemoryRouter>
          <SlosPage />
        </MemoryRouter>
      </QueryClientProvider>,
    );

    await waitFor(
      () => {
        expect(screen.getAllByText('Checkout Availability').length).toBeGreaterThan(0);
        expect(screen.getAllByText('Insufficient Data').length).toBeGreaterThan(0);
        expect(screen.getByText('5m / 1h')).toBeInTheDocument();
        expect(screen.getByText(/v1\.1\.0/)).toBeInTheDocument();
      },
      { timeout: 4000 },
    );
  });
});
