import React, { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Empty,
  Input,
  Row,
  Segmented,
  Select,
  Space,
  Switch,
  Table,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import {
  ApartmentOutlined,
  AppstoreOutlined,
  ClockCircleOutlined,
  ReloadOutlined,
  SearchOutlined,
  ThunderboltOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { apiClient, ApiErrorPayload, ServiceSummaryItem } from '../api/client';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { StatusBadge } from '../components/StatusBadge';
import { useGlobalContext } from '../context/GlobalContext';
import { classifyServiceHealth, ServiceHealthLevel } from '../utils/serviceHealth';

type TimeRangeKey = '15m' | '1h' | '6h' | '24h' | '7d';

const ThroughputSparkline: React.FC<{ series: number[] }> = ({ series }) => {
  if (!series || series.length === 0) {
    return <Typography.Text type="secondary">—</Typography.Text>;
  }
  const width = 110;
  const height = 26;
  const max = Math.max(...series, 1);
  const step = series.length > 1 ? width / (series.length - 1) : width;
  const points = series
    .map((val, idx) => {
      const x = series.length > 1 ? idx * step : width / 2;
      const y = height - 3 - (val / max) * (height - 6);
      return `${x.toFixed(1)},${y.toFixed(1)}`;
    })
    .join(' ');

  return (
    <svg
      width={width}
      height={height}
      viewBox={`0 0 ${width} ${height}`}
      aria-label="throughput-sparkline"
      style={{ display: 'block' }}
    >
      <polyline
        fill="none"
        stroke="#1677ff"
        strokeWidth="1.8"
        strokeLinejoin="round"
        strokeLinecap="round"
        points={points}
      />
    </svg>
  );
};

const DeltaBadge: React.FC<{
  delta?: number | null;
  unit?: string;
  available?: boolean;
  invertColor?: boolean;
}> = ({ delta, unit = '%', available, invertColor = false }) => {
  if (available === false) {
    return (
      <Typography.Text type="secondary" style={{ fontSize: 11, display: 'block' }}>
        No prior-day data
      </Typography.Text>
    );
  }
  if (delta === null || delta === undefined) {
    return null;
  }
  const sign = delta > 0 ? '+' : '';
  const isPositive = delta > 0;
  const isZero = delta === 0;
  let color: string = '#8c8c8c';
  if (!isZero) {
    const good = invertColor ? !isPositive : isPositive;
    color = good ? '#389e0d' : '#cf1322';
  }
  return (
    <Typography.Text style={{ fontSize: 11, color, display: 'block' }}>
      {sign}
      {delta.toFixed(1)}
      {unit} vs 24h ago
    </Typography.Text>
  );
};

export const ServicesPage: React.FC = () => {
  const navigate = useNavigate();
  const { timeRange, setTimeRange, fromIso, toIso, environment: globalEnv, setEnvironment: setGlobalEnv } =
    useGlobalContext();
  const [search, setSearch] = useState('');
  const [healthFilter, setHealthFilter] = useState<ServiceHealthLevel | undefined>();
  const [compareDayBefore, setCompareDayBefore] = useState(true);
  const [chartService, setChartService] = useState<string | undefined>();

  const range: TimeRangeKey = (['15m', '1h', '6h', '24h', '7d'].includes(timeRange)
    ? timeRange
    : '24h') as TimeRangeKey;
  const environment = globalEnv || undefined;

  const { data: environments = [] } = useQuery({
    queryKey: ['environments'],
    queryFn: apiClient.listEnvironments,
  });

  const {
    data: services = [],
    isLoading,
    isFetching,
    error,
    refetch,
  } = useQuery({
    queryKey: ['telemetry', 'services', environment, search, compareDayBefore, timeRange, fromIso, toIso],
    queryFn: () =>
      apiClient.fetchTelemetryServices({
        environment,
        search: search.trim() || undefined,
        from: fromIso,
        to: toIso,
        compareDayBefore,
      }),
  });

  const { data: timeSeries, isLoading: tsLoading } = useQuery({
    queryKey: ['telemetry', 'services', 'timeseries', chartService, environment, compareDayBefore, timeRange, fromIso, toIso],
    queryFn: () =>
      apiClient.fetchTelemetryServiceTimeSeries({
        service: chartService,
        environment,
        from: fromIso,
        to: toIso,
        compareDayBefore,
      }),
  });

  const { data: serviceDeployments = [] } = useQuery({
    queryKey: ['service-deployments', chartService, environment],
    queryFn: () => apiClient.listDeployments({ serviceName: chartService, environment, limit: 8 }),
  });

  const filteredServices = useMemo(() => {
    const base = healthFilter
      ? services.filter((s) => classifyServiceHealth(s).level === healthFilter)
      : services;
    return [...base].sort((a, b) => {
      const rank = { CRITICAL: 0, DEGRADED: 1, NO_DATA: 2, HEALTHY: 3 };
      const ra = rank[classifyServiceHealth(a).level];
      const rb = rank[classifyServiceHealth(b).level];
      if (ra !== rb) return ra - rb;
      return b.errorRate - a.errorRate;
    });
  }, [services, healthFilter]);

  const totals = useMemo(() => {
    const reqs = services.reduce((sum, s) => sum + s.requestCount, 0);
    const errs = services.reduce((sum, s) => sum + s.errorCount, 0);
    const maxP95 = services.length > 0 ? Math.max(...services.map((s) => s.p95LatencyMs)) : null;
    const errRate = reqs > 0 ? (errs * 100) / reqs : null;
    let healthy = 0;
    let degraded = 0;
    let critical = 0;
    let noData = 0;
    for (const s of services) {
      const lvl = classifyServiceHealth(s).level;
      if (lvl === 'HEALTHY') healthy += 1;
      else if (lvl === 'DEGRADED') degraded += 1;
      else if (lvl === 'CRITICAL') critical += 1;
      else noData += 1;
    }
    return { reqs, errs, maxP95, errRate, healthy, degraded, critical, noData };
  }, [services]);

  const chartData = useMemo(() => {
    const pts = timeSeries?.points ?? [];
    const prevPts = timeSeries?.dayBeforePoints ?? [];
    const timestamps = pts.map((p) => Math.floor(new Date(p.timestamp).getTime() / 1000));
    const requests = pts.map((p) => p.requestCount);
    const prevRequests = prevPts.map((p) => p.requestCount);
    const avgLatency = pts.map((p) => p.avgLatencyMs);
    const p95Latency = pts.map((p) => p.p95LatencyMs);
    const errorRate = pts.map((p) => p.errorRate);
    return { timestamps, requests, prevRequests, avgLatency, p95Latency, errorRate };
  }, [timeSeries]);

  const columns = [
    {
      title: 'Service',
      dataIndex: 'serviceName',
      key: 'serviceName',
      render: (serviceName: string, record: ServiceSummaryItem) => (
        <Button
          type="link"
          style={{ padding: 0, fontWeight: 600 }}
          onClick={() =>
            navigate(
              `/services/${encodeURIComponent(serviceName)}?env=${encodeURIComponent(record.environment)}`
            )
          }
        >
          {serviceName}
        </Button>
      ),
    },
    {
      title: 'Health',
      key: 'health',
      render: (_: unknown, record: ServiceSummaryItem) => {
        const meta = classifyServiceHealth(record);
        return <StatusBadge status={meta.statusKind} label={meta.label} />;
      },
    },
    {
      title: 'Environment',
      dataIndex: 'environment',
      key: 'environment',
      render: (env: string) => <Tag color="blue">{env || 'default'}</Tag>,
    },
    {
      title: 'Requests',
      dataIndex: 'requestCount',
      key: 'requestCount',
      sorter: (a: ServiceSummaryItem, b: ServiceSummaryItem) => a.requestCount - b.requestCount,
      render: (val: number, record: ServiceSummaryItem) => (
        <div>
          <span>{val.toLocaleString()}</span>
          {compareDayBefore && (
            <DeltaBadge
              delta={record.dayBefore?.requestCountDeltaPct}
              available={record.dayBefore?.available}
            />
          )}
        </div>
      ),
    },
    {
      title: 'Throughput',
      dataIndex: 'throughputSeries',
      key: 'throughputSeries',
      render: (series: number[]) => <ThroughputSparkline series={series} />,
    },
    {
      title: 'Avg Latency',
      dataIndex: 'avgLatencyMs',
      key: 'avgLatencyMs',
      sorter: (a: ServiceSummaryItem, b: ServiceSummaryItem) => a.avgLatencyMs - b.avgLatencyMs,
      render: (val: number, record: ServiceSummaryItem) => (
        <div>
          <span>{val.toFixed(2)} ms</span>
          {compareDayBefore && (
            <DeltaBadge
              delta={record.dayBefore?.avgLatencyDeltaPct}
              available={record.dayBefore?.available}
              invertColor
            />
          )}
        </div>
      ),
    },
    {
      title: 'P95 Latency',
      dataIndex: 'p95LatencyMs',
      key: 'p95LatencyMs',
      sorter: (a: ServiceSummaryItem, b: ServiceSummaryItem) => a.p95LatencyMs - b.p95LatencyMs,
      render: (val: number, record: ServiceSummaryItem) => (
        <div>
          <span>{val.toFixed(2)} ms</span>
          {compareDayBefore && (
            <DeltaBadge
              delta={record.dayBefore?.p95LatencyDeltaPct}
              available={record.dayBefore?.available}
              invertColor
            />
          )}
        </div>
      ),
    },
    {
      title: 'Failed Rate',
      dataIndex: 'errorRate',
      key: 'errorRate',
      sorter: (a: ServiceSummaryItem, b: ServiceSummaryItem) => a.errorRate - b.errorRate,
      render: (rate: number, record: ServiceSummaryItem) => {
        const color = rate >= 5 ? 'red' : rate > 0 ? 'orange' : 'green';
        return (
          <div>
            <Space size={4}>
              <Tag color={color}>{rate.toFixed(2)}%</Tag>
              <Typography.Text type="secondary">({record.errorCount})</Typography.Text>
            </Space>
            {compareDayBefore && (
              <DeltaBadge
                delta={record.dayBefore?.errorRateDeltaPctPoints}
                unit=" pts"
                available={record.dayBefore?.available}
                invertColor
              />
            )}
          </div>
        );
      },
    },
    {
      title: 'Actions',
      key: 'actions',
      render: (_: unknown, record: ServiceSummaryItem) => (
        <Space size={6}>
          <Button
            size="small"
            icon={<ApartmentOutlined />}
            aria-label={`Topology for ${record.serviceName}`}
            onClick={() => navigate(`/topology?focusService=${encodeURIComponent(record.serviceName)}`)}
          />
          <Button
            size="small"
            onClick={() =>
              navigate(
                `/traces?service=${encodeURIComponent(record.serviceName)}&environment=${encodeURIComponent(record.environment)}`
              )
            }
          >
            Inspect Traces
          </Button>
          <Button
            size="small"
            type={chartService === record.serviceName ? 'primary' : 'default'}
            onClick={() =>
              setChartService((prev) => (prev === record.serviceName ? undefined : record.serviceName))
            }
          >
            {chartService === record.serviceName ? 'Showing Trends' : 'Trends'}
          </Button>
        </Space>
      ),
    },
  ];

  const apiError = error as unknown as ApiErrorPayload | null;

  const activeSampling = services[0]?.sampling ?? timeSeries?.sampling ?? null;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Service Inventory"
        subtitle="Entry-point RED metrics, Day-before comparisons, and uPlot time-series trends"
        badge={
          activeSampling ? (
            <Tooltip
              title={`${activeSampling.metricSource} · Head-sampled population (no inverse multiplier applied). Tail trace policy: ${activeSampling.traceRetentionPolicy}.`}
            >
              <Tag color="geekblue" data-testid="sampling-population-badge">
                {activeSampling.metricPopulation === 'PRE_TAIL_SAMPLED'
                  ? `Pre-Tail Sampled RED (${activeSampling.resolutionUsed})`
                  : `Tail-Sampled Rollup (${activeSampling.resolutionUsed})`}
              </Tag>
            </Tooltip>
          ) : undefined
        }
        actions={
          <>
            <Segmented<TimeRangeKey>
              options={['15m', '1h', '6h', '24h', '7d']}
              value={range}
              onChange={(v) => setTimeRange(v)}
            />
            <Button
              icon={<ReloadOutlined />}
              loading={isFetching}
              onClick={() => {
                void refetch();
              }}
            >
              Refresh
            </Button>
          </>
        }
        filters={
          <>
            <Input
              allowClear
              placeholder="Search service name"
              prefix={<SearchOutlined />}
              style={{ width: 220 }}
              value={search}
              onChange={(e) => setSearch(e.target.value)}
            />
            <Select
              allowClear
              placeholder="All environments"
              style={{ width: 170 }}
              value={environment}
              onChange={(val) => setGlobalEnv(val ?? '')}
              options={environments.map((e) => ({ label: e.name, value: e.name }))}
            />
            <Select<ServiceHealthLevel>
              allowClear
              placeholder="All health states"
              aria-label="Filter by health status"
              style={{ width: 165 }}
              value={healthFilter}
              onChange={setHealthFilter}
              options={[
                { label: 'Healthy', value: 'HEALTHY' },
                { label: 'Degraded', value: 'DEGRADED' },
                { label: 'Critical', value: 'CRITICAL' },
                { label: 'No Data', value: 'NO_DATA' },
              ]}
            />
            <Space size={6}>
              <Typography.Text type="secondary" style={{ fontSize: 13 }}>
                Day-before
              </Typography.Text>
              <Switch
                aria-label="Day-before comparison"
                checked={compareDayBefore}
                onChange={setCompareDayBefore}
              />
            </Space>
          </>
        }
      />

      <Row gutter={[16, 16]}>
        <Col xs={12} md={6}>
          <MetricCard
            label="Monitored Services"
            value={services.length}
            tone={totals.critical > 0 ? 'danger' : totals.degraded > 0 ? 'warning' : 'accent'}
            prefix={<AppstoreOutlined />}
            subtext={`${totals.healthy} healthy · ${totals.degraded} degraded · ${totals.critical} critical · ${totals.noData} no data`}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Total Requests"
            value={totals.reqs}
            tone="neutral"
            prefix={<ThunderboltOutlined />}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Overall Failed Rate"
            value={totals.errRate}
            decimals={2}
            suffix="%"
            tone={totals.errRate !== null && totals.errRate >= 5 ? 'danger' : totals.errRate ? 'warning' : 'success'}
            prefix={<WarningOutlined />}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Peak P95 Latency"
            value={totals.maxP95}
            decimals={2}
            suffix="ms"
            tone="neutral"
            prefix={<ClockCircleOutlined />}
          />
        </Col>
      </Row>

      {apiError && (
        <Alert
          type="error"
          showIcon
          message="Failed to load service inventory"
          description={apiError.message || 'Unable to query ClickHouse telemetry.'}
          action={
            <Button size="small" onClick={() => refetch()}>
              Retry
            </Button>
          }
        />
      )}

      <Card
        size="small"
        loading={tsLoading}
        title={
          <Space>
            <span>Time-Series Trends ({chartService || 'All Services'})</span>
            {chartService && (
              <Button size="small" type="link" onClick={() => setChartService(undefined)}>
                Reset to All Services
              </Button>
            )}
          </Space>
        }
      >
        <Row gutter={16}>
          <Col xs={24} lg={8}>
            <UPlotTimeSeriesChart
              title="Request Throughput"
              timestamps={chartData.timestamps}
              series={[
                { label: 'Requests', stroke: '#1677ff', values: chartData.requests },
                ...(compareDayBefore && chartData.prevRequests.length === chartData.timestamps.length
                  ? [{ label: 'Day-before', stroke: '#8c8c8c', dash: [4, 4], values: chartData.prevRequests }]
                  : []),
              ]}
            />
          </Col>
          <Col xs={24} lg={8}>
            <UPlotTimeSeriesChart
              title="Latency Trends"
              unit=" ms"
              timestamps={chartData.timestamps}
              series={[
                { label: 'Avg (ms)', stroke: '#13c2c2', values: chartData.avgLatency },
                { label: 'P95 (ms)', stroke: '#722ed1', values: chartData.p95Latency },
              ]}
            />
          </Col>
          <Col xs={24} lg={8}>
            <UPlotTimeSeriesChart
              title="Failed Request Rate"
              unit="%"
              timestamps={chartData.timestamps}
              series={[{ label: 'Failed %', stroke: '#cf1322', values: chartData.errorRate }]}
            />
          </Col>
        </Row>
        {serviceDeployments.length > 0 && (
          <div style={{ marginTop: 12 }}>
            <Typography.Text type="secondary" style={{ marginRight: 8 }}>
              Deployment Markers:
            </Typography.Text>
            <Space wrap>
              {serviceDeployments.slice(0, 6).map((d) => (
                <Tag
                  key={d.id}
                  color={d.status === 'FAILED' || d.status === 'ROLLED_BACK' ? 'error' : 'blue'}
                  style={{ cursor: 'pointer' }}
                  onClick={() => navigate('/slos')}
                >
                  {d.serviceName} {d.version} ({d.status}) · {new Date(d.deployedAt).toLocaleTimeString()}
                </Tag>
              ))}
            </Space>
          </div>
        )}
      </Card>

      <Card>
        <Table<ServiceSummaryItem>
          rowKey={(r) => `${r.serviceName}:${r.environment}`}
          loading={isLoading}
          dataSource={filteredServices}
          columns={columns}
          scroll={{ x: 'max-content' }}
          pagination={{ pageSize: 20, showSizeChanger: false }}
          locale={{
            emptyText: (
              <Empty description="No services found for the selected time range and filters.">
                <Button type="primary" onClick={() => navigate('/applications')}>
                  Configure Applications &amp; API Keys
                </Button>
              </Empty>
            ),
          }}
        />
      </Card>
    </Space>
  );
};
