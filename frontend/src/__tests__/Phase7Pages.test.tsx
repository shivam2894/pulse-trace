import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { App } from '../App';
import { apiClient } from '../api/client';

vi.mock('../components/UPlotTimeSeriesChart', () => ({
  UPlotTimeSeriesChart: () => <div data-testid="mock-uplot-chart" />,
}));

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
      fetchTopology: vi.fn(),
      fetchTopologyTraces: vi.fn(),
      fetchQueryBuilderMetadata: vi.fn(),
      executeQueryBuilder: vi.fn(),
      listDashboards: vi.fn(),
      getDashboard: vi.fn(),
      createDashboard: vi.fn(),
      updateDashboard: vi.fn(),
      deleteDashboard: vi.fn(),
      duplicateDashboard: vi.fn(),
      fetchAlertSignals: vi.fn(),
      listAlertRules: vi.fn(),
      createAlertRule: vi.fn(),
      updateAlertRule: vi.fn(),
      deleteAlertRule: vi.fn(),
      evaluateAlertRule: vi.fn(),
      evaluateAllAlerts: vi.fn(),
      listAlertInstances: vi.fn(),
      acknowledgeAlertInstance: vi.fn(),
      resolveAlertInstance: vi.fn(),
      silenceAlertInstance: vi.fn(),
      listAlertHistory: vi.fn(),
      previewBaseline: vi.fn(),
      listNotificationChannels: vi.fn(),
      createNotificationChannel: vi.fn(),
      deleteNotificationChannel: vi.fn(),
      testNotificationChannel: vi.fn(),
      listNotificationDeliveries: vi.fn(),
      analyzeRca: vi.fn(),
    },
  };
});

