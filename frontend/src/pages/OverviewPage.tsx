import React, { useMemo } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Empty,
  Row,
  Segmented,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import {
  AlertOutlined,
  ApartmentOutlined,
  AppstoreOutlined,
  BugOutlined,
  CloudServerOutlined,
  DashboardOutlined,
  DatabaseOutlined,
  FileTextOutlined,
  FundOutlined,
  GlobalOutlined,
  NodeIndexOutlined,
  ReloadOutlined,
  RobotOutlined,
  SafetyCertificateOutlined,
  TeamOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons';
import { Link } from 'react-router-dom';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { TelemetrySkeleton } from '../components/TelemetrySkeleton';
import { StatusBadge } from '../components/StatusBadge';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';
import { CHART_PALETTE } from '../theme/ThemeProvider';
import { AutoRefreshInterval, useOverviewData } from '../hooks/useOverviewData';
import type { AlertInstanceItem, ServiceSummaryItem } from '../api/types';

interface OverviewPageProps {
  permissions?: string[];
}

const SEVERITY_RANK: Record<string, number> = {
  CRITICAL: 0,
  WARNING: 1,
  INFO: 2,
};

const SEVERITY_COLOR: Record<string, string> = {
  CRITICAL: 'error',
  WARNING: 'warning',
  INFO: 'processing',
};

function formatNumber(val: number | null | undefined, decimals = 0): string {
  if (val === null || val === undefined || Number.isNaN(val)) return '—';
  return val.toLocaleString(undefined, {
    minimumFractionDigits: decimals,
    maximumFractionDigits: decimals,
  });
}

function classifyServiceStatus(service: ServiceSummaryItem): 'HEALTHY' | 'DEGRADED' | 'ARCHIVED' {
  if (service.requestCount === 0) return 'ARCHIVED';
  if (service.errorRate >= 0.05) return 'DEGRADED';
  return 'HEALTHY';
}

export const OverviewPage: React.FC<OverviewPageProps> = ({ permissions }) => {
  const {
    autoRefreshMs,
    setAutoRefreshMs,
    lastRefreshedAt,
    isFetchingAny,
    refreshAll,
    servicesQuery,
    timeSeriesQuery,
    alertsQuery,
    slosQuery,
    hostsQuery,
    jvmQuery,
    dbTargetsQuery,
    fleetQuery,
    errorsQuery,
    deploymentsQuery,
  } = useOverviewData();

  const services = servicesQuery.data ?? [];
  const sortedServices = useMemo(() => {
    return [...services].sort((a, b) => {
      const aDeg = a.errorRate >= 0.05 ? 0 : 1;
      const bDeg = b.errorRate >= 0.05 ? 0 : 1;
      if (aDeg !== bDeg) return aDeg - bDeg;
      if (b.errorRate !== a.errorRate) return b.errorRate - a.errorRate;
      return b.p95LatencyMs - a.p95LatencyMs;
    });
  }, [services]);

  const serviceSummary = useMemo(() => {
    if (servicesQuery.isError || !servicesQuery.data) return null;
    let healthy = 0;
    let degraded = 0;
    let idle = 0;
    let totalRequests = 0;
    let totalErrors = 0;
    for (const s of servicesQuery.data) {
      totalRequests += s.requestCount;
      totalErrors += s.errorCount;
      if (s.requestCount === 0) idle += 1;
      else if (s.errorRate >= 0.05) degraded += 1;
      else healthy += 1;
    }
    return {
      total: servicesQuery.data.length,
      healthy,
      degraded,
      idle,
      totalRequests,
      totalErrors,
    };
  }, [servicesQuery.data, servicesQuery.isError]);

  const firingAlerts = useMemo(() => {
    const items = alertsQuery.data ?? [];
    return [...items].sort((a, b) => {
      const rankDiff = (SEVERITY_RANK[a.severity] ?? 9) - (SEVERITY_RANK[b.severity] ?? 9);
      if (rankDiff !== 0) return rankDiff;
      return (b.firedAt ?? b.lastEvaluatedAt).localeCompare(a.firedAt ?? a.lastEvaluatedAt);
    });
  }, [alertsQuery.data]);

  const criticalAlertCount = firingAlerts.filter((a) => a.severity === 'CRITICAL').length;
  const warningAlertCount = firingAlerts.filter((a) => a.severity === 'WARNING').length;

  const tsData = useMemo(() => {
    const points = timeSeriesQuery.data?.points ?? [];
    const bucketSeconds = timeSeriesQuery.data?.bucketSeconds ?? 60;
    const bucketMinutes = Math.max(1 / 60, bucketSeconds / 60);
    const timestamps = points.map((p) => Math.floor(new Date(p.timestamp).getTime() / 1000));
    const throughputRpm = points.map((p) => Number((p.requestCount / bucketMinutes).toFixed(2)));
    const avgLatency = points.map((p) => Number(p.avgLatencyMs.toFixed(2)));
    const p95Latency = points.map((p) => Number(p.p95LatencyMs.toFixed(2)));
    const errorRatePct = points.map((p) => Number((p.errorRate * 100).toFixed(2)));
    const totalSeriesErrors = points.reduce((acc, p) => acc + p.errorCount, 0);
    const latestPoint = points.length > 0 ? points[points.length - 1] : null;
    const latestRpm = throughputRpm.length > 0 ? throughputRpm[throughputRpm.length - 1] : null;
    return {
      timestamps,
      throughputRpm,
      avgLatency,
      p95Latency,
      errorRatePct,
      totalSeriesErrors,
      latestPoint,
      latestRpm,
    };
  }, [timeSeriesQuery.data]);

  const hostSaturation = useMemo(() => {
    const hosts = hostsQuery.data ?? [];
    if (hosts.length === 0) return null;
    const peakCpu = Math.max(...hosts.map((h) => h.cpuUtilizationPct));
    const peakMem = Math.max(...hosts.map((h) => h.memoryUtilizationPct));
    return {
      count: hosts.length,
      peakCpu,
      peakMem,
    };
  }, [hostsQuery.data]);

  const dbSummary = useMemo(() => {
    const targets = dbTargetsQuery.data ?? [];
    const enabled = targets.filter((t) => t.enabled).length;
    const failed = targets.filter(
      (t) =>
        t.lastScrapeStatus &&
        !['OK', 'HEALTHY', 'UP', 'SUCCESS'].includes(t.lastScrapeStatus.toUpperCase()),
    ).length;
    return { total: targets.length, enabled, failed };
  }, [dbTargetsQuery.data]);

  const quickNavItems = useMemo(() => {
    const hasPerm = (perm?: string) => !perm || !permissions || permissions.includes(perm);
    const items = [
      { to: '/services', label: 'Service Inventory', icon: <AppstoreOutlined /> },
      { to: '/topology', label: 'Service Map', icon: <ApartmentOutlined /> },
      { to: '/traces', label: 'Traces', icon: <NodeIndexOutlined /> },
      { to: '/errors', label: 'Errors', icon: <BugOutlined /> },
      { to: '/logs', label: 'Logs', icon: <FileTextOutlined /> },
      { to: '/profiling', label: 'Profiling', icon: <FundOutlined /> },
      { to: '/infrastructure', label: 'Infrastructure', icon: <CloudServerOutlined /> },
      { to: '/databases', label: 'Databases', icon: <DatabaseOutlined /> },
      { to: '/alerts', label: 'Alerts', icon: <AlertOutlined /> },
      { to: '/slos', label: 'SLOs & Releases', icon: <SafetyCertificateOutlined /> },
      { to: '/fleet', label: 'Agent Fleet', icon: <RobotOutlined /> },
      { to: '/dashboards', label: 'Dashboards', icon: <DashboardOutlined /> },
      { to: '/rum', label: 'Browser RUM', icon: <GlobalOutlined /> },
      { to: '/audit', label: 'Audit Log', icon: <FileTextOutlined />, perm: 'AUDIT_READ' },
      { to: '/users', label: 'Users & RBAC', icon: <TeamOutlined />, perm: 'USER_MANAGE' },
    ];
    return items.filter((item) => hasPerm(item.perm));
  }, [permissions]);

  return (
    <Space direction="vertical" size={18} style={{ width: '100%' }}>
      {/* Section A: Dashboard Header */}
      <PageHeader
        title="Overview"
        subtitle="Real-time operational health across services, golden signals, infrastructure, alerts, and telemetry fleet."
        breadcrumbs={[{ label: 'Observe' }, { label: 'Overview' }]}
        actions={
          <Space size={10} wrap align="center">
            <Typography.Text className="pt-num" style={{ fontSize: 12, color: 'var(--pt-text-muted)' }}>
              Updated {lastRefreshedAt.toLocaleTimeString()}
            </Typography.Text>
            <Segmented<AutoRefreshInterval>
              size="small"
              aria-label="Auto-refresh interval"
              value={autoRefreshMs}
              onChange={(val) => setAutoRefreshMs(val)}
              options={[
                { label: 'Off', value: 0 },
                { label: '30s', value: 30_000 },
                { label: '60s', value: 60_000 },
              ]}
            />
            <Button
              size="small"
              icon={<ReloadOutlined spin={isFetchingAny} />}
              onClick={() => void refreshAll()}
            >
              Refresh
            </Button>
          </Space>
        }
      />

      {/* Section B: Platform Health Summary */}
      <Row gutter={[14, 14]}>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Monitored Services"
            value={serviceSummary ? serviceSummary.total : null}
            loading={servicesQuery.isLoading}
            tone={
              serviceSummary && serviceSummary.degraded > 0
                ? 'warning'
                : serviceSummary && serviceSummary.total > 0
                  ? 'accent'
                  : 'neutral'
            }
            prefix={<AppstoreOutlined />}
            subtext={
              servicesQuery.isError
                ? 'Services endpoint unavailable'
                : serviceSummary
                  ? `${serviceSummary.healthy} healthy · ${serviceSummary.degraded} degraded · ${serviceSummary.idle} idle`
                  : 'No telemetry reported'
            }
          />
        </Col>

        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Firing Alerts"
            value={alertsQuery.isError || !alertsQuery.data ? null : firingAlerts.length}
            loading={alertsQuery.isLoading}
            tone={
              alertsQuery.isError
                ? 'neutral'
                : criticalAlertCount > 0
                  ? 'danger'
                  : firingAlerts.length > 0
                    ? 'warning'
                    : 'success'
            }
            prefix={<AlertOutlined />}
            subtext={
              alertsQuery.isError
                ? 'Alerts endpoint unavailable'
                : `${criticalAlertCount} critical · ${warningAlertCount} warning`
            }
          />
        </Col>

        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Request Volume"
            value={serviceSummary ? serviceSummary.totalRequests : null}
            loading={servicesQuery.isLoading}
            tone="neutral"
            prefix={<ThunderboltOutlined />}
            subtext={
              servicesQuery.isError
                ? 'Telemetry volume unavailable'
                : serviceSummary
                  ? `${formatNumber(serviceSummary.totalErrors)} total errors in window`
                  : 'No requests recorded'
            }
          />
        </Col>

        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Configured SLOs"
            value={slosQuery.isError || !slosQuery.data ? null : slosQuery.data.length}
            loading={slosQuery.isLoading}
            tone="neutral"
            prefix={<SafetyCertificateOutlined />}
            subtext={
              slosQuery.isError ? (
                'SLOs endpoint unavailable'
              ) : (
                <Link to="/slos">Open SLOs & error budgets</Link>
              )
            }
          />
        </Col>
      </Row>

      {/* Section C: Golden Signals */}
      <Card
        title="Golden Signals"
        size="small"
        extra={
          <Link to="/services" style={{ fontSize: 12 }}>
            Service Breakdown
          </Link>
        }
      >
        {timeSeriesQuery.isLoading ? (
          <Row gutter={[14, 14]}>
            <Col xs={24} lg={12}>
              <TelemetrySkeleton variant="chart" height={220} label="Loading throughput chart" />
            </Col>
            <Col xs={24} lg={12}>
              <TelemetrySkeleton variant="chart" height={220} label="Loading latency chart" />
            </Col>
            <Col xs={24} lg={12}>
              <TelemetrySkeleton variant="chart" height={220} label="Loading error rate chart" />
            </Col>
            <Col xs={24} lg={12}>
              <TelemetrySkeleton variant="panel" height={220} label="Loading saturation panel" />
            </Col>
          </Row>
        ) : timeSeriesQuery.isError ? (
          <Alert
            type="error"
            showIcon
            message="Unable to load Golden Signals time series"
            description="The telemetry time-series endpoint returned an error."
            action={
              <Button size="small" onClick={() => void timeSeriesQuery.refetch()}>
                Retry
              </Button>
            }
          />
        ) : (
          <Row gutter={[14, 14]}>
            <Col xs={24} lg={12}>
              <UPlotTimeSeriesChart
                title={`Request Throughput${tsData.latestRpm !== null ? ` (${formatNumber(tsData.latestRpm, 1)} req/min latest)` : ''}`}
                timestamps={tsData.timestamps}
                unit=" rpm"
                series={[
                  {
                    label: 'Throughput (req/min)',
                    stroke: CHART_PALETTE[0],
                    values: tsData.throughputRpm,
                    fill: 'rgba(99, 102, 241, 0.10)',
                  },
                ]}
              />
            </Col>

            <Col xs={24} lg={12}>
              <UPlotTimeSeriesChart
                title={`Latency${tsData.latestPoint ? ` (avg ${formatNumber(tsData.latestPoint.avgLatencyMs, 1)} ms · p95 ${formatNumber(tsData.latestPoint.p95LatencyMs, 1)} ms)` : ''}`}
                timestamps={tsData.timestamps}
                unit=" ms"
                series={[
                  {
                    label: 'Avg Latency (ms)',
                    stroke: CHART_PALETTE[1],
                    values: tsData.avgLatency,
                  },
                  {
                    label: 'P95 Latency (ms)',
                    stroke: CHART_PALETTE[3],
                    values: tsData.p95Latency,
                  },
                ]}
              />
            </Col>

            <Col xs={24} lg={12}>
              <UPlotTimeSeriesChart
                title={`Error Rate${tsData.latestPoint ? ` (${formatNumber(tsData.latestPoint.errorRate * 100, 2)}% latest · ${formatNumber(tsData.totalSeriesErrors)} errors)` : ''}`}
                timestamps={tsData.timestamps}
                unit="%"
                series={[
                  {
                    label: 'Error Rate (%)',
                    stroke: CHART_PALETTE[4],
                    values: tsData.errorRatePct,
                    fill: 'rgba(236, 72, 153, 0.08)',
                  },
                ]}
              />
            </Col>

            <Col xs={24} lg={12}>
              <div className="pt-chart-surface" style={{ height: '100%' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
                  <Typography.Text strong>Saturation (Host & JVM Pool)</Typography.Text>
                  <Link to="/infrastructure" style={{ fontSize: 12 }}>
                    Details
                  </Link>
                </div>
                {hostsQuery.isLoading || jvmQuery.isLoading ? (
                  <TelemetrySkeleton variant="panel" height={150} label="Loading saturation metrics" />
                ) : hostsQuery.isError && jvmQuery.isError ? (
                  <Alert
                    type="error"
                    showIcon
                    message="Saturation metrics unavailable"
                    action={
                      <Button
                        size="small"
                        onClick={() => {
                          void hostsQuery.refetch();
                          void jvmQuery.refetch();
                        }}
                      >
                        Retry
                      </Button>
                    }
                  />
                ) : !hostSaturation && (!jvmQuery.data || jvmQuery.data.sampleCount === 0) ? (
                  <Empty
                    image={Empty.PRESENTED_IMAGE_SIMPLE}
                    description="No host or JVM saturation samples in this time range."
                  />
                ) : (
                  <Row gutter={[12, 12]}>
                    <Col span={12}>
                      <Typography.Text type="secondary" style={{ fontSize: 11, display: 'block' }}>
                        PEAK HOST CPU
                      </Typography.Text>
                      <Typography.Text strong className="pt-num" style={{ fontSize: 20 }}>
                        {hostSaturation ? `${formatNumber(hostSaturation.peakCpu, 1)}%` : '—'}
                      </Typography.Text>
                    </Col>
                    <Col span={12}>
                      <Typography.Text type="secondary" style={{ fontSize: 11, display: 'block' }}>
                        PEAK HOST MEMORY
                      </Typography.Text>
                      <Typography.Text strong className="pt-num" style={{ fontSize: 20 }}>
                        {hostSaturation ? `${formatNumber(hostSaturation.peakMem, 1)}%` : '—'}
                      </Typography.Text>
                    </Col>
                    <Col span={12}>
                      <Typography.Text type="secondary" style={{ fontSize: 11, display: 'block' }}>
                        JVM HEAP UTILIZATION
                      </Typography.Text>
                      <Typography.Text strong className="pt-num" style={{ fontSize: 20 }}>
                        {jvmQuery.data?.summary?.memoryUtilizationPct !== null &&
                        jvmQuery.data?.summary?.memoryUtilizationPct !== undefined
                          ? `${formatNumber(jvmQuery.data.summary.memoryUtilizationPct, 1)}%`
                          : '—'}
                      </Typography.Text>
                    </Col>
                    <Col span={12}>
                      <Typography.Text type="secondary" style={{ fontSize: 11, display: 'block' }}>
                        HIKARICP ACTIVE / PENDING
                      </Typography.Text>
                      <Typography.Text strong className="pt-num" style={{ fontSize: 20 }}>
                        {jvmQuery.data?.summary?.hikariActiveConnections !== null &&
                        jvmQuery.data?.summary?.hikariActiveConnections !== undefined
                          ? `${jvmQuery.data.summary.hikariActiveConnections} / ${jvmQuery.data.summary?.hikariPendingThreads ?? 0}`
                          : '—'}
                      </Typography.Text>
                    </Col>
                  </Row>
                )}
              </div>
            </Col>
          </Row>
        )}
      </Card>

      {/* Sections D & E: Service Health Overview + Active Alerts */}
      <Row gutter={[14, 14]}>
        <Col xs={24} xl={14}>
          <Card
            title="Service Health Overview"
            size="small"
            extra={
              <Link to="/services" style={{ fontSize: 12 }}>
                All Services
              </Link>
            }
          >
            {servicesQuery.isLoading ? (
              <TelemetrySkeleton variant="table" count={5} label="Loading service health" />
            ) : servicesQuery.isError ? (
              <Alert
                type="error"
                showIcon
                message="Failed to load services"
                action={
                  <Button size="small" onClick={() => void servicesQuery.refetch()}>
                    Retry
                  </Button>
                }
              />
            ) : sortedServices.length === 0 ? (
              <Empty
                image={Empty.PRESENTED_IMAGE_SIMPLE}
                description="No services reported telemetry for the selected time range and environment."
              />
            ) : (
              <Table<ServiceSummaryItem>
                size="small"
                rowKey={(r) => `${r.serviceName}:${r.environment}`}
                pagination={false}
                dataSource={sortedServices.slice(0, 8)}
                scroll={{ x: 640 }}
                columns={[
                  {
                    title: 'Service',
                    dataIndex: 'serviceName',
                    render: (name: string) => (
                      <Link to={`/traces?service=${encodeURIComponent(name)}`}>
                        <Typography.Text strong className="pt-mono" style={{ fontSize: 12 }}>
                          {name}
                        </Typography.Text>
                      </Link>
                    ),
                  },
                  {
                    title: 'Status',
                    key: 'status',
                    render: (_, row) => <StatusBadge status={classifyServiceStatus(row)} />,
                  },
                  {
                    title: 'Requests',
                    dataIndex: 'requestCount',
                    align: 'right',
                    render: (v: number) => <span className="pt-num">{formatNumber(v)}</span>,
                  },
                  {
                    title: 'Error Rate',
                    dataIndex: 'errorRate',
                    align: 'right',
                    render: (v: number) => (
                      <span
                        className="pt-num"
                        style={{ color: v >= 0.05 ? 'var(--pt-danger)' : 'var(--pt-text-primary)' }}
                      >
                        {(v * 100).toFixed(2)}%
                      </span>
                    ),
                  },
                  {
                    title: 'P95 Latency',
                    dataIndex: 'p95LatencyMs',
                    align: 'right',
                    render: (v: number) => <span className="pt-num">{v.toFixed(1)} ms</span>,
                  },
                ]}
              />
            )}
          </Card>
        </Col>

        <Col xs={24} xl={10}>
          <Card
            title="Active Alerts & Incidents"
            size="small"
            extra={
              <Link to="/alerts" style={{ fontSize: 12 }}>
                Alert Console
              </Link>
            }
          >
            {alertsQuery.isLoading ? (
              <TelemetrySkeleton variant="table" count={4} label="Loading active alerts" />
            ) : alertsQuery.isError ? (
              <Alert
                type="error"
                showIcon
                message="Failed to load active alerts"
                action={
                  <Button size="small" onClick={() => void alertsQuery.refetch()}>
                    Retry
                  </Button>
                }
              />
            ) : firingAlerts.length === 0 ? (
              <Empty
                image={Empty.PRESENTED_IMAGE_SIMPLE}
                description="No firing alerts. All monitored rules are clear."
              />
            ) : (
              <Table<AlertInstanceItem>
                size="small"
                rowKey="id"
                pagination={false}
                dataSource={firingAlerts.slice(0, 6)}
                columns={[
                  {
                    title: 'Severity',
                    dataIndex: 'severity',
                    width: 96,
                    render: (sev: string) => <Tag color={SEVERITY_COLOR[sev] ?? 'default'}>{sev}</Tag>,
                  },
                  {
                    title: 'Alert / Service',
                    key: 'rule',
                    render: (_, row) => (
                      <div>
                        <Link to="/alerts">
                          <Typography.Text strong style={{ fontSize: 12 }}>
                            {row.ruleName}
                          </Typography.Text>
                        </Link>
                        {row.serviceName && (
                          <div style={{ fontSize: 11, color: 'var(--pt-text-muted)' }}>
                            {row.serviceName}
                          </div>
                        )}
                      </div>
                    ),
                  },
                  {
                    title: 'Fired',
                    key: 'firedAt',
                    align: 'right',
                    render: (_, row) => (
                      <Typography.Text className="pt-num" style={{ fontSize: 11, color: 'var(--pt-text-secondary)' }}>
                        {new Date(row.firedAt ?? row.lastEvaluatedAt).toLocaleTimeString()}
                      </Typography.Text>
                    ),
                  },
                ]}
              />
            )}
          </Card>
        </Col>
      </Row>

      {/* Sections F & G: Infrastructure/Runtime Health + Telemetry Pipeline Health */}
      <Row gutter={[14, 14]}>
        <Col xs={24} lg={14}>
          <Card title="Infrastructure & Runtime Health" size="small">
            <Row gutter={[12, 12]}>
              <Col xs={24} md={8}>
                <div className="pt-chart-surface">
                  <Space style={{ justifyContent: 'space-between', width: '100%', marginBottom: 6 }}>
                    <Typography.Text strong style={{ fontSize: 12 }}>
                      Hosts
                    </Typography.Text>
                    <Link to="/infrastructure" style={{ fontSize: 11 }}>
                      Inspect
                    </Link>
                  </Space>
                  {hostsQuery.isLoading ? (
                    <TelemetrySkeleton variant="panel" height={60} label="Loading hosts" />
                  ) : hostsQuery.isError ? (
                    <Typography.Text type="danger" style={{ fontSize: 12 }}>
                      Unavailable
                    </Typography.Text>
                  ) : (
                    <>
                      <div className="pt-num" style={{ fontSize: 20, fontWeight: 700 }}>
                        {hostsQuery.data?.length ?? 0}
                      </div>
                      <Typography.Text type="secondary" style={{ fontSize: 11 }}>
                        {hostSaturation
                          ? `Peak CPU ${formatNumber(hostSaturation.peakCpu, 1)}%`
                          : 'No host metrics'}
                      </Typography.Text>
                    </>
                  )}
                </div>
              </Col>

              <Col xs={24} md={8}>
                <div className="pt-chart-surface">
                  <Space style={{ justifyContent: 'space-between', width: '100%', marginBottom: 6 }}>
                    <Typography.Text strong style={{ fontSize: 12 }}>
                      JVM & Pools
                    </Typography.Text>
                    <Link to="/jvm" style={{ fontSize: 11 }}>
                      Inspect
                    </Link>
                  </Space>
                  {jvmQuery.isLoading ? (
                    <TelemetrySkeleton variant="panel" height={60} label="Loading JVM" />
                  ) : jvmQuery.isError ? (
                    <Typography.Text type="danger" style={{ fontSize: 12 }}>
                      Unavailable
                    </Typography.Text>
                  ) : (
                    <>
                      <div className="pt-num" style={{ fontSize: 20, fontWeight: 700 }}>
                        {jvmQuery.data?.summary?.memoryUtilizationPct !== null &&
                        jvmQuery.data?.summary?.memoryUtilizationPct !== undefined
                          ? `${formatNumber(jvmQuery.data.summary.memoryUtilizationPct, 1)}%`
                          : '—'}
                      </div>
                      <Typography.Text type="secondary" style={{ fontSize: 11 }}>
                        {jvmQuery.data && jvmQuery.data.sampleCount > 0
                          ? `${jvmQuery.data.sampleCount} samples`
                          : 'No JVM samples'}
                      </Typography.Text>
                    </>
                  )}
                </div>
              </Col>

              <Col xs={24} md={8}>
                <div className="pt-chart-surface">
                  <Space style={{ justifyContent: 'space-between', width: '100%', marginBottom: 6 }}>
                    <Typography.Text strong style={{ fontSize: 12 }}>
                      Databases
                    </Typography.Text>
                    <Link to="/databases" style={{ fontSize: 11 }}>
                      Inspect
                    </Link>
                  </Space>
                  {dbTargetsQuery.isLoading ? (
                    <TelemetrySkeleton variant="panel" height={60} label="Loading databases" />
                  ) : dbTargetsQuery.isError ? (
                    <Typography.Text type="danger" style={{ fontSize: 12 }}>
                      Unavailable
                    </Typography.Text>
                  ) : (
                    <>
                      <div className="pt-num" style={{ fontSize: 20, fontWeight: 700 }}>
                        {dbSummary.total}
                      </div>
                      <Typography.Text type="secondary" style={{ fontSize: 11 }}>
                        {dbSummary.enabled} enabled · {dbSummary.failed} failed
                      </Typography.Text>
                    </>
                  )}
                </div>
              </Col>
            </Row>
          </Card>
        </Col>

        <Col xs={24} lg={10}>
          <Card
            title="Telemetry Pipeline Health"
            size="small"
            extra={
              <Link to="/fleet" style={{ fontSize: 12 }}>
                Fleet Console
              </Link>
            }
          >
            {fleetQuery.isLoading ? (
              <TelemetrySkeleton variant="panel" height={110} label="Loading telemetry fleet" />
            ) : fleetQuery.isError ? (
              <Alert
                type="error"
                showIcon
                message="Fleet inventory unavailable"
                action={
                  <Button size="small" onClick={() => void fleetQuery.refetch()}>
                    Retry
                  </Button>
                }
              />
            ) : (
              <Space direction="vertical" size={10} style={{ width: '100%' }}>
                <Space wrap size={8}>
                  <StatusBadge
                    status={(fleetQuery.data?.overview?.onlineAgents ?? 0) > 0 ? 'ONLINE' : 'ARCHIVED'}
                    label={`${fleetQuery.data?.overview?.onlineAgents ?? 0} Online`}
                  />
                  <StatusBadge
                    status={(fleetQuery.data?.overview?.staleAgents ?? 0) > 0 ? 'STALE' : 'ARCHIVED'}
                    label={`${fleetQuery.data?.overview?.staleAgents ?? 0} Stale`}
                  />
                  <StatusBadge
                    status={(fleetQuery.data?.overview?.offlineAgents ?? 0) > 0 ? 'OFFLINE' : 'ARCHIVED'}
                    label={`${fleetQuery.data?.overview?.offlineAgents ?? 0} Offline`}
                  />
                </Space>

                <div
                  style={{
                    padding: '8px 10px',
                    borderRadius: 8,
                    border: '1px solid var(--pt-border)',
                    background: 'var(--pt-bg-subtle)',
                    display: 'flex',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    gap: 8,
                    flexWrap: 'wrap',
                  }}
                >
                  <Typography.Text style={{ fontSize: 12 }}>
                    Collector / OBI Ingestion Metrics
                  </Typography.Text>
                  <StatusBadge status="UNAVAILABLE" label="Not Configured / Backend API Pending" />
                </div>
              </Space>
            )}
          </Card>
        </Col>
      </Row>

      {/* Sections H & I: Recent Investigations & Activity + Quick Navigation */}
      <Row gutter={[14, 14]}>
        <Col xs={24} lg={12}>
          <Card
            title="Recent Errors"
            size="small"
            extra={
              <Link to="/errors" style={{ fontSize: 12 }}>
                Error Investigation
              </Link>
            }
          >
            {errorsQuery.isLoading ? (
              <TelemetrySkeleton variant="table" count={3} label="Loading recent errors" />
            ) : errorsQuery.isError ? (
              <Alert
                type="error"
                showIcon
                message="Failed to load recent errors"
                action={
                  <Button size="small" onClick={() => void errorsQuery.refetch()}>
                    Retry
                  </Button>
                }
              />
            ) : (errorsQuery.data?.items?.length ?? 0) === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No error groups in this window." />
            ) : (
              <Space direction="vertical" size={8} style={{ width: '100%' }}>
                {(errorsQuery.data?.items ?? []).slice(0, 4).map((err) => (
                  <div
                    key={err.fingerprint}
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      gap: 8,
                      paddingBottom: 6,
                      borderBottom: '1px solid var(--pt-border)',
                    }}
                  >
                    <div style={{ minWidth: 0 }}>
                      <Link to={`/errors?service=${encodeURIComponent(err.serviceName)}`}>
                        <Typography.Text strong className="pt-mono" style={{ fontSize: 12 }} ellipsis>
                          {err.exceptionType}
                        </Typography.Text>
                      </Link>
                      <div style={{ fontSize: 11, color: 'var(--pt-text-muted)' }}>
                        {err.serviceName}
                      </div>
                    </div>
                    <Tag color="error" className="pt-num">
                      {formatNumber(err.occurrenceCount)}
                    </Tag>
                  </div>
                ))}
              </Space>
            )}
          </Card>
        </Col>

        <Col xs={24} lg={12}>
          <Card
            title="Recent Deployments"
            size="small"
            extra={
              <Link to="/slos" style={{ fontSize: 12 }}>
                Release History
              </Link>
            }
          >
            {deploymentsQuery.isLoading ? (
              <TelemetrySkeleton variant="table" count={3} label="Loading deployments" />
            ) : deploymentsQuery.isError ? (
              <Alert
                type="error"
                showIcon
                message="Failed to load deployments"
                action={
                  <Button size="small" onClick={() => void deploymentsQuery.refetch()}>
                    Retry
                  </Button>
                }
              />
            ) : (deploymentsQuery.data?.length ?? 0) === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No recent deployment markers." />
            ) : (
              <Space direction="vertical" size={8} style={{ width: '100%' }}>
                {(deploymentsQuery.data ?? []).slice(0, 4).map((dep) => (
                  <div
                    key={dep.id}
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      gap: 8,
                      paddingBottom: 6,
                      borderBottom: '1px solid var(--pt-border)',
                    }}
                  >
                    <div>
                      <Typography.Text strong className="pt-mono" style={{ fontSize: 12 }}>
                        {dep.serviceName} · {dep.version}
                      </Typography.Text>
                      <div style={{ fontSize: 11, color: 'var(--pt-text-muted)' }}>
                        {dep.environment} · {new Date(dep.deployedAt).toLocaleString()}
                      </div>
                    </div>
                    <Tag color="blue">{dep.source}</Tag>
                  </div>
                ))}
              </Space>
            )}
          </Card>
        </Col>
      </Row>

      {/* Section I: Quick Navigation */}
      <Card title="Quick Navigation" size="small">
        <Space wrap size={[8, 8]}>
          {quickNavItems.map((item) => (
            <Link key={item.to} to={item.to}>
              <Button size="small" icon={item.icon}>
                {item.label}
              </Button>
            </Link>
          ))}
        </Space>
      </Card>
    </Space>
  );
};
