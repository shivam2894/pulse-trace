import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { ProfilingPage } from './ProfilingPage';
import { PolyglotOnboardingPanel } from '../components/PolyglotOnboardingPanel';
import { apiClient } from '../api/client';

vi.mock('../api/client', async () => {
  const actual = await vi.importActual<typeof import('../api/client')>('../api/client');
  return {
    ...actual,
    apiClient: {
      ...actual.apiClient,
      getProfilingStatus: vi.fn(),
      listProfilingLabelValues: vi.fn(),
      fetchTelemetryServices: vi.fn(),
      listEnvironments: vi.fn(),
      getProfilingFlamegraph: vi.fn(),
      compareProfiles: vi.fn(),
    },
  };
});

function renderWithProviders(ui: React.ReactElement, initialEntries = ['/profiling']) {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <MemoryRouter initialEntries={initialEntries}>{ui}</MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('ProfilingPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'env-1', name: 'default', createdAt: '2026-01-01T00:00:00Z' },
      { id: 'env-2', name: 'prod', createdAt: '2026-01-01T00:00:00Z' },
    ]);
    vi.mocked(apiClient.fetchTelemetryServices).mockResolvedValue([]);
  });

  it('renders disabled alert when continuous profiling is disabled', async () => {
    vi.mocked(apiClient.getProfilingStatus).mockResolvedValue({
      enabled: false,
      available: false,
      message: 'Continuous profiling is disabled in platform configuration.',
    });

    renderWithProviders(<ProfilingPage />);
    expect(await screen.findByText(/Continuous profiling is currently disabled/i)).toBeInTheDocument();
  });

  it('renders flamegraph explorer and supports filtering symbols', async () => {
    vi.mocked(apiClient.getProfilingStatus).mockResolvedValue({
      enabled: true,
      available: true,
      message: 'Profiling backend is reachable.',
    });
    vi.mocked(apiClient.listProfilingLabelValues).mockResolvedValue({
      names: ['orders-service'],
    });
    vi.mocked(apiClient.getProfilingFlamegraph).mockResolvedValue({
      flamegraph: {
        names: ['total', 'com.orders.Service.process', 'com.orders.Db.query'],
        levels: [
          [0, 1000, 0, 0],
          [0, 700, 700, 1, 0, 300, 300, 2],
        ],
        total: 1000,
        maxSelf: 700,
      },
    });

    renderWithProviders(<ProfilingPage />, ['/profiling?serviceName=orders-service']);
    expect(await screen.findByText(/com\.orders\.Service\.process/)).toBeInTheDocument();

    const input = screen.getByLabelText('Filter flamegraph functions');
    fireEvent.change(input, { target: { value: 'Db.query' } });
    await waitFor(() => {
      expect(screen.getByText(/1 matching frames/i)).toBeInTheDocument();
    });
  });

  it('shows incomplete coverage warning when comparison window has no samples', async () => {
    vi.mocked(apiClient.getProfilingStatus).mockResolvedValue({
      enabled: true,
      available: true,
      message: 'Profiling backend is reachable.',
    });
    vi.mocked(apiClient.listProfilingLabelValues).mockResolvedValue({ names: ['orders-service'] });
    vi.mocked(apiClient.compareProfiles).mockResolvedValue({
      serviceName: 'orders-service',
      profileType: 'process_cpu:cpu:nanoseconds:cpu:nanoseconds',
      baselineFromMs: 1000,
      baselineToMs: 2000,
      comparisonFromMs: 2000,
      comparisonToMs: 3000,
      baselineAvailable: true,
      comparisonAvailable: false,
      baselineTotal: 1000,
      comparisonTotal: 0,
      deltaTotal: -1000,
      deltaPct: -100,
      explanation: 'Comparison window has no recorded profile samples; zero samples indicates missing data rather than a performance improvement.',
      topMovers: [],
      diff: null,
    });

    renderWithProviders(<ProfilingPage />, ['/profiling?serviceName=orders-service&tab=compare']);
    expect(await screen.findByText(/Incomplete profile coverage for comparison/i)).toBeInTheDocument();
  });

  it('renders eBPF Zero-Code (OBI) onboarding without exposing real secrets', () => {
    render(<PolyglotOnboardingPanel serviceName="orders-service" defaultLanguage="ebpf" environment="prod" />);
    expect(screen.getByText(/eBPF Zero-Code Instrumentation/i)).toBeInTheDocument();
    expect(screen.getAllByText(/<YOUR_API_KEY>/).length).toBeGreaterThan(0);
  });
});
