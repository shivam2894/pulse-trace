import React, { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Descriptions,
  Drawer,
  Empty,
  Input,
  Row,
  Select,
  Space,
  Spin,
  Table,
  Tag,
  Typography,
} from 'antd';
import {
  ApartmentOutlined,
  ClearOutlined,
  FileTextOutlined,
  ReloadOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { apiClient, type ApiErrorPayload, type LogRecordItem } from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';

const SEVERITY_OPTIONS = [
  { label: 'All Severities', value: '' },
  { label: 'DEBUG', value: 'DEBUG' },
  { label: 'INFO', value: 'INFO' },
  { label: 'WARN', value: 'WARN' },
  { label: 'ERROR', value: 'ERROR' },
  { label: 'FATAL', value: 'FATAL' },
];

const WINDOW_OPTIONS = [
  { label: 'Last 15m', value: 15 },
  { label: 'Last 1h', value: 60 },
  { label: 'Last 6h', value: 360 },
  { label: 'Last 24h', value: 1440 },
];

function severityColor(sev: string): string {
  const s = (sev || '').toUpperCase();
  if (s === 'FATAL' || s === 'ERROR') return 'red';
  if (s === 'WARN' || s === 'WARNING') return 'orange';
  if (s === 'DEBUG' || s === 'TRACE') return 'default';
  return 'blue';
}

export const LogsPage: React.FC = () => {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();

  const [windowMins, setWindowMins] = useState<number>(60);
  const [service, setService] = useState<string>(searchParams.get('service') ?? '');
  const [environment, setEnvironment] = useState<string>(searchParams.get('environment') ?? '');
  const [severity, setSeverity] = useState<string>(searchParams.get('severity') ?? '');
  const [search, setSearch] = useState<string>(searchParams.get('search') ?? '');
  const [traceId, setTraceId] = useState<string>(searchParams.get('traceId') ?? '');
  const [hostName, setHostName] = useState<string>(searchParams.get('hostName') ?? '');
  const [offset, setOffset] = useState<number>(0);
  const [selectedLog, setSelectedLog] = useState<LogRecordItem | null>(null);
  const limit = 50;

  const timeRange = useMemo(() => {
    const to = new Date();
    const from = new Date(to.getTime() - windowMins * 60 * 1000);
    return { from: from.toISOString(), to: to.toISOString() };
  }, [windowMins]);

  const logsQuery = useQuery({
    queryKey: [
      'logs',
      'search',
      service,
      environment,
      severity,
      search,
      traceId,
      hostName,
      offset,
      windowMins,
    ],
    queryFn: () =>
      apiClient.searchLogs({
        service: service || undefined,
        environment: environment || undefined,
        severity: severity || undefined,
        search: search || undefined,
        traceId: traceId || undefined,
        hostName: hostName || undefined,
        ...timeRange,
        limit,
        offset,
      }),
  });

  const histogramQuery = useQuery({
    queryKey: ['logs', 'histogram', service, environment, severity, search, windowMins],
    queryFn: () =>
      apiClient.getLogHistogram({
        service: service || undefined,
        environment: environment || undefined,
        severity: severity || undefined,
        search: search || undefined,
        ...timeRange,
      }),
  });

  const logs = logsQuery.data?.logs ?? [];
  const totalCount = logsQuery.data?.totalCount ?? 0;
  const hasMore = logsQuery.data?.hasMore ?? false;
  const buckets = histogramQuery.data ?? [];

  const histogramChart = useMemo(() => {
    const sorted = [...buckets].sort(
      (a, b) => new Date(a.bucket).getTime() - new Date(b.bucket).getTime(),
    );
    return {
      timestamps: sorted.map((b) => Math.floor(new Date(b.bucket).getTime() / 1000)),
      info: sorted.map((b) => b.infoCount),
      warn: sorted.map((b) => b.warnCount),
      error: sorted.map((b) => b.errorCount + b.fatalCount),
    };
  }, [buckets]);

  const totalErrors = buckets.reduce((acc, b) => acc + b.errorCount + b.fatalCount, 0);
  const totalWarns = buckets.reduce((acc, b) => acc + b.warnCount, 0);

  const resetFilters = () => {
    setService('');
    setEnvironment('');
    setSeverity('');
    setSearch('');
    setTraceId('');
    setHostName('');
    setOffset(0);
  };

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Log Explorer"
        subtitle="Search application, container, and infrastructure logs with trace and span correlation."
        badge={<Tag color="cyan">Phase 8B</Tag>}
        actions={
          <Space>
            <Select
              aria-label="Log time window"
              value={windowMins}
              options={WINDOW_OPTIONS}
              onChange={(v) => {
                setWindowMins(v);
                setOffset(0);
              }}
              style={{ width: 130 }}
            />
            <Button
              icon={<ReloadOutlined />}
              onClick={() => {
                void logsQuery.refetch();
                void histogramQuery.refetch();
              }}
            >
              Refresh
            </Button>
          </Space>
        }
        filters={
          <Space wrap>
            <Input
              allowClear
              prefix={<SearchOutlined />}
              placeholder="Search log message..."
              value={search}
              onChange={(e) => {
                setSearch(e.target.value);
                setOffset(0);
              }}
              style={{ width: 230 }}
            />
            <Input
              allowClear
              placeholder="Service"
              value={service}
              onChange={(e) => {
                setService(e.target.value);
                setOffset(0);
              }}
              style={{ width: 150 }}
            />
            <Select
              aria-label="Severity filter"
              value={severity}
              options={SEVERITY_OPTIONS}
              onChange={(v) => {
                setSeverity(v);
                setOffset(0);
              }}
              style={{ width: 150 }}
            />
            <Input
              allowClear
              placeholder="Trace ID"
              value={traceId}
              onChange={(e) => {
                setTraceId(e.target.value);
                setOffset(0);
              }}
              style={{ width: 200 }}
            />
            <Input
              allowClear
              placeholder="Host"
              value={hostName}
              onChange={(e) => {
                setHostName(e.target.value);
                setOffset(0);
              }}
              style={{ width: 150 }}
            />
            <Button icon={<ClearOutlined />} onClick={resetFilters}>
              Clear
            </Button>
          </Space>
        }
      />

      {logsQuery.error && (
        <Alert
          type="error"
          showIcon
          message="Failed to search logs"
          description={
            (logsQuery.error as unknown as ApiErrorPayload)?.message || 'Unable to query ClickHouse logs.'
          }
          action={
            <Button size="small" onClick={() => logsQuery.refetch()}>
              Retry
            </Button>
          }
        />
      )}

      <Row gutter={[16, 16]}>
        <Col xs={12} md={6}>
          <MetricCard
            label="Matching Logs"
            value={totalCount}
            tone="accent"
            prefix={<FileTextOutlined />}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard label="Error / Fatal" value={totalErrors} tone={totalErrors > 0 ? 'danger' : 'neutral'} />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard label="Warnings" value={totalWarns} tone={totalWarns > 0 ? 'warning' : 'neutral'} />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard label="Page Size" value={logs.length} subtext={`Offset ${offset}`} />
        </Col>
      </Row>

      <Card size="small">
        <UPlotTimeSeriesChart
          title="Log Volume by Severity"
          timestamps={histogramChart.timestamps}
          height={150}
          series={[
            { label: 'Info', stroke: '#3b82f6', values: histogramChart.info },
            { label: 'Warn', stroke: '#f59e0b', values: histogramChart.warn },
            { label: 'Error/Fatal', stroke: '#ef4444', values: histogramChart.error },
          ]}
        />
      </Card>

      <Card
        title={`Log Records (${totalCount})`}
        extra={
          <Space>
            <Button
              size="small"
              disabled={offset === 0}
              onClick={() => setOffset((o) => Math.max(0, o - limit))}
            >
              Previous
            </Button>
            <Button
              size="small"
              disabled={!hasMore}
              onClick={() => setOffset((o) => o + limit)}
            >
              Next
            </Button>
          </Space>
        }
      >
        {logsQuery.isLoading ? (
          <div style={{ textAlign: 'center', padding: 40 }}>
            <Spin />
          </div>
        ) : logs.length === 0 ? (
          <Empty description="No logs matched your current filters." />
        ) : (
          <Table<LogRecordItem>
            rowKey={(r, idx) => `${r.timestamp}-${r.spanId}-${idx}`}
            dataSource={logs}
            pagination={false}
            size="small"
            onRow={(record) => ({
              onClick: () => setSelectedLog(record),
              style: { cursor: 'pointer' },
            })}
            columns={[
              {
                title: 'Timestamp',
                dataIndex: 'timestamp',
                width: 190,
                render: (v: string) => (
                  <Typography.Text code style={{ fontSize: 12 }}>
                    {new Date(v).toLocaleString()}
                  </Typography.Text>
                ),
              },
              {
                title: 'Severity',
                dataIndex: 'severityText',
                width: 95,
                render: (v: string) => <Tag color={severityColor(v)}>{v || 'INFO'}</Tag>,
              },
              {
                title: 'Service',
                dataIndex: 'serviceName',
                width: 150,
                render: (v: string) => (v ? <Tag color="blue">{v}</Tag> : '—'),
              },
              {
                title: 'Message',
                dataIndex: 'body',
                ellipsis: true,
              },
              {
                title: 'Trace',
                dataIndex: 'traceId',
                width: 150,
                render: (tid: string) =>
                  tid ? (
                    <Button
                      type="link"
                      size="small"
                      icon={<ApartmentOutlined />}
                      onClick={(e) => {
                        e.stopPropagation();
                        navigate(`/traces?traceId=${encodeURIComponent(tid)}`);
                      }}
                    >
                      {tid.slice(0, 8)}...
                    </Button>
                  ) : (
                    <Typography.Text type="secondary">—</Typography.Text>
                  ),
              },
            ]}
          />
        )}
      </Card>

      <Drawer
        title="Log Record Details"
        width={640}
        open={Boolean(selectedLog)}
        onClose={() => setSelectedLog(null)}
        extra={
          selectedLog?.traceId && (
            <Button
              type="primary"
              size="small"
              icon={<ApartmentOutlined />}
              onClick={() =>
                navigate(`/traces?traceId=${encodeURIComponent(selectedLog.traceId)}`)
              }
            >
              View Trace
            </Button>
          )
        }
      >
        {selectedLog && (
          <Space direction="vertical" size={16} style={{ width: '100%' }}>
            <Descriptions size="small" column={1} bordered>
              <Descriptions.Item label="Timestamp">{selectedLog.timestamp}</Descriptions.Item>
              <Descriptions.Item label="Severity">
                <Tag color={severityColor(selectedLog.severityText)}>
                  {selectedLog.severityText} ({selectedLog.severityNumber})
                </Tag>
              </Descriptions.Item>
              <Descriptions.Item label="Service">{selectedLog.serviceName || '—'}</Descriptions.Item>
              <Descriptions.Item label="Environment">{selectedLog.environment || '—'}</Descriptions.Item>
              <Descriptions.Item label="Host">{selectedLog.hostName || '—'}</Descriptions.Item>
              <Descriptions.Item label="Container">{selectedLog.containerName || '—'}</Descriptions.Item>
              <Descriptions.Item label="Trace ID">
                <code>{selectedLog.traceId || '—'}</code>
              </Descriptions.Item>
              <Descriptions.Item label="Span ID">
                <code>{selectedLog.spanId || '—'}</code>
              </Descriptions.Item>
            </Descriptions>

            <Card size="small" title="Log Body">
              <Typography.Paragraph copyable style={{ margin: 0, whiteSpace: 'pre-wrap' }}>
                {selectedLog.body}
              </Typography.Paragraph>
            </Card>

            <Card size="small" title="Log Attributes">
              {Object.keys(selectedLog.logAttributes ?? {}).length === 0 ? (
                <Typography.Text type="secondary">No log attributes</Typography.Text>
              ) : (
                <Descriptions size="small" column={1}>
                  {Object.entries(selectedLog.logAttributes).map(([k, v]) => (
                    <Descriptions.Item key={k} label={k}>
                      <code>{v}</code>
                    </Descriptions.Item>
                  ))}
                </Descriptions>
              )}
            </Card>

            <Card size="small" title="Resource Attributes">
              {Object.keys(selectedLog.resourceAttributes ?? {}).length === 0 ? (
                <Typography.Text type="secondary">No resource attributes</Typography.Text>
              ) : (
                <Descriptions size="small" column={1}>
                  {Object.entries(selectedLog.resourceAttributes).map(([k, v]) => (
                    <Descriptions.Item key={k} label={k}>
                      <code>{v}</code>
                    </Descriptions.Item>
                  ))}
                </Descriptions>
              )}
            </Card>
          </Space>
        )}
      </Drawer>
    </Space>
  );
};
