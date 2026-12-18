import React, { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Empty,
  Row,
  Select,
  Space,
  Spin,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import {
  ApiOutlined,
  DashboardOutlined,
  DatabaseOutlined,
  InfoCircleOutlined,
  ReloadOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { apiClient, type ApiErrorPayload, type JvmTimeseriesPointItem } from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';

const WINDOW_OPTIONS = [
  { label: 'Last 15m', value: 15 },
  { label: 'Last 1h', value: 60 },
  { label: 'Last 6h', value: 360 },
  { label: 'Last 24h', value: 1440 },
  { label: 'Last 7d', value: 10080 },
];

function bytesToMb(bytes: number | null | undefined): number | null {
  if (bytes === null || bytes === undefined || !Number.isFinite(bytes)) return null;
  return Number((bytes / (1024 * 1024)).toFixed(1));
}

function buildSeries(
  points: JvmTimeseriesPointItem[],
  extractor: (pt: JvmTimeseriesPointItem) => number | null,
): { timestamps: number[]; values: number[]; hasData: boolean } {
  const filtered = points.filter((p) => extractor(p) !== null && extractor(p) !== undefined);
  return {
    timestamps: filtered.map((p) => Math.floor(new Date(p.timestamp).getTime() / 1000)),
    values: filtered.map((p) => Number(extractor(p) ?? 0)),
    hasData: filtered.length > 0,
  };
}

export const JvmDiagnosticsPage: React.FC = () => {
  const [windowMins, setWindowMins] = useState<number>(60);
  const [selectedService, setSelectedService] = useState<string | undefined>(undefined);
  const [selectedEnvironment, setSelectedEnvironment] = useState<string | undefined>(undefined);

  const timeRange = useMemo(() => {
    const to = new Date();
    const from = new Date(to.getTime() - windowMins * 60 * 1000);
    return { from: from.toISOString(), to: to.toISOString() };
  }, [windowMins]);

  const servicesQuery = useQuery({
    queryKey: ['jvm', 'services', windowMins],
    queryFn: () => apiClient.getJvmServices(timeRange),
  });

  const overviewQuery = useQuery({
    queryKey: ['jvm', 'overview', selectedService, selectedEnvironment, windowMins],
    queryFn: () =>
      apiClient.getJvmOverview({
        serviceName: selectedService,
        environment: selectedEnvironment,
        ...timeRange,
      }),
  });

  const services = servicesQuery.data ?? [];
  const envOptions = useMemo(() => {
    const target = selectedService
      ? services.find((s) => s.serviceName === selectedService)
      : undefined;
    const envs = target
      ? target.environments
      : Array.from(new Set(services.flatMap((s) => s.environments))).sort();
    return envs.map((e) => ({ label: e, value: e }));
  }, [services, selectedService]);

  const overview = overviewQuery.data;
  const s = overview?.summary;
  const pts = overview?.timeseries ?? [];

  const heapUsedSeries = useMemo(() => buildSeries(pts, (p) => p.heapUsedMb), [pts]);
  const heapCommittedSeries = useMemo(() => buildSeries(pts, (p) => p.heapCommittedMb), [pts]);
  const nonHeapSeries = useMemo(() => buildSeries(pts, (p) => p.nonHeapUsedMb), [pts]);
  const gcPauseSeries = useMemo(() => buildSeries(pts, (p) => p.gcPauseAvgMs), [pts]);
  const threadSeries = useMemo(() => buildSeries(pts, (p) => p.liveThreads), [pts]);
  const cpuSeries = useMemo(() => buildSeries(pts, (p) => p.cpuPct), [pts]);
  const hikariActiveSeries = useMemo(() => buildSeries(pts, (p) => p.hikariActive), [pts]);
  const hikariIdleSeries = useMemo(() => buildSeries(pts, (p) => p.hikariIdle), [pts]);
  const tomcatBusySeries = useMemo(() => buildSeries(pts, (p) => p.tomcatBusy), [pts]);
  const tomcatCurrentSeries = useMemo(() => buildSeries(pts, (p) => p.tomcatCurrent), [pts]);

  const refetchAll = () => {
    void servicesQuery.refetch();
    void overviewQuery.refetch();
  };

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="JVM & Pool Diagnostics"
        subtitle="Heap & non-heap memory, garbage collection pauses, thread pools, process CPU, HikariCP, and Tomcat metrics."
        badge={<Tag color="cyan">Runtime Telemetry</Tag>}
        actions={
          <Space>
            <Select
              aria-label="Time window"
              value={windowMins}
              options={WINDOW_OPTIONS}
              onChange={setWindowMins}
              style={{ width: 130 }}
            />
            <Button icon={<ReloadOutlined />} onClick={refetchAll}>
              Refresh
            </Button>
          </Space>
        }
        filters={
          <Space wrap>
            <Select
              allowClear
              placeholder="All JVM Services"
              value={selectedService}
              onChange={(val) => {
                setSelectedService(val);
                setSelectedEnvironment(undefined);
              }}
              options={services.map((svc) => ({ label: svc.serviceName, value: svc.serviceName }))}
              style={{ width: 220 }}
            />
            <Select
              allowClear
              placeholder="All Environments"
              value={selectedEnvironment}
              onChange={setSelectedEnvironment}
              options={envOptions}
              style={{ width: 180 }}
            />
          </Space>
        }
      />

      {overviewQuery.error && (
        <Alert
          type="error"
          showIcon
          message="Failed to load JVM diagnostics"
          description={
            (overviewQuery.error as unknown as ApiErrorPayload)?.message ||
            'Unable to query JVM telemetry from ClickHouse.'
          }
          action={
            <Button size="small" onClick={refetchAll}>
              Retry
            </Button>
          }
        />
      )}

      {overviewQuery.isLoading ? (
        <Card>
          <div style={{ textAlign: 'center', padding: 48 }}>
            <Spin />
          </div>
        </Card>
      ) : !overview || overview.sampleCount === 0 ? (
        <Card>
          <Empty description="No JVM, HikariCP, or Tomcat metrics ingested in the selected time window." />
        </Card>
      ) : (
        <>
          {/* Section 1: JVM Memory */}
          <Card
            title={
              <Space>
                <DashboardOutlined />
                <span>JVM Memory</span>
                <Tooltip title="OTel jvm.memory.used, jvm.memory.committed, and jvm.memory.limit across heap and non-heap pools.">
                  <InfoCircleOutlined style={{ opacity: 0.6 }} />
                </Tooltip>
              </Space>
            }
          >
            <Row gutter={[16, 16]}>
              <Col xs={12} md={6}>
                <MetricCard label="Heap Used" value={bytesToMb(s?.heapUsedBytes)} decimals={1} suffix="MB" tone="accent" />
              </Col>
              <Col xs={12} md={6}>
                <MetricCard label="Heap Committed" value={bytesToMb(s?.heapCommittedBytes)} decimals={1} suffix="MB" />
              </Col>
              <Col xs={12} md={6}>
                <MetricCard label="Heap Max" value={bytesToMb(s?.heapMaxBytes)} decimals={1} suffix="MB" />
              </Col>
              <Col xs={12} md={6}>
                <MetricCard
                  label="Heap Utilization"
                  value={s?.memoryUtilizationPct ?? null}
                  decimals={1}
                  suffix="%"
                  tone={s?.memoryUtilizationPct != null && s.memoryUtilizationPct > 85 ? 'danger' : 'success'}
                />
              </Col>
            </Row>
            <div style={{ marginTop: 16 }}>
              {heapUsedSeries.hasData ? (
                <UPlotTimeSeriesChart
                  title="JVM Memory Pools (MB)"
                  timestamps={heapUsedSeries.timestamps}
                  unit="MB"
                  series={[
                    { label: 'Heap Used', stroke: '#6366f1', values: heapUsedSeries.values },
                    ...(heapCommittedSeries.hasData
                      ? [{ label: 'Heap Committed', stroke: '#10b981', values: heapCommittedSeries.values }]
                      : []),
                    ...(nonHeapSeries.hasData
                      ? [{ label: 'Non-Heap Used', stroke: '#f59e0b', values: nonHeapSeries.values }]
                      : []),
                  ]}
                />
              ) : (
                <Empty description="Heap memory time-series unavailable." />
              )}
            </div>
          </Card>

          {/* Section 2 & 3: Garbage Collection + Threads & Process CPU */}
          <Row gutter={[16, 16]}>
            <Col xs={24} lg={12}>
              <Card
                title={
                  <Space>
                    <ThunderboltOutlined />
                    <span>Garbage Collection</span>
                    <Tooltip title="Aggregated from OTel jvm.gc.duration histogram.">
                      <InfoCircleOutlined style={{ opacity: 0.6 }} />
                    </Tooltip>
                  </Space>
                }
              >
                <Row gutter={[12, 12]} style={{ marginBottom: 16 }}>
                  <Col span={12}>
                    <MetricCard label="GC Pause Count" value={s?.gcPauseCount ?? null} />
                  </Col>
                  <Col span={12}>
                    <MetricCard
                      label="Avg GC Pause"
                      value={s?.gcPauseAvgMs ?? null}
                      decimals={2}
                      suffix="ms"
                      tone={s?.gcPauseAvgMs != null && s.gcPauseAvgMs > 100 ? 'warning' : 'neutral'}
                    />
                  </Col>
                </Row>
                {gcPauseSeries.hasData ? (
                  <UPlotTimeSeriesChart
                    title="GC Pause Avg (ms)"
                    timestamps={gcPauseSeries.timestamps}
                    unit="ms"
                    series={[{ label: 'Avg Pause (ms)', stroke: '#ef4444', values: gcPauseSeries.values }]}
                  />
                ) : (
                  <Empty description="No GC pause histograms recorded in this window." />
                )}
              </Card>
            </Col>

            <Col xs={24} lg={12}>
              <Card
                title={
                  <Space>
                    <ApiOutlined />
                    <span>Threads & Process CPU</span>
                    <Tooltip title="OTel jvm.thread.count, jvm.cpu.recent_utilization, jvm.cpu.count, and jvm.class.count.">
                      <InfoCircleOutlined style={{ opacity: 0.6 }} />
                    </Tooltip>
                  </Space>
                }
              >
                <Row gutter={[12, 12]} style={{ marginBottom: 16 }}>
                  <Col span={8}>
                    <MetricCard label="Live Threads" value={s?.liveThreads ?? null} />
                  </Col>
                  <Col span={8}>
                    <MetricCard label="Daemon Threads" value={s?.daemonThreads ?? null} />
                  </Col>
                  <Col span={8}>
                    <MetricCard label="Process CPU" value={s?.processCpuUtilizationPct ?? null} decimals={1} suffix="%" />
                  </Col>
                </Row>
                <Space style={{ marginBottom: 12 }}>
                  <Tag>CPU Cores: {s?.cpuCount ?? 'Unavailable'}</Tag>
                  <Tag>Loaded Classes: {s?.loadedClasses ?? 'Unavailable'}</Tag>
                  <Tag>Non-Heap: {bytesToMb(s?.nonHeapUsedBytes) !== null ? `${bytesToMb(s?.nonHeapUsedBytes)} MB` : 'Unavailable'}</Tag>
                </Space>
                {threadSeries.hasData || cpuSeries.hasData ? (
                  <UPlotTimeSeriesChart
                    title={cpuSeries.hasData ? 'Process CPU (%)' : 'Live Threads'}
                    timestamps={cpuSeries.hasData ? cpuSeries.timestamps : threadSeries.timestamps}
                    unit={cpuSeries.hasData ? '%' : undefined}
                    series={
                      cpuSeries.hasData
                        ? [{ label: 'Process CPU %', stroke: '#06b6d4', values: cpuSeries.values }]
                        : [{ label: 'Live Threads', stroke: '#8b5cf6', values: threadSeries.values }]
                    }
                  />
                ) : (
                  <Empty description="Thread and CPU time-series unavailable." />
                )}
              </Card>
            </Col>
          </Row>

          {/* Section 4 & 5: HikariCP + Tomcat */}
          <Row gutter={[16, 16]}>
            <Col xs={24} lg={12}>
              <Card
                title={
                  <Space>
                    <DatabaseOutlined />
                    <span>HikariCP Connection Pool</span>
                  </Space>
                }
              >
                <Row gutter={[12, 12]} style={{ marginBottom: 16 }}>
                  <Col span={6}>
                    <MetricCard label="Active" value={s?.hikariActiveConnections ?? null} decimals={0} />
                  </Col>
                  <Col span={6}>
                    <MetricCard label="Idle" value={s?.hikariIdleConnections ?? null} decimals={0} />
                  </Col>
                  <Col span={6}>
                    <MetricCard
                      label="Pending"
                      value={s?.hikariPendingThreads ?? null}
                      decimals={0}
                      tone={s?.hikariPendingThreads != null && s.hikariPendingThreads > 0 ? 'danger' : 'neutral'}
                    />
                  </Col>
                  <Col span={6}>
                    <MetricCard label="Timeouts" value={s?.hikariConnectionTimeouts ?? null} decimals={0} />
                  </Col>
                </Row>
                {hikariActiveSeries.hasData ? (
                  <UPlotTimeSeriesChart
                    title="HikariCP Connections"
                    timestamps={hikariActiveSeries.timestamps}
                    series={[
                      { label: 'Active', stroke: '#6366f1', values: hikariActiveSeries.values },
                      ...(hikariIdleSeries.hasData
                        ? [{ label: 'Idle', stroke: '#10b981', values: hikariIdleSeries.values }]
                        : []),
                    ]}
                  />
                ) : (
                  <Empty description="HikariCP metrics not reported for this service/window." />
                )}
              </Card>
            </Col>

            <Col xs={24} lg={12}>
              <Card
                title={
                  <Space>
                    <Typography.Text strong>Tomcat Thread Pool</Typography.Text>
                    <Tooltip title="Requires server.tomcat.mbeanregistry.enabled=true on Spring Boot Tomcat services.">
                      <InfoCircleOutlined style={{ opacity: 0.6 }} />
                    </Tooltip>
                  </Space>
                }
              >
                <Row gutter={[12, 12]} style={{ marginBottom: 16 }}>
                  <Col span={6}>
                    <MetricCard label="Busy" value={s?.tomcatBusyThreads ?? null} decimals={0} />
                  </Col>
                  <Col span={6}>
                    <MetricCard label="Current" value={s?.tomcatCurrentThreads ?? null} decimals={0} />
                  </Col>
                  <Col span={6}>
                    <MetricCard label="Max" value={s?.tomcatMaxThreads ?? null} decimals={0} />
                  </Col>
                  <Col span={6}>
                    <MetricCard label="Conns" value={s?.tomcatCurrentConnections ?? null} decimals={0} />
                  </Col>
                </Row>
                {tomcatBusySeries.hasData || tomcatCurrentSeries.hasData ? (
                  <UPlotTimeSeriesChart
                    title="Tomcat Threads"
                    timestamps={tomcatCurrentSeries.hasData ? tomcatCurrentSeries.timestamps : tomcatBusySeries.timestamps}
                    series={[
                      ...(tomcatBusySeries.hasData
                        ? [{ label: 'Busy', stroke: '#f59e0b', values: tomcatBusySeries.values }]
                        : []),
                      ...(tomcatCurrentSeries.hasData
                        ? [{ label: 'Current', stroke: '#3b82f6', values: tomcatCurrentSeries.values }]
                        : []),
                    ]}
                  />
                ) : (
                  <Empty description="Tomcat pool metrics not reported for this service/window." />
                )}
              </Card>
            </Col>
          </Row>
        </>
      )}
    </Space>
  );
};
