import React, { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Drawer,
  Empty,
  Input,
  Row,
  Select,
  Space,
  Spin,
  Table,
  Tabs,
  Tag,
  Typography,
} from 'antd';
import {
  CloudServerOutlined,
  ContainerOutlined,
  DeploymentUnitOutlined,
  FileTextOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import {
  apiClient,
  type ApiErrorPayload,
  type ContainerSummaryItem,
  type HostSummaryItem,
  type InfraMetricPointItem,
} from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';

const WINDOW_OPTIONS = [
  { label: 'Last 15m', value: 15 },
  { label: 'Last 1h', value: 60 },
  { label: 'Last 6h', value: 360 },
  { label: 'Last 24h', value: 1440 },
];

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  const idx = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)));
  const value = bytes / Math.pow(1024, idx);
  return `${value.toFixed(value >= 100 || idx === 0 ? 0 : 1)} ${units[idx]}`;
}

function buildMetricSeries(
  points: InfraMetricPointItem[],
  metricPrefix: string,
): { timestamps: number[]; values: number[] } {
  const filtered = points
    .filter((p) => p.metricName.includes(metricPrefix))
    .sort((a, b) => new Date(a.timestamp).getTime() - new Date(b.timestamp).getTime());
  const byBucket = new Map<number, number[]>();
  for (const pt of filtered) {
    const sec = Math.floor(new Date(pt.timestamp).getTime() / 1000);
    const arr = byBucket.get(sec) ?? [];
    arr.push(pt.avgValue);
    byBucket.set(sec, arr);
  }
  const timestamps = Array.from(byBucket.keys()).sort((a, b) => a - b);
  const values = timestamps.map((ts) => {
    const arr = byBucket.get(ts) ?? [0];
    return Number((arr.reduce((s, v) => s + v, 0) / arr.length).toFixed(2));
  });
  return { timestamps, values };
}

