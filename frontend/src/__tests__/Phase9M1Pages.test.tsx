import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { ThemeProvider } from '../theme/ThemeProvider';
import { apiClient } from '../api/client';
import { JvmDiagnosticsPage } from '../pages/JvmDiagnosticsPage';
import { PolyglotOnboardingPanel } from '../components/PolyglotOnboardingPanel';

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
      getJvmServices: vi.fn(),
      getJvmOverview: vi.fn(),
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

describe('Phase 9 M1 — JVM Diagnostics & Polyglot Onboarding', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders JvmDiagnosticsPage with live sections and unavailable states for null metrics', async () => {
    vi.mocked(apiClient.getJvmServices).mockResolvedValue([
      { serviceName: 'orders-api', environments: ['prod', 'staging'] },
    ]);
    vi.mocked(apiClient.getJvmOverview).mockResolvedValue({
      serviceName: 'orders-api',
      environment: 'prod',
      sampleCount: 42,
      summary: {
        heapUsedBytes: 128 * 1024 * 1024,
        heapCommittedBytes: 256 * 1024 * 1024,
        heapMaxBytes: 512 * 1024 * 1024,
        nonHeapUsedBytes: 48 * 1024 * 1024,
        memoryUtilizationPct: 25.0,
        gcPauseCount: 6,
        gcPauseAvgMs: 12.4,
        gcPauseP95Ms: null,
        liveThreads: 44,
        daemonThreads: 31,
        nonDaemonThreads: 13,
        processCpuUtilizationPct: 14.5,
        cpuCount: 8,
        loadedClasses: 9500,
        hikariActiveConnections: null,
        hikariIdleConnections: null,
        hikariPendingThreads: null,
        hikariConnectionTimeouts: null,
        tomcatBusyThreads: 3,
        tomcatCurrentThreads: 12,
        tomcatMaxThreads: 200,
        tomcatCurrentConnections: 4,
      },
      timeseries: [
        {
          timestamp: '2026-12-16T12:00:00Z',
          heapUsedMb: 128,
          heapCommittedMb: 256,
          nonHeapUsedMb: 48,
          gcPauseAvgMs: 12.4,
          gcCount: 6,
          liveThreads: 44,
          cpuPct: 14.5,
          hikariActive: null,
          hikariIdle: null,
          hikariPending: null,
          tomcatBusy: 3,
          tomcatCurrent: 12,
        },
      ],
    });

    renderWithProviders(<JvmDiagnosticsPage />);

    await waitFor(() => {
      expect(screen.getByText('JVM & Pool Diagnostics')).toBeInTheDocument();
      expect(screen.getByText('JVM Memory')).toBeInTheDocument();
      expect(screen.getByText('Garbage Collection')).toBeInTheDocument();
      expect(screen.getByText('HikariCP Connection Pool')).toBeInTheDocument();
      expect(screen.getByText('Tomcat Thread Pool')).toBeInTheDocument();
      expect(
        screen.getByText('HikariCP metrics not reported for this service/window.'),
      ).toBeInTheDocument();
    });
  });

  it('switches polyglot onboarding instructions across Node.js, Python, Go, and .NET', () => {
    renderWithProviders(
      <PolyglotOnboardingPanel serviceName="checkout-svc" defaultLanguage="nodejs" environment="prod" />,
    );
    expect(screen.getByText(/Node.js \(OpenTelemetry Zero-Code/)).toBeInTheDocument();
    expect(screen.getByText(/x-apm-api-key=<YOUR_API_KEY>/)).toBeInTheDocument();

    fireEvent.click(screen.getByText('Python'));
    expect(screen.getByText(/Python \(OpenTelemetry Distro/)).toBeInTheDocument();
    expect(screen.getByText(/opentelemetry-instrument python app.py/)).toBeInTheDocument();

    fireEvent.click(screen.getByText('Go'));
    expect(screen.getByText(/Go \(OpenTelemetry Go SDK/)).toBeInTheDocument();

    fireEvent.click(screen.getByText('.NET'));
    expect(screen.getByText(/\.NET \(OpenTelemetry \.NET Automatic/)).toBeInTheDocument();
  });
});
