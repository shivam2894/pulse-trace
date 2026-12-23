import React, { useMemo } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Descriptions,
  Empty,
  Row,
  Space,
  Table,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import {
  AlertOutlined,
  ApartmentOutlined,
  ArrowLeftOutlined,
  BugOutlined,
  ClockCircleOutlined,
  CloudServerOutlined,
  DashboardOutlined,
  DatabaseOutlined,
  FileTextOutlined,
  FundOutlined,
  NodeIndexOutlined,
  ReloadOutlined,
  ThunderboltOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { apiClient, ApiErrorPayload, TopologyEdgeItem } from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { StatusBadge } from '../components/StatusBadge';
import { TelemetrySkeleton } from '../components/TelemetrySkeleton';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';
import { useGlobalContext } from '../context/GlobalContext';
import { CHART_PALETTE } from '../theme/ThemeProvider';
import { classifyServiceHealth } from '../utils/serviceHealth';

export const ServiceDetailPage: React.FC = () => {
  const { serviceName = '' } = useParams();
  const decodedService = decodeURIComponent(serviceName);
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const { timeRange, fromIso, toIso, environment: globalEnv } = useGlobalContext();

  const envParam = searchParams.get('env') || globalEnv || undefined;
  const contextKey = useMemo(
    () => ({ service: decodedService, range: timeRange, from: fromIso, to: toIso, env: envParam ?? 'all' }),
    [decodedService, timeRange, fromIso, toIso, envParam],
  );

  const servicesQuery = useQuery({
    queryKey: ['service-detail', 'summary', contextKey],
    queryFn: () =>
      apiClient.fetchTelemetryServices({
        environment: envParam,
        search: decodedService,
        from: fromIso,
        to: toIso,
        compareDayBefore: true,
      }),
    enabled: Boolean(decodedService),
  });

  const serviceSummary = useMemo(() => {
    const list = servicesQuery.data ?? [];
    return (
      list.find((s) => s.serviceName === decodedService && (!envParam || s.environment === envParam)) ??
      list.find((s) => s.serviceName === decodedService) ??
      null
    );
  }, [servicesQuery.data, decodedService, envParam]);

  const timeSeriesQuery = useQuery({
    queryKey: ['service-detail', 'timeseries', contextKey],
    queryFn: () =>
      apiClient.fetchTelemetryServiceTimeSeries({
        service: decodedService,
        environment: envParam,
        from: fromIso,
        to: toIso,
        compareDayBefore: true,
      }),
    enabled: Boolean(decodedService),
  });

  const topologyQuery = useQuery({
    queryKey: ['service-detail', 'topology', contextKey],
    queryFn: () =>
      apiClient.fetchTopology({
        environment: envParam,
        focusService: decodedService,
        depth: 1,
        from: fromIso,
        to: toIso,
      }),
    enabled: Boolean(decodedService),
  });

  const errorsQuery = useQuery({
    queryKey: ['service-detail', 'errors', contextKey],
    queryFn: () =>
      apiClient.fetchTelemetryErrors({
        service: decodedService,
        environment: envParam,
        from: fromIso,
        to: toIso,
        limit: 5,
      }),
    enabled: Boolean(decodedService),
  });

  const deploymentsQuery = useQuery({
    queryKey: ['service-detail', 'deployments', decodedService, envParam ?? 'all'],
    queryFn: () =>
      apiClient.listDeployments({
        serviceName: decodedService,
        environment: envParam,
        limit: 5,
      }),
    enabled: Boolean(decodedService),
  });

  const healthMeta = serviceSummary ? classifyServiceHealth(serviceSummary) : null;

  const chartData = useMemo(() => {
    const pts = timeSeriesQuery.data?.points ?? [];
    const prevPts = timeSeriesQuery.data?.dayBeforePoints ?? [];
    const bucketSeconds = timeSeriesQuery.data?.bucketSeconds ?? 60;
    const bucketMinutes = Math.max(1 / 60, bucketSeconds / 60);
    return {
      timestamps: pts.map((p) => Math.floor(new Date(p.timestamp).getTime() / 1000)),
      rpm: pts.map((p) => Number((p.requestCount / bucketMinutes).toFixed(2))),
      prevRpm: prevPts.map((p) => Number((p.requestCount / bucketMinutes).toFixed(2))),
      avgLatency: pts.map((p) => Number(p.avgLatencyMs.toFixed(2))),
      p95Latency: pts.map((p) => Number(p.p95LatencyMs.toFixed(2))),
      errorRate: pts.map((p) => Number(p.errorRate.toFixed(2))),
    };
  }, [timeSeriesQuery.data]);

  const edges = topologyQuery.data?.edges ?? [];
  const incomingEdges = useMemo(() => edges.filter((e) => e.target === decodedService), [edges, decodedService]);
  const outgoingEdges = useMemo(() => edges.filter((e) => e.source === decodedService), [edges, decodedService]);

  const serviceError = servicesQuery.error as unknown as ApiErrorPayload | null;
  const sampling = serviceSummary?.sampling ?? timeSeriesQuery.data?.sampling ?? null;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title={decodedService || 'Service Detail'}
        subtitle="Service-level RED golden signals, historical trends, dependencies, and investigations"
        breadcrumbs={[
          { label: 'Observe', to: '/overview' },
          { label: 'Service Inventory', to: '/services' },
          { label: decodedService },
        ]}
        badge={
          <Space size={6}>
            {healthMeta ? (
              <StatusBadge status={healthMeta.statusKind} label={healthMeta.label} />
            ) : (
              <StatusBadge status="UNAVAILABLE" label="Unknown" />
            )}
            {envParam && <Tag color="blue">{envParam}</Tag>}
            {sampling && (
              <Tooltip title={`${sampling.metricSource} · ${sampling.traceRetentionPolicy}`}>
                <Tag color="geekblue">{sampling.resolutionUsed}</Tag>
              </Tooltip>
            )}
          </Space>
        }
        actions={
          <Space size={8} wrap>
            <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/services')}>
              Services
            </Button>
            <Button
              icon={<ApartmentOutlined />}
              onClick={() => navigate(`/topology?focusService=${encodeURIComponent(decodedService)}`)}
            >
              Topology
            </Button>
            <Button
              icon={<ReloadOutlined />}
              loading={servicesQuery.isFetching || timeSeriesQuery.isFetching}
              onClick={() => {
                void servicesQuery.refetch();
                void timeSeriesQuery.refetch();
                void topologyQuery.refetch();
                void errorsQuery.refetch();
                void deploymentsQuery.refetch();
              }}
            >
              Refresh
            </Button>
          </Space>
        }
      />

      {serviceError && (
        <Alert
          type="error"
          showIcon
          message="Failed to load service summary"
          description={serviceError.message || 'Unable to query service telemetry.'}
          action={
            <Button size="small" onClick={() => void servicesQuery.refetch()}>
              Retry
            </Button>
          }
        />
      )}

      {/* Golden Signal KPIs */}
      <Row gutter={[14, 14]}>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Requests"
            value={serviceSummary ? serviceSummary.requestCount : null}
            loading={servicesQuery.isLoading}
            tone="accent"
            prefix={<ThunderboltOutlined />}
            subtext={
              serviceSummary?.dayBefore?.available
                ? `${(serviceSummary.dayBefore.requestCountDeltaPct ?? 0) >= 0 ? '+' : ''}${(serviceSummary.dayBefore.requestCountDeltaPct ?? 0).toFixed(1)}% vs 24h ago`
                : 'No prior-day comparison'
            }
          />
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Avg Latency"
            value={serviceSummary ? serviceSummary.avgLatencyMs : null}
            loading={servicesQuery.isLoading}
            decimals={2}
            suffix="ms"
            prefix={<ClockCircleOutlined />}
            subtext="P50/P99 not exposed by summary DTO"
          />
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="P95 Latency"
            value={serviceSummary ? serviceSummary.p95LatencyMs : null}
            loading={servicesQuery.isLoading}
            decimals={2}
            suffix="ms"
            tone={serviceSummary && serviceSummary.p95LatencyMs >= 1000 ? 'warning' : 'neutral'}
            prefix={<ClockCircleOutlined />}
            subtext={
              serviceSummary?.dayBefore?.available
                ? `${(serviceSummary.dayBefore.p95LatencyDeltaPct ?? 0) >= 0 ? '+' : ''}${(serviceSummary.dayBefore.p95LatencyDeltaPct ?? 0).toFixed(1)}% vs 24h ago`
                : undefined
            }
          />
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Error Rate"
            value={serviceSummary ? serviceSummary.errorRate : null}
            loading={servicesQuery.isLoading}
            decimals={2}
            suffix="%"
            tone={
              serviceSummary && serviceSummary.errorRate >= 5
                ? 'danger'
                : serviceSummary && serviceSummary.errorRate >= 1
                  ? 'warning'
                  : 'success'
            }
            prefix={<WarningOutlined />}
            subtext={serviceSummary ? `${serviceSummary.errorCount.toLocaleString()} errors` : 'Unavailable'}
          />
        </Col>
      </Row>

      {/* Historical Trends */}
      <Card size="small" title="Golden Signal Trends">
        {timeSeriesQuery.isLoading ? (
          <Row gutter={[14, 14]}>
            <Col xs={24} lg={8}>
              <TelemetrySkeleton variant="chart" height={210} label="Loading throughput" />
            </Col>
            <Col xs={24} lg={8}>
              <TelemetrySkeleton variant="chart" height={210} label="Loading latency" />
            </Col>
            <Col xs={24} lg={8}>
              <TelemetrySkeleton variant="chart" height={210} label="Loading error rate" />
            </Col>
          </Row>
        ) : timeSeriesQuery.isError ? (
          <Alert
            type="error"
            showIcon
            message="Time-series data unavailable"
            action={
              <Button size="small" onClick={() => void timeSeriesQuery.refetch()}>
                Retry
              </Button>
            }
          />
        ) : (
          <Row gutter={[14, 14]}>
            <Col xs={24} lg={8}>
              <UPlotTimeSeriesChart
                title="Request Throughput"
                unit=" rpm"
                timestamps={chartData.timestamps}
                series={[
                  { label: 'Throughput (rpm)', stroke: CHART_PALETTE[0], values: chartData.rpm },
                  ...(chartData.prevRpm.length === chartData.timestamps.length
                    ? [{ label: 'Day-before', stroke: '#94a3b8', dash: [4, 4], values: chartData.prevRpm }]
                    : []),
                ]}
              />
            </Col>
            <Col xs={24} lg={8}>
              <UPlotTimeSeriesChart
                title="Latency (Avg & P95)"
                unit=" ms"
                timestamps={chartData.timestamps}
                series={[
                  { label: 'Avg (ms)', stroke: CHART_PALETTE[1], values: chartData.avgLatency },
                  { label: 'P95 (ms)', stroke: CHART_PALETTE[3], values: chartData.p95Latency },
                ]}
              />
            </Col>
            <Col xs={24} lg={8}>
              <UPlotTimeSeriesChart
                title="Error Rate"
                unit="%"
                timestamps={chartData.timestamps}
                series={[{ label: 'Error %', stroke: CHART_PALETTE[4], values: chartData.errorRate }]}
              />
            </Col>
          </Row>
        )}
      </Card>

      {/* Service Dependencies & Identity */}
      <Row gutter={[14, 14]}>
        <Col xs={24} lg={14}>
          <Card
            size="small"
            title="Service Dependencies (1-Hop)"
            extra={
              <Link to={`/topology?focusService=${encodeURIComponent(decodedService)}`}>
                Open Topology Map
              </Link>
            }
          >
            {topologyQuery.isLoading ? (
              <TelemetrySkeleton variant="table" count={4} label="Loading dependencies" />
            ) : topologyQuery.isError ? (
              <Alert
                type="error"
                showIcon
                message="Dependency data unavailable"
                action={
                  <Button size="small" onClick={() => void topologyQuery.refetch()}>
                    Retry
                  </Button>
                }
              />
            ) : incomingEdges.length === 0 && outgoingEdges.length === 0 ? (
              <Empty
                image={Empty.PRESENTED_IMAGE_SIMPLE}
                description="No incoming or outgoing dependency edges recorded in this window."
              />
            ) : (
              <Table<TopologyEdgeItem>
                size="small"
                rowKey="id"
                pagination={false}
                dataSource={[...incomingEdges, ...outgoingEdges]}
                columns={[
                  {
                    title: 'Direction',
                    key: 'dir',
                    render: (_, e) => (
                      <Tag color={e.source === decodedService ? 'blue' : 'purple'}>
                        {e.source === decodedService ? 'Outgoing' : 'Incoming'}
                      </Tag>
                    ),
                  },
                  {
                    title: 'Peer',
                    key: 'peer',
                    render: (_, e) => {
                      const peer = e.source === decodedService ? e.target : e.source;
                      return e.dependencyType === 'SERVICE' ? (
                        <Link to={`/services/${encodeURIComponent(peer)}`}>{peer}</Link>
                      ) : (
                        <Typography.Text className="pt-mono">{peer}</Typography.Text>
                      );
                    },
                  },
                  { title: 'Type', dataIndex: 'dependencyType', render: (t: string) => <Tag>{t}</Tag> },
                  { title: 'P95', dataIndex: 'p95LatencyMs', align: 'right', render: (v: number) => `${v.toFixed(1)} ms` },
                  { title: 'Error %', dataIndex: 'errorRate', align: 'right', render: (v: number) => `${v.toFixed(2)}%` },
                ]}
              />
            )}
          </Card>
        </Col>

        <Col xs={24} lg={10}>
          <Card size="small" title="Service Identity & Investigations">
            <Descriptions size="small" column={1} bordered style={{ marginBottom: 12 }}>
              <Descriptions.Item label="Service Name">
                <Typography.Text strong className="pt-mono">{decodedService}</Typography.Text>
              </Descriptions.Item>
              <Descriptions.Item label="Environment">
                {serviceSummary?.environment ?? envParam ?? 'All environments'}
              </Descriptions.Item>
              <Descriptions.Item label="Control Plane">
                <Link to="/applications">Manage Applications &amp; API Keys</Link>
              </Descriptions.Item>
            </Descriptions>

            <Space wrap size={[8, 8]}>
              <Button size="small" icon={<NodeIndexOutlined />} onClick={() => navigate(`/traces?service=${encodeURIComponent(decodedService)}`)}>
                Traces
              </Button>
              <Button size="small" icon={<BugOutlined />} onClick={() => navigate(`/errors?service=${encodeURIComponent(decodedService)}`)}>
                Errors
              </Button>
              <Button size="small" icon={<FileTextOutlined />} onClick={() => navigate(`/logs?service=${encodeURIComponent(decodedService)}`)}>
                Logs
              </Button>
              <Button size="small" icon={<AlertOutlined />} onClick={() => navigate('/alerts')}>
                Alerts
              </Button>
              <Button size="small" icon={<FundOutlined />} onClick={() => navigate(`/profiling?service=${encodeURIComponent(decodedService)}`)}>
                Profiling
              </Button>
              <Button size="small" icon={<DashboardOutlined />} onClick={() => navigate('/jvm')}>
                JVM
              </Button>
              <Button size="small" icon={<CloudServerOutlined />} onClick={() => navigate('/infrastructure')}>
                Infrastructure
              </Button>
              <Button size="small" icon={<DatabaseOutlined />} onClick={() => navigate('/databases')}>
                Databases
              </Button>
            </Space>
          </Card>
        </Col>
      </Row>

      {/* Recent Errors & Deployments */}
      <Row gutter={[14, 14]}>
        <Col xs={24} lg={12}>
          <Card size="small" title="Recent Error Groups">
            {errorsQuery.isLoading ? (
              <TelemetrySkeleton variant="table" count={3} label="Loading service errors" />
            ) : (errorsQuery.data?.items?.length ?? 0) === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No error groups for this service." />
            ) : (
              <Space direction="vertical" size={8} style={{ width: '100%' }}>
                {(errorsQuery.data?.items ?? []).map((err) => (
                  <div key={err.fingerprint} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                    <Typography.Text className="pt-mono" style={{ fontSize: 12 }}>
                      {err.exceptionType}
                    </Typography.Text>
                    <Tag color="error">{err.occurrenceCount.toLocaleString()}</Tag>
                  </div>
                ))}
              </Space>
            )}
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card size="small" title="Recent Deployments">
            {deploymentsQuery.isLoading ? (
              <TelemetrySkeleton variant="table" count={3} label="Loading service deployments" />
            ) : (deploymentsQuery.data?.length ?? 0) === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No deployment markers recorded for this service." />
            ) : (
              <Space direction="vertical" size={8} style={{ width: '100%' }}>
                {(deploymentsQuery.data ?? []).map((dep) => (
                  <div key={dep.id} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                    <Typography.Text className="pt-mono" style={{ fontSize: 12 }}>
                      {dep.version} ({dep.environment})
                    </Typography.Text>
                    <Tag color="blue">{dep.status}</Tag>
                  </div>
                ))}
              </Space>
            )}
          </Card>
        </Col>
      </Row>
    </Space>
  );
};