describe('Phase 7 — Alerting, Baselines & Causal RCA', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.history.pushState({}, '', '/');
    vi.mocked(apiClient.me).mockResolvedValue({ username: 'admin', authenticated: true });
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'e1', name: 'prod', createdAt: '2026-12-16T00:00:00Z' },
    ]);
    vi.mocked(apiClient.listApplications).mockResolvedValue([]);
  });

  it('renders Alerting & Baselines page with firing instance, acknowledge action, and baseline preview', async () => {
    window.history.pushState({}, '', '/alerts');
    vi.mocked(apiClient.fetchAlertSignals).mockResolvedValue([
      {
        id: 'P95_LATENCY_MS',
        label: 'P95 Latency',
        unit: 'ms',
        category: 'RED',
        sourceTable: 'otel_service_red_1m',
        description: '95th percentile latency',
      },
    ]);
    vi.mocked(apiClient.listAlertRules).mockResolvedValue([
      {
        id: 'rule-1',
        name: 'Checkout High Latency',
        ruleType: 'THRESHOLD',
        metric: 'P95_LATENCY_MS',
        serviceName: 'orders-api',
        environment: 'prod',
        aggregationWindowSeconds: 300,
        evaluationIntervalSeconds: 60,
        operator: 'GT',
        threshold: 500,
        consecutiveBreaches: 1,
        severity: 'CRITICAL',
        enabled: true,
        cooldownSeconds: 300,
        notificationChannelIds: [],
        createdBy: 'admin',
        createdAt: '2026-12-16T10:00:00Z',
        updatedAt: '2026-12-16T10:00:00Z',
      },
    ]);
    vi.mocked(apiClient.listAlertInstances).mockResolvedValue([
      {
        id: 'inst-1',
        ruleId: 'rule-1',
        ruleName: 'Checkout High Latency',
        ruleType: 'THRESHOLD',
        metric: 'P95_LATENCY_MS',
        fingerprint: 'orders-api:prod',
        serviceName: 'orders-api',
        environment: 'prod',
        state: 'FIRING',
        severity: 'CRITICAL',
        consecutiveBreaches: 2,
        observedValue: 1250.5,
        expectedBaseline: 500.0,
        deviation: 750.5,
        detectionMethod: 'THRESHOLD',
        confidence: null,
        summary: 'P95_LATENCY_MS on orders-api = 1250.50 (GT 500.00)',
        firedAt: '2026-12-16T10:00:00Z',
        lastEvaluatedAt: '2026-12-16T10:01:00Z',
        reopenCount: 0,
      },
    ]);
    vi.mocked(apiClient.listAlertHistory).mockResolvedValue([]);
    vi.mocked(apiClient.listNotificationChannels).mockResolvedValue([
      {
        id: 'ch-1',
        name: 'Alertmanager Local',
        channelType: 'ALERTMANAGER',
        targetMasked: 'http://127.0.0.1:9093',
        enabled: true,
        rateLimitPerHour: 30,
        createdBy: 'admin',
        createdAt: '2026-12-16T10:00:00Z',
        updatedAt: '2026-12-16T10:00:00Z',
      },
    ]);
    vi.mocked(apiClient.listNotificationDeliveries).mockResolvedValue([]);
    vi.mocked(apiClient.previewBaseline).mockResolvedValue({
      signal: 'P95_LATENCY_MS',
      warmingUp: false,
      observedValue: 1250.5,
      expectedBaseline: 120.0,
      upperBound: 240.0,
      lowerBound: 10.0,
      deviationSigma: 6.2,
      sampleCount: 45,
      detectionMethod: 'EWMA',
      confidence: 'MEDIUM',
      series: [{ timestamp: '2026-12-16T10:00:00Z', value: 120.0 }],
    });
    vi.mocked(apiClient.acknowledgeAlertInstance).mockResolvedValue({
      id: 'inst-1',
      ruleId: 'rule-1',
      ruleName: 'Checkout High Latency',
      ruleType: 'THRESHOLD',
      metric: 'P95_LATENCY_MS',
      fingerprint: 'orders-api:prod',
      serviceName: 'orders-api',
      environment: 'prod',
      state: 'ACKNOWLEDGED',
      severity: 'CRITICAL',
      consecutiveBreaches: 2,
      lastEvaluatedAt: '2026-12-16T10:02:00Z',
      reopenCount: 0,
    });

    render(<App />);

    await waitFor(
      () => {
        expect(screen.getByText('Checkout High Latency')).toBeInTheDocument();
        expect(screen.getByText('FIRING')).toBeInTheDocument();
      },
      { timeout: 4000 }
    );

    fireEvent.click(screen.getByRole('button', { name: 'Ack' }));
    await waitFor(() => {
      expect(apiClient.acknowledgeAlertInstance).toHaveBeenCalledWith('inst-1', 'Acknowledged via console');
    });
  }, 15000);

  it('renders Causal Root-Cause Analysis page with ranked candidates and trace evidence', async () => {
    window.history.pushState({}, '', '/rca?service=orders-gateway&environment=prod');
    vi.mocked(apiClient.analyzeRca).mockResolvedValue({
      targetService: 'orders-gateway',
      environment: 'prod',
      from: '2026-12-16T09:00:00Z',
      to: '2026-12-16T10:00:00Z',
      causalChainSummary: 'pgdb -> orders-api -> orders-gateway (CONFIRMED_CAUSE on pgdb: 1200.0 ms peak P95, 25.00% peak error)',
      totalNodesAnalyzed: 3,
      firingAlertsCorrelated: 1,
      analysisMs: 24,
      candidates: [
        {
          nodeId: 'pgdb',
          nodeType: 'DATABASE',
          classification: 'CONFIRMED_CAUSE',
          evidenceScore: 90,
          onsetTime: '2026-12-16T09:50:00Z',
          baselineP95Ms: 8.0,
          peakP95Ms: 1200.0,
          baselineErrorRatePct: 0.0,
          peakErrorRatePct: 25.0,
          peakPendingConnections: 12,
          evidenceBullets: [
            'Downstream dependency of orders-gateway (2 hops, type=DATABASE)',
            'Strict temporal precedence: onset at 2026-12-16T09:50:00Z',
          ],
          traceIds: ['0f3490fd9b44b31ecdb43ba3f020a56d'],
          errorGroupFingerprints: ['java.sql.SQLTimeoutException'],
          firingAlertIds: ['inst-1'],
        },
      ],
    });

    render(<App />);

    await waitFor(() => {
      expect(screen.getByText('pgdb')).toBeInTheDocument();
      expect(screen.getByText('CONFIRMED_CAUSE')).toBeInTheDocument();
      expect(screen.getByText('90 / 100')).toBeInTheDocument();
      expect(screen.getByText(/Strict temporal precedence/i)).toBeInTheDocument();
    });
  }, 15000);
});
