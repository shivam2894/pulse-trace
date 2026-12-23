import React, { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Drawer,
  Empty,
  Input,
  InputNumber,
  Row,
  Segmented,
  Select,
  Space,
  Tabs,
  Tag,
  Typography,
} from 'antd';
import {
  ApartmentOutlined,
  ArrowLeftOutlined,
  ClearOutlined,
  ClockCircleOutlined,
  FileTextOutlined,
  NodeIndexOutlined,
  ReloadOutlined,
  SearchOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { apiClient, ApiErrorPayload, TraceSummaryItem } from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { StatusBadge } from '../components/StatusBadge';
import { TelemetrySkeleton } from '../components/TelemetrySkeleton';
import { VirtualizedTable, VirtualTableColumn } from '../components/VirtualizedTable';
import { TraceWaterfall } from '../components/traces/TraceWaterfall';
import { SpanInspector } from '../components/traces/SpanInspector';
import { TraceLogsPanel } from '../components/traces/TraceLogsPanel';
import { TraceProfilingPanel } from '../components/traces/TraceProfilingPanel';
import { useGlobalContext } from '../context/GlobalContext';
import { buildSpanHierarchy, formatDurationMs } from '../utils/traceUtils';

type TimeRangeKey = '15m' | '1h' | '6h' | '24h' | '7d';
type TraceSortKey = 'startTime' | 'durationMs' | 'spanCount' | 'errorCount';

const PAGE_LIMIT = 50;

export const TracesPage: React.FC = () => {
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const {
    timeRange,
    setTimeRange,
    fromIso,
    toIso,
    environment: globalEnv,
    setEnvironment: setGlobalEnv,
  } = useGlobalContext();

  const [serviceFilter, setServiceFilter] = useState<string>(searchParams.get('service') ?? '');
  const [statusFilter, setStatusFilter] = useState<string | undefined>(undefined);
  const [minDurationMs, setMinDurationMs] = useState<number | undefined>(undefined);
  const [searchText, setSearchText] = useState<string>('');
  const [sortBy, setSortBy] = useState<TraceSortKey>('startTime');
  const [offset, setOffset] = useState<number>(0);

  const selectedTraceId = searchParams.get('traceId');
  const [selectedSpanId, setSelectedSpanId] = useState<string | null>(null);
  const [traceLogsOpen, setTraceLogsOpen] = useState(false);
  const [detailTab, setDetailTab] = useState<string>('summary');

  const range: TimeRangeKey = (['15m', '1h', '6h', '24h', '7d'].includes(timeRange)
    ? timeRange
    : '24h') as TimeRangeKey;
  const envFilter = searchParams.get('environment') || globalEnv || undefined;

  useEffect(() => {
    const svc = searchParams.get('service');
    if (svc !== null) {
      setServiceFilter(svc);
    }
  }, [searchParams]);

  useEffect(() => {
    setOffset(0);
  }, [serviceFilter, envFilter, statusFilter, minDurationMs, searchText, timeRange, fromIso, toIso]);

  const { data: environments = [] } = useQuery({
    queryKey: ['environments'],
    queryFn: apiClient.listEnvironments,
  });

  const {
    data: traceSearch,
    isLoading: listLoading,
    isFetching: listFetching,
    error: listError,
    refetch: refetchList,
  } = useQuery({
    queryKey: [
      'telemetry',
      'traces',
      serviceFilter,
      envFilter,
      statusFilter,
      minDurationMs,
      searchText,
      timeRange,
      fromIso,
      toIso,
      offset,
    ],
    queryFn: () =>
      apiClient.fetchTelemetryTraces({
        service: serviceFilter.trim() || undefined,
        environment: envFilter,
        status: statusFilter,
        minDurationMs,
        search: searchText.trim() || undefined,
        from: fromIso,
        to: toIso,
        limit: PAGE_LIMIT,
        offset,
      }),
    enabled: !selectedTraceId,
  });

  const {
    data: traceDetail,
    isLoading: detailLoading,
    error: detailError,
    refetch: refetchDetail,
  } = useQuery({
    queryKey: ['telemetry', 'trace', selectedTraceId],
    queryFn: () => apiClient.fetchTelemetryTraceDetail(selectedTraceId!),
    enabled: Boolean(selectedTraceId),
  });

  const traceLogsQuery = useQuery({
    queryKey: ['logs', 'byTrace', selectedTraceId],
    queryFn: () => apiClient.getLogsByTrace(selectedTraceId!, 100),
    enabled: Boolean(selectedTraceId) && (traceLogsOpen || detailTab === 'logs'),
  });

  const positionedSpans = useMemo(
    () => (traceDetail ? buildSpanHierarchy(traceDetail.spans) : []),
    [traceDetail],
  );

  useEffect(() => {
    if (positionedSpans.length > 0) {
      const stillExists = positionedSpans.some((p) => p.span.spanId === selectedSpanId);
      if (!stillExists) {
        setSelectedSpanId(positionedSpans[0].span.spanId);
      }
    } else {
      setSelectedSpanId(null);
    }
  }, [positionedSpans, selectedSpanId]);

  const selectedSpan = useMemo(
    () => positionedSpans.find((p) => p.span.spanId === selectedSpanId)?.span ?? null,
    [positionedSpans, selectedSpanId],
  );

  const traceProfileQuery = useQuery({
    queryKey: ['profiling', 'trace-correlation', selectedTraceId, selectedSpan?.spanId, selectedSpan?.serviceName],
    queryFn: () => {
      const traceStartMs = traceDetail?.startTime ? Date.parse(traceDetail.startTime) : Date.now();
      const baseMs = Number.isFinite(traceStartMs) ? traceStartMs + (selectedSpan?.offsetMs ?? 0) : Date.now();
      const durMs = selectedSpan ? Math.max(1, Math.ceil(selectedSpan.durationMs)) : 1000;
      const fromMs = Number.isFinite(baseMs) ? baseMs - 120_000 : Date.now() - 300_000;
      const toMs = Number.isFinite(baseMs) ? baseMs + durMs + 120_000 : Date.now();
      return apiClient.correlateTraceProfile({
        serviceName: selectedSpan!.serviceName,
        spanId: selectedSpan!.spanId,
        traceId: selectedTraceId || undefined,
        from: fromMs,
        to: toMs,
      });
    },
    enabled: Boolean(selectedTraceId && selectedSpan?.serviceName),
  });

  const openTrace = (traceId: string) => {
    const next = new URLSearchParams(searchParams);
    next.set('traceId', traceId);
    setSearchParams(next);
  };

  const closeTrace = () => {
    const next = new URLSearchParams(searchParams);
    next.delete('traceId');
    setSearchParams(next);
    setSelectedSpanId(null);
    setTraceLogsOpen(false);
  };

  const sortedTraces = useMemo(() => {
    const items = [...(traceSearch?.items ?? [])];
    items.sort((a, b) => {
      if (sortBy === 'durationMs') return b.durationMs - a.durationMs;
      if (sortBy === 'spanCount') return b.spanCount - a.spanCount;
      if (sortBy === 'errorCount') return b.errorCount - a.errorCount;
      return Date.parse(b.startTime) - Date.parse(a.startTime);
    });
    return items;
  }, [traceSearch?.items, sortBy]);

  const pageSummary = useMemo(() => {
    if (sortedTraces.length === 0) {
      return { total: 0, errorTraces: 0, maxDuration: null as number | null, totalSpans: 0 };
    }
    let errorTraces = 0;
    let maxDuration = 0;
    let totalSpans = 0;
    for (const t of sortedTraces) {
      if (t.errorCount > 0) errorTraces += 1;
      if (t.durationMs > maxDuration) maxDuration = t.durationMs;
      totalSpans += t.spanCount;
    }
    return { total: sortedTraces.length, errorTraces, maxDuration, totalSpans };
  }, [sortedTraces]);

  const participatingServices = useMemo(() => {
    if (!traceDetail) return [];
    return Array.from(new Set(traceDetail.spans.map((s) => s.serviceName)));
  }, [traceDetail]);

  if (selectedTraceId) {
    return (
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <PageHeader
          title={traceDetail ? `${traceDetail.rootServiceName} — ${traceDetail.rootSpanName}` : 'Trace Detail'}
          subtitle="Distributed span waterfall, span inspector, and correlated logs & profiling evidence"
          breadcrumbs={[
            { label: 'Investigate', to: '/traces' },
            { label: 'Traces', to: '/traces' },
            { label: selectedTraceId.slice(0, 14) },
          ]}
          badge={
            traceDetail ? (
              <Space wrap size={6}>
                <StatusBadge
                  status={traceDetail.errorCount > 0 ? 'ERROR' : 'HEALTHY'}
                  label={traceDetail.errorCount > 0 ? `${traceDetail.errorCount} Errors` : 'OK'}
                />
                <Tag color="blue">{traceDetail.spanCount} spans</Tag>
                <Tag className="pt-num">{formatDurationMs(traceDetail.totalDurationMs)}</Tag>
              </Space>
            ) : undefined
          }
          actions={
            <Space wrap size={8}>
              <Button icon={<ArrowLeftOutlined />} onClick={closeTrace}>
                Back to Traces
              </Button>
              {traceDetail && (
                <>
                  <Button icon={<FileTextOutlined />} onClick={() => setTraceLogsOpen(true)}>
                    View Logs for Trace
                  </Button>
                  <Button
                    icon={<ApartmentOutlined />}
                    onClick={() =>
                      navigate(`/topology?focusService=${encodeURIComponent(traceDetail.rootServiceName)}`)
                    }
                  >
                    Topology
                  </Button>
                  <Button
                    onClick={() =>
                      navigate(`/services/${encodeURIComponent(traceDetail.rootServiceName)}`)
                    }
                  >
                    Service Detail
                  </Button>
                </>
              )}
            </Space>
          }
        />

        {traceDetail && (
          <Card size="small">
            <Space wrap size={12} style={{ justifyContent: 'space-between', width: '100%' }}>
              <Space wrap size={8}>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  Trace ID:
                </Typography.Text>
                <Typography.Text code className="pt-mono">
                  {selectedTraceId}
                </Typography.Text>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  Started: {new Date(traceDetail.startTime).toLocaleString()}
                </Typography.Text>
              </Space>
              <Space wrap size={4}>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  Services ({participatingServices.length}):
                </Typography.Text>
                {participatingServices.map((svc) => (
                  <Link key={svc} to={`/services/${encodeURIComponent(svc)}`}>
                    <Tag color="geekblue">{svc}</Tag>
                  </Link>
                ))}
              </Space>
            </Space>
          </Card>
        )}

        {detailError && (
          <Alert
            type="error"
            showIcon
            message="Failed to load trace details"
            description={(detailError as unknown as ApiErrorPayload).message || 'Unable to fetch trace spans.'}
            action={
              <Button size="small" onClick={() => void refetchDetail()}>
                Retry
              </Button>
            }
          />
        )}

        {detailLoading ? (
          <TelemetrySkeleton variant="table" count={6} label="Loading trace waterfall" />
        ) : !traceDetail || traceDetail.spans.length === 0 ? (
          <Card>
            <Empty description="No spans found for this trace ID." />
          </Card>
        ) : (
          <>
            <Row gutter={[16, 16]} align="top">
              <Col xs={24} lg={15}>
                <TraceWaterfall
                  positionedSpans={positionedSpans}
                  totalDurationMs={traceDetail.totalDurationMs}
                  selectedSpanId={selectedSpanId}
                  onSelectSpan={setSelectedSpanId}
                />
              </Col>

              <Col xs={24} lg={9}>
                <Space direction="vertical" size={16} style={{ width: '100%' }}>
                  <SpanInspector span={selectedSpan} />
                  <TraceProfilingPanel
                    profile={traceProfileQuery.data}
                    isLoading={traceProfileQuery.isLoading}
                    error={traceProfileQuery.error}
                    serviceName={selectedSpan?.serviceName}
                    onRetry={() => void traceProfileQuery.refetch()}
                  />
                </Space>
              </Col>
            </Row>

            <Card size="small">
              <Tabs
                activeKey={detailTab}
                onChange={setDetailTab}
                items={[
                  {
                    key: 'summary',
                    label: 'Trace Summary',
                    children: (
                      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                        Select the Correlated Logs tab or click View Logs for Trace to load point-in-time logs for this trace.
                      </Typography.Text>
                    ),
                  },
                  {
                    key: 'logs',
                    label: `Correlated Logs (${traceLogsQuery.data?.length ?? 0})`,
                    children: (
                      <TraceLogsPanel
                        traceId={selectedTraceId}
                        logs={traceLogsQuery.data ?? []}
                        isLoading={traceLogsQuery.isLoading}
                        error={traceLogsQuery.error}
                        onRetry={() => void traceLogsQuery.refetch()}
                      />
                    ),
                  },
                ]}
              />
            </Card>
          </>
        )}

        <Drawer
          title={`Logs for Trace ${selectedTraceId}`}
          width={760}
          open={traceLogsOpen}
          onClose={() => setTraceLogsOpen(false)}
        >
          <TraceLogsPanel
            traceId={selectedTraceId}
            logs={traceLogsQuery.data ?? []}
            isLoading={traceLogsQuery.isLoading}
            error={traceLogsQuery.error}
            onRetry={() => void traceLogsQuery.refetch()}
          />
        </Drawer>
      </Space>
    );
  }

  const columns: VirtualTableColumn<TraceSummaryItem>[] = [
    {
      id: 'traceId',
      header: 'Trace ID',
      size: 170,
      cell: (r) => (
        <Typography.Text className="pt-mono" style={{ fontSize: 12, color: 'var(--pt-accent)' }}>
          {r.traceId.slice(0, 16)}…
        </Typography.Text>
      ),
    },
    {
      id: 'rootServiceName',
      header: 'Service',
      size: 160,
      cell: (r) => <Tag color="blue">{r.rootServiceName}</Tag>,
    },
    {
      id: 'rootSpanName',
      header: 'Operation',
      cell: (r) => (
        <Typography.Text ellipsis style={{ fontSize: 12 }}>
          {r.rootSpanName}
        </Typography.Text>
      ),
    },
    {
      id: 'environment',
      header: 'Env',
      size: 100,
      cell: (r) => <Tag>{r.environment || 'default'}</Tag>,
    },
    {
      id: 'durationMs',
      header: 'Duration',
      size: 110,
      cell: (r) => (
        <span className="pt-num" style={{ fontWeight: 600 }}>
          {formatDurationMs(r.durationMs)}
        </span>
      ),
    },
    {
      id: 'spanCount',
      header: 'Spans',
      size: 80,
      cell: (r) => <span className="pt-num">{r.spanCount}</span>,
    },
    {
      id: 'status',
      header: 'Status',
      size: 115,
      cell: (r) =>
        r.errorCount > 0 ? (
          <StatusBadge status="ERROR" label={`${r.errorCount} err`} />
        ) : (
          <StatusBadge status="HEALTHY" label="OK" />
        ),
    },
    {
      id: 'startTime',
      header: 'Start Time',
      size: 165,
      cell: (r) => (
        <span className="pt-mono" style={{ fontSize: 11, color: 'var(--pt-text-secondary)' }}>
          {new Date(r.startTime).toLocaleString()}
        </span>
      ),
    },
  ];

  const apiError = listError as unknown as ApiErrorPayload | null;
  const hasFilters = Boolean(serviceFilter || envFilter || statusFilter || minDurationMs || searchText);

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Trace Investigation"
        subtitle="Discover distributed traces, filter by service/status/duration, and inspect span waterfalls"
        breadcrumbs={[{ label: 'Investigate' }, { label: 'Traces' }]}
        actions={
          <>
            <Segmented<TimeRangeKey>
              options={['15m', '1h', '6h', '24h', '7d']}
              value={range}
              onChange={(v) => setTimeRange(v)}
            />
            <Button
              icon={<ReloadOutlined />}
              loading={listFetching}
              onClick={() => void refetchList()}
            >
              Refresh
            </Button>
          </>
        }
        filters={
          <>
            <Input
              allowClear
              placeholder="Trace ID or operation"
              prefix={<SearchOutlined />}
              style={{ width: 210 }}
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
            />
            <Input
              allowClear
              placeholder="Service name"
              style={{ width: 170 }}
              value={serviceFilter}
              onChange={(e) => setServiceFilter(e.target.value)}
            />
            <Select
              allowClear
              placeholder="All environments"
              style={{ width: 150 }}
              value={envFilter}
              onChange={(val) => setGlobalEnv(val ?? '')}
              options={environments.map((e) => ({ label: e.name, value: e.name }))}
            />
            <Select
              allowClear
              placeholder="Status"
              style={{ width: 120 }}
              value={statusFilter}
              onChange={setStatusFilter}
              options={[
                { label: 'OK', value: 'OK' },
                { label: 'Error', value: 'ERROR' },
              ]}
            />
            <InputNumber
              placeholder="Min ms"
              min={0}
              style={{ width: 110 }}
              value={minDurationMs}
              onChange={(v) => setMinDurationMs(v ?? undefined)}
            />
            <Select<TraceSortKey>
              aria-label="Sort traces"
              style={{ width: 140 }}
              value={sortBy}
              onChange={setSortBy}
              options={[
                { label: 'Newest First', value: 'startTime' },
                { label: 'Slowest First', value: 'durationMs' },
                { label: 'Most Spans', value: 'spanCount' },
                { label: 'Most Errors', value: 'errorCount' },
              ]}
            />
            {hasFilters && (
              <Button
                icon={<ClearOutlined />}
                onClick={() => {
                  setServiceFilter('');
                  setGlobalEnv('');
                  setStatusFilter(undefined);
                  setMinDurationMs(undefined);
                  setSearchText('');
                }}
              >
                Clear Filters
              </Button>
            )}
          </>
        }
      />

      <Row gutter={[14, 14]}>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Traces (Page)"
            value={listError ? null : pageSummary.total}
            loading={listLoading}
            tone="accent"
            prefix={<NodeIndexOutlined />}
            subtext={`Limit ${PAGE_LIMIT} · Offset ${offset}`}
          />
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Error Traces"
            value={listError ? null : pageSummary.errorTraces}
            loading={listLoading}
            tone={pageSummary.errorTraces > 0 ? 'danger' : 'success'}
            prefix={<WarningOutlined />}
          />
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Max Duration"
            value={listError ? null : pageSummary.maxDuration}
            loading={listLoading}
            decimals={2}
            suffix="ms"
            prefix={<ClockCircleOutlined />}
          />
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Spans (Page)"
            value={listError ? null : pageSummary.totalSpans}
            loading={listLoading}
            prefix={<NodeIndexOutlined />}
          />
        </Col>
      </Row>

      {apiError && (
        <Alert
          type="error"
          showIcon
          message="Failed to search traces"
          description={apiError.message || 'Unable to query traces.'}
          action={
            <Button size="small" onClick={() => void refetchList()}>
              Retry
            </Button>
          }
        />
      )}

      <Card
        size="small"
        title={`Trace Results (${sortedTraces.length})`}
        extra={
          <Space size={8}>
            <Button
              size="small"
              disabled={offset === 0}
              onClick={() => setOffset((o) => Math.max(0, o - PAGE_LIMIT))}
            >
              Previous
            </Button>
            <Button
              size="small"
              disabled={(traceSearch?.items.length ?? 0) < PAGE_LIMIT}
              onClick={() => setOffset((o) => o + PAGE_LIMIT)}
            >
              Next
            </Button>
          </Space>
        }
      >
        <VirtualizedTable<TraceSummaryItem>
          data={sortedTraces}
          columns={columns}
          getRowId={(r) => r.traceId}
          loading={listLoading}
          height={480}
          rowHeight={42}
          ariaLabel="Traces explorer table"
          onRowClick={(r) => openTrace(r.traceId)}
          emptyText={
            hasFilters
              ? 'No traces matched the active filters.'
              : 'No traces recorded for the selected time range.'
          }
        />
      </Card>
    </Space>
  );
};