export const InfrastructurePage: React.FC = () => {
  const navigate = useNavigate();
  const [windowMins, setWindowMins] = useState<number>(60);
  const [search, setSearch] = useState<string>('');
  const [selectedHostFilter, setSelectedHostFilter] = useState<string | undefined>(undefined);
  const [drawerHost, setDrawerHost] = useState<HostSummaryItem | null>(null);
  const [drawerContainer, setDrawerContainer] = useState<ContainerSummaryItem | null>(null);

  const timeRange = useMemo(() => {
    const to = new Date();
    const from = new Date(to.getTime() - windowMins * 60 * 1000);
    return { from: from.toISOString(), to: to.toISOString() };
  }, [windowMins]);

  const hostsQuery = useQuery({
    queryKey: ['infra', 'hosts', search, windowMins],
    queryFn: () => apiClient.getInfraHosts({ search: search || undefined, ...timeRange }),
  });

  const containersQuery = useQuery({
    queryKey: ['infra', 'containers', selectedHostFilter, search, windowMins],
    queryFn: () =>
      apiClient.getInfraContainers({
        hostName: selectedHostFilter,
        search: search || undefined,
        ...timeRange,
      }),
  });

  const topologyQuery = useQuery({
    queryKey: ['infra', 'topology', windowMins],
    queryFn: () => apiClient.getInfraTopology(timeRange),
  });

  const hostMetricsQuery = useQuery({
    queryKey: ['infra', 'hostMetrics', drawerHost?.hostName, windowMins],
    queryFn: () =>
      apiClient.getInfraHostMetrics(drawerHost!.hostName, timeRange),
    enabled: Boolean(drawerHost),
  });

  const containerMetricsQuery = useQuery({
    queryKey: ['infra', 'containerMetrics', drawerContainer?.containerName, windowMins],
    queryFn: () =>
      apiClient.getInfraContainerMetrics(drawerContainer!.containerName, timeRange),
    enabled: Boolean(drawerContainer),
  });

  const hosts = hostsQuery.data ?? [];
  const containers = containersQuery.data ?? [];
  const topology = topologyQuery.data;

  const avgHostCpu = hosts.length
    ? hosts.reduce((acc, h) => acc + h.cpuUtilizationPct, 0) / hosts.length
    : null;
  const avgHostMem = hosts.length
    ? hosts.reduce((acc, h) => acc + h.memoryUtilizationPct, 0) / hosts.length
    : null;

  const hostCpuSeries = useMemo(
    () => buildMetricSeries(hostMetricsQuery.data ?? [], 'cpu'),
    [hostMetricsQuery.data],
  );
  const hostMemSeries = useMemo(
    () => buildMetricSeries(hostMetricsQuery.data ?? [], 'memory'),
    [hostMetricsQuery.data],
  );
  const containerCpuSeries = useMemo(
    () => buildMetricSeries(containerMetricsQuery.data ?? [], 'cpu'),
    [containerMetricsQuery.data],
  );
  const containerMemSeries = useMemo(
    () => buildMetricSeries(containerMetricsQuery.data ?? [], 'memory'),
    [containerMetricsQuery.data],
  );

  const refetchAll = () => {
    void hostsQuery.refetch();
    void containersQuery.refetch();
    void topologyQuery.refetch();
  };

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Infrastructure & Containers"
        subtitle="Host CPU, memory, load, disk/network I/O, Docker container metrics, and host-to-service topology."
        badge={<Tag color="geekblue">Phase 8A</Tag>}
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
            <Input.Search
              allowClear
              placeholder="Filter hosts or containers..."
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              style={{ width: 260 }}
            />
            <Select
              allowClear
              placeholder="Filter containers by host"
              value={selectedHostFilter}
              onChange={setSelectedHostFilter}
              options={hosts.map((h) => ({ label: h.hostName, value: h.hostName }))}
              style={{ width: 220 }}
            />
          </Space>
        }
      />

      <Alert
        type="info"
        showIcon
        message="Host Telemetry Scope"
        description="In Docker Desktop (macOS/Windows), hostmetrics reports the Docker Desktop Linux VM and container filesystem stats rather than the physical workstation OS. Disk and network I/O values represent non-negative window deltas."
      />

      {(hostsQuery.error || containersQuery.error) && (
        <Alert
          type="error"
          showIcon
          message="Failed to load infrastructure telemetry"
          description={
            ((hostsQuery.error || containersQuery.error) as unknown as ApiErrorPayload)?.message ||
            'Unable to query infrastructure metrics.'
          }
          action={
            <Button size="small" onClick={refetchAll}>
              Retry
            </Button>
          }
        />
      )}

      <Row gutter={[16, 16]}>
        <Col xs={12} md={6}>
          <MetricCard
            label="Active Hosts"
            value={hosts.length}
            tone="accent"
            prefix={<CloudServerOutlined />}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Running Containers"
            value={containers.length}
            tone="success"
            prefix={<ContainerOutlined />}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Avg Host CPU"
            value={avgHostCpu}
            decimals={1}
            suffix="%"
            tone={avgHostCpu !== null && avgHostCpu > 80 ? 'danger' : 'neutral'}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Avg Host Memory"
            value={avgHostMem}
            decimals={1}
            suffix="%"
            tone={avgHostMem !== null && avgHostMem > 85 ? 'warning' : 'neutral'}
          />
        </Col>
      </Row>

      <Card>
        <Tabs
          defaultActiveKey="hosts"
          items={[
            {
              key: 'hosts',
              label: (
                <span>
                  <CloudServerOutlined /> Hosts ({hosts.length})
                </span>
              ),
              children: hostsQuery.isLoading ? (
                <div style={{ textAlign: 'center', padding: 40 }}>
                  <Spin />
                </div>
              ) : hosts.length === 0 ? (
                <Empty description="No host metrics ingested in the selected window." />
              ) : (
                <Table<HostSummaryItem>
                  rowKey="hostName"
                  dataSource={hosts}
                  pagination={{ pageSize: 10 }}
                  onRow={(record) => ({
                    onClick: () => setDrawerHost(record),
                    style: { cursor: 'pointer' },
                  })}
                  columns={[
                    {
                      title: 'Host',
                      dataIndex: 'hostName',
                      render: (v: string) => (
                        <Space size={6}>
                          <Typography.Text strong>{v}</Typography.Text>
                          {(v === 'docker-desktop' || v.includes('docker') || v === 'local-host') && (
                            <Tag color="purple">Docker Desktop Linux VM</Tag>
                          )}
                        </Space>
                      ),
                    },
                    {
                      title: 'CPU %',
                      dataIndex: 'cpuUtilizationPct',
                      render: (v: number) => (
                        <Tag color={v > 85 ? 'red' : v > 65 ? 'orange' : 'green'}>
                          {v.toFixed(1)}%
                        </Tag>
                      ),
                    },
                    {
                      title: 'Memory %',
                      dataIndex: 'memoryUtilizationPct',
                      render: (v: number) => `${v.toFixed(1)}%`,
                    },
                    {
                      title: 'Load (1m / 5m / 15m)',
                      render: (_, r) =>
                        `${r.load1m.toFixed(2)} / ${r.load5m.toFixed(2)} / ${r.load15m.toFixed(2)}`,
                    },
                    {
                      title: 'Disk / Net I/O (Window Delta)',
                      render: (_, r) =>
                        `${formatBytes(r.diskIoBytes)} / ${formatBytes(r.networkIoBytes)}`,
                    },
                    {
                      title: 'Processes',
                      dataIndex: 'processCount',
                      render: (v: number | null | undefined) =>
                        v === null || v === undefined ? (
                          <Tag color="default">Unavailable</Tag>
                        ) : (
                          v
                        ),
                    },
                    {
                      title: 'Containers',
                      dataIndex: 'containerCount',
                    },
                    {
                      title: 'Services',
                      dataIndex: 'services',
                      render: (svcs: string[]) =>
                        svcs && svcs.length > 0 ? (
                          <Space wrap size={4}>
                            {svcs.map((s) => (
                              <Tag key={s} color="blue">
                                {s}
                              </Tag>
                            ))}
                          </Space>
                        ) : (
                          <Typography.Text type="secondary">—</Typography.Text>
                        ),
                    },
                  ]}
                />
              ),
            },
            {
              key: 'containers',
              label: (
                <span>
                  <ContainerOutlined /> Containers ({containers.length})
                </span>
              ),
              children: containersQuery.isLoading ? (
                <div style={{ textAlign: 'center', padding: 40 }}>
                  <Spin />
                </div>
              ) : containers.length === 0 ? (
                <Empty description="No container metrics ingested in the selected window." />
              ) : (
                <Table<ContainerSummaryItem>
                  rowKey={(r) => `${r.hostName}-${r.containerName}`}
                  dataSource={containers}
                  pagination={{ pageSize: 12 }}
                  onRow={(record) => ({
                    onClick: () => setDrawerContainer(record),
                    style: { cursor: 'pointer' },
                  })}
                  columns={[
                    {
                      title: 'Container',
                      dataIndex: 'containerName',
                      render: (v: string, r) => (
                        <div>
                          <Typography.Text strong>{v}</Typography.Text>
                          {r.imageName && (
                            <div>
                              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                {r.imageName}
                              </Typography.Text>
                            </div>
                          )}
                        </div>
                      ),
                    },
                    { title: 'Host', dataIndex: 'hostName' },
                    {
                      title: 'CPU %',
                      dataIndex: 'cpuUtilizationPct',
                      render: (v: number) => `${v.toFixed(1)}%`,
                    },
                    {
                      title: 'Memory',
                      render: (_, r) =>
                        `${r.memoryPercent.toFixed(1)}% (${formatBytes(r.memoryUsageBytes)})`,
                    },
                    {
                      title: 'Net RX / TX',
                      render: (_, r) => `${formatBytes(r.rxBytes)} / ${formatBytes(r.txBytes)}`,
                    },
                    {
                      title: 'Linked Service',
                      dataIndex: 'serviceName',
                      render: (v?: string | null) =>
                        v ? <Tag color="blue">{v}</Tag> : <Typography.Text type="secondary">—</Typography.Text>,
                    },
                  ]}
                />
              ),
            },
            {
              key: 'topology',
              label: (
                <span>
                  <DeploymentUnitOutlined /> Infrastructure Topology
                </span>
              ),
              children: topologyQuery.isLoading ? (
                <div style={{ textAlign: 'center', padding: 40 }}>
                  <Spin />
                </div>
              ) : !topology || topology.serviceLinks.length === 0 ? (
                <Empty description="No host-container-service links observed yet." />
              ) : (
                <Table
                  rowKey={(r) => `${r.hostName}-${r.containerName}-${r.serviceName}`}
                  dataSource={topology.serviceLinks}
                  pagination={{ pageSize: 12 }}
                  columns={[
                    {
                      title: 'Service',
                      dataIndex: 'serviceName',
                      render: (v: string) => <Tag color="blue">{v}</Tag>,
                    },
                    { title: 'Host', dataIndex: 'hostName' },
                    { title: 'Container', dataIndex: 'containerName' },
                    {
                      title: 'Actions',
                      render: (_, r) => (
                        <Space>
                          <Button
                            size="small"
                            icon={<FileTextOutlined />}
                            onClick={() =>
                              navigate(`/logs?service=${encodeURIComponent(r.serviceName)}`)
                            }
                          >
                            Logs
                          </Button>
                          <Button size="small" onClick={() => navigate('/services')}>
                            Service
                          </Button>
                        </Space>
                      ),
                    },
                  ]}
                />
              ),
            },
          ]}
        />
      </Card>

      <Drawer
        title={drawerHost ? `Host Metrics: ${drawerHost.hostName}` : 'Host Metrics'}
        width={680}
        open={Boolean(drawerHost)}
        onClose={() => setDrawerHost(null)}
        extra={
          drawerHost && (
            <Button
              size="small"
              icon={<FileTextOutlined />}
              onClick={() => navigate(`/logs?hostName=${encodeURIComponent(drawerHost.hostName)}`)}
            >
              View Host Logs
            </Button>
          )
        }
      >
        {hostMetricsQuery.isLoading ? (
          <Spin />
        ) : (
          <Space direction="vertical" size={16} style={{ width: '100%' }}>
            <UPlotTimeSeriesChart
              title="Host CPU Metrics"
              timestamps={hostCpuSeries.timestamps}
              series={[{ label: 'CPU', stroke: '#6366f1', values: hostCpuSeries.values }]}
            />
            <UPlotTimeSeriesChart
              title="Host Memory Metrics"
              timestamps={hostMemSeries.timestamps}
              series={[{ label: 'Memory', stroke: '#10b981', values: hostMemSeries.values }]}
            />
          </Space>
        )}
      </Drawer>

      <Drawer
        title={drawerContainer ? `Container: ${drawerContainer.containerName}` : 'Container Metrics'}
        width={680}
        open={Boolean(drawerContainer)}
        onClose={() => setDrawerContainer(null)}
      >
        {containerMetricsQuery.isLoading ? (
          <Spin />
        ) : (
          <Space direction="vertical" size={16} style={{ width: '100%' }}>
            <UPlotTimeSeriesChart
              title="Container CPU Utilization (%)"
              timestamps={containerCpuSeries.timestamps}
              series={[{ label: 'CPU %', stroke: '#6366f1', values: containerCpuSeries.values }]}
              unit="%"
            />
            <UPlotTimeSeriesChart
              title="Container Memory"
              timestamps={containerMemSeries.timestamps}
              series={[{ label: 'Memory', stroke: '#f59e0b', values: containerMemSeries.values }]}
            />
          </Space>
        )}
      </Drawer>
    </Space>
  );
};
