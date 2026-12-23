import React, { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Input,
  Row,
  Select,
  Space,
  Tag,
  Typography,
} from 'antd';
import {
  ClearOutlined,
  FileTextOutlined,
  ReloadOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { apiClient, type ApiErrorPayload, type LogRecordItem } from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { VirtualizedTable, type VirtualTableColumn } from '../components/VirtualizedTable';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';
import { LogDetailInspector } from '../components/logs/LogDetailInspector';
import { useGlobalContext } from '../context/GlobalContext';
import { CHART_PALETTE } from '../theme/ThemeProvider';
import {
  formatLogTimestamp,
  severityTagColor,
  useDebouncedValue,
} from '../utils/logUtils';

const SEVERITY_OPTIONS = [
  { label: 'All Severities', value: '' },
  { label: 'TRACE', value: 'TRACE' },
  { label: 'DEBUG', value: 'DEBUG' },
  { label: 'INFO', value: 'INFO' },
  { label: 'WARN', value: 'WARN' },
  { label: 'ERROR', value: 'ERROR' },
  { label: 'FATAL', value: 'FATAL' },
];

const WINDOW_OPTIONS = [
  { label: 'Last 15m', value: '15m' },
  { label: 'Last 1h', value: '1h' },
  { label: 'Last 6h', value: '6h' },
  { label: 'Last 24h', value: '24h' },
];

export const LogsPage: React.FC = () => {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const {
    timeRange,
    setTimeRange,
    fromIso,
    toIso,
    environment: globalEnv,
    setEnvironment: setGlobalEnv,
  } = useGlobalContext();

  const [service, setService] = useState<string>(searchParams.get('service') ?? '');
  const [severity, setSeverity] = useState<string>(searchParams.get('severity') ?? '');
  const [search, setSearch] = useState<string>(searchParams.get('search') ?? '');
  const [traceId, setTraceId] = useState<string>(searchParams.get('traceId') ?? '');
  const [spanId, setSpanId] = useState<string>(searchParams.get('spanId') ?? '');
  const [hostName, setHostName] = useState<string>(searchParams.get('hostName') ?? '');
  const [attrKey, setAttrKey] = useState<string>(searchParams.get('attrKey') ?? '');
  const [attrValue, setAttrValue] = useState<string>(searchParams.get('attrValue') ?? '');
  const [offset, setOffset] = useState<number>(0);
  const [selectedLog, setSelectedLog] = useState<LogRecordItem | null>(null);
  const limit = 50;

  const debouncedSearch = useDebouncedValue(search, 250);
  const debouncedService = useDebouncedValue(service, 250);
  const debouncedHost = useDebouncedValue(hostName, 250);
  const debouncedAttrKey = useDebouncedValue(attrKey, 250);
  const debouncedAttrValue = useDebouncedValue(attrValue, 250);

  const environment = searchParams.get('environment') || globalEnv;

  useEffect(() => {
    setOffset(0);
  }, [
    debouncedService,
    environment,
    severity,
    debouncedSearch,
    traceId,
    spanId,
    debouncedHost,
    debouncedAttrKey,
    debouncedAttrValue,
    timeRange,
    fromIso,
    toIso,
  ]);

  const logsQuery = useQuery({
    queryKey: [
      'logs',
      'search',
      debouncedService,
      environment,
      severity,
      debouncedSearch,
      traceId,
      spanId,
      debouncedHost,
      debouncedAttrKey,
      debouncedAttrValue,
      offset,
      timeRange,
      fromIso,
      toIso,
    ],
    queryFn: () =>
      apiClient.searchLogs({
        service: debouncedService || undefined,
        environment: environment || undefined,
        severity: severity || undefined,
        search: debouncedSearch || undefined,
        traceId: traceId || undefined,
        spanId: spanId || undefined,
        hostName: debouncedHost || undefined,
        attrKey: debouncedAttrKey || undefined,
        attrValue: debouncedAttrValue || undefined,
        from: fromIso,
        to: toIso,
        limit,
        offset,
      }),
  });

  const histogramQuery = useQuery({
    queryKey: [
      'logs',
      'histogram',
      debouncedService,
      environment,
      severity,
      debouncedSearch,
      timeRange,
      fromIso,
      toIso,
    ],
    queryFn: () =>
      apiClient.getLogHistogram({
        service: debouncedService || undefined,
        environment: environment || undefined,
        severity: severity || undefined,
        search: debouncedSearch || undefined,
        from: fromIso,
        to: toIso,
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
    setGlobalEnv('');
    setSeverity('');
    setSearch('');
    setTraceId('');
    setSpanId('');
    setHostName('');
    setAttrKey('');
    setAttrValue('');
    setOffset(0);
  };

  const columns: VirtualTableColumn<LogRecordItem>[] = [
    {
      id: 'timestamp',
      header: 'Timestamp',
      size: 185,
      cell: (r) => (
        <span className="pt-mono" style={{ fontSize: 11, color: 'var(--pt-text-secondary)' }}>
          {formatLogTimestamp(r.timestamp)}
        </span>
      ),
    },
    {
      id: 'severity',
      header: 'Severity',
      size: 88,
      cell: (r) => <Tag color={severityTagColor(r.severityText)}>{r.severityText || 'INFO'}</Tag>,
    },
    {
      id: 'service',
      header: 'Service',
      size: 145,
      cell: (r) =>
        r.serviceName ? (
          <Link
            to={`/services/${encodeURIComponent(r.serviceName)}`}
            onClick={(e) => e.stopPropagation()}
          >
            <Tag color="blue">{r.serviceName}</Tag>
          </Link>
        ) : (
          '—'
        ),
    },
    {
      id: 'body',
      header: 'Message',
      cell: (r) => (
        <Typography.Text
          className="pt-mono"
          ellipsis
          style={{ fontSize: 12, display: 'block' }}
        >
          {r.body}
        </Typography.Text>
      ),
    },
    {
      id: 'traceId',
      header: 'Trace / Span',
      size: 140,
      cell: (r) =>
        r.traceId ? (
          <Button
            type="link"
            size="small"
            className="pt-mono"
            style={{ padding: 0, fontSize: 11 }}
            onClick={(e) => {
              e.stopPropagation();
              navigate(`/traces?traceId=${encodeURIComponent(r.traceId)}`);
            }}
          >
            {r.traceId.slice(0, 12)}…
          </Button>
        ) : (
          '—'
        ),
    },
  ];

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Log Explorer"
        subtitle="Point-in-time search across application, container, and infrastructure logs (live tailing unavailable)"
        breadcrumbs={[{ label: 'Investigate' }, { label: 'Logs' }]}
        actions={
          <Space wrap>
            <Select
              aria-label="Log time window"
              value={['15m', '1h', '6h', '24h'].includes(timeRange) ? timeRange : '1h'}
              options={WINDOW_OPTIONS}
              onChange={(v) => {
                setTimeRange(v as '15m' | '1h' | '6h' | '24h');
                setOffset(0);
              }}
              style={{ width: 130 }}
            />
            <Button
              icon={<ReloadOutlined />}
              loading={logsQuery.isFetching || histogramQuery.isFetching}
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
              onChange={(e) => setSearch(e.target.value)}
              style={{ width: 210 }}
            />
            <Input
              allowClear
              placeholder="Service"
              value={service}
              onChange={(e) => setService(e.target.value)}
              style={{ width: 140 }}
            />
            <Select
              aria-label="Severity filter"
              value={severity}
              options={SEVERITY_OPTIONS}
              onChange={(v) => {
                setSeverity(v);
                setOffset(0);
              }}
              style={{ width: 145 }}
            />
            <Input
              allowClear
              placeholder="Trace ID"
              value={traceId}
              onChange={(e) => setTraceId(e.target.value)}
              style={{ width: 175 }}
            />
            <Input
              allowClear
              placeholder="Span ID"
              value={spanId}
              onChange={(e) => setSpanId(e.target.value)}
              style={{ width: 145 }}
            />
            <Input
              allowClear
              placeholder="Host"
              value={hostName}
              onChange={(e) => setHostName(e.target.value)}
              style={{ width: 130 }}
            />
            <Input
              allowClear
              placeholder="Attr key"
              value={attrKey}
              onChange={(e) => setAttrKey(e.target.value)}
              style={{ width: 120 }}
            />
            <Input
              allowClear
              placeholder="Attr value"
              value={attrValue}
              onChange={(e) => setAttrValue(e.target.value)}
              style={{ width: 130 }}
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
            <Button size="small" onClick={() => void logsQuery.refetch()}>
              Retry
            </Button>
          }
        />
      )}

      <Row gutter={[16, 16]}>
        <Col xs={12} md={6}>
          <MetricCard
            label="Matching Logs"
            value={logsQuery.error ? null : totalCount}
            loading={logsQuery.isLoading}
            tone="accent"
            prefix={<FileTextOutlined />}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Error / Fatal"
            value={histogramQuery.error ? null : totalErrors}
            loading={histogramQuery.isLoading}
            tone={totalErrors > 0 ? 'danger' : 'neutral'}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Warnings"
            value={histogramQuery.error ? null : totalWarns}
            loading={histogramQuery.isLoading}
            tone={totalWarns > 0 ? 'warning' : 'neutral'}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Page Size"
            value={logsQuery.error ? null : logs.length}
            loading={logsQuery.isLoading}
            subtext={`Offset ${offset}`}
          />
        </Col>
      </Row>

      <Card size="small">
        <UPlotTimeSeriesChart
          title="Log Volume by Severity"
          timestamps={histogramChart.timestamps}
          height={150}
          series={[
            { label: 'Info', stroke: CHART_PALETTE[0], values: histogramChart.info },
            { label: 'Warn', stroke: CHART_PALETTE[3], values: histogramChart.warn },
            { label: 'Error/Fatal', stroke: CHART_PALETTE[4], values: histogramChart.error },
          ]}
        />
      </Card>

      <Card
        size="small"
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
        <VirtualizedTable<LogRecordItem>
          data={logs}
          columns={columns}
          getRowId={(r, idx) => `${r.timestamp}:${r.traceId}:${r.spanId}:${idx}`}
          height={460}
          rowHeight={42}
          loading={logsQuery.isLoading}
          emptyText="No logs matched your current filters."
          onRowClick={(r) => setSelectedLog(r)}
          ariaLabel="Log records virtualized table"
        />
      </Card>

      <LogDetailInspector log={selectedLog} onClose={() => setSelectedLog(null)} />
    </Space>
  );
};
