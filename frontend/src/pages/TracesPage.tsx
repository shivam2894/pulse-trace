import React, { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Collapse,
  Descriptions,
  Drawer,
  Empty,
  Input,
  InputNumber,
  Row,
  Segmented,
  Select,
  Space,
  Spin,
  Table,
  Tag,
  Typography,
} from 'antd';
import { ArrowLeftOutlined, FileTextOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { apiClient, ApiErrorPayload, SpanItem, TraceSummaryItem } from '../api/client';
import { PageHeader } from '../components/PageHeader';

type TimeRangeKey = '15m' | '1h' | '6h' | '24h' | '7d';

const RANGE_MS: Record<TimeRangeKey, number> = {
  '15m': 15 * 60 * 1000,
  '1h': 60 * 60 * 1000,
  '6h': 6 * 60 * 60 * 1000,
  '24h': 24 * 60 * 60 * 1000,
  '7d': 7 * 24 * 60 * 60 * 1000,
};

const SERVICE_PALETTE = ['#1677ff', '#13c2c2', '#722ed1', '#eb2f96', '#52c41a', '#fa8c16'];

function serviceColor(serviceName: string, isError: boolean): string {
  if (isError) return '#cf1322';
  let hash = 0;
  for (let i = 0; i < serviceName.length; i += 1) {
    hash = (hash * 31 + serviceName.charCodeAt(i)) | 0;
  }
  return SERVICE_PALETTE[Math.abs(hash) % SERVICE_PALETTE.length];
}

interface PositionedSpan {
  span: SpanItem;
  depth: number;
}

function buildSpanTree(spans: SpanItem[]): PositionedSpan[] {
  const byId = new Map<string, SpanItem>();
  spans.forEach((s) => byId.set(s.spanId, s));

  const children = new Map<string, SpanItem[]>();
  const roots: SpanItem[] = [];

  spans.forEach((s) => {
    if (!s.parentSpanId || !byId.has(s.parentSpanId)) {
      roots.push(s);
    } else {
      const list = children.get(s.parentSpanId) ?? [];
      list.push(s);
      children.set(s.parentSpanId, list);
    }
  });

  const byOffset = (a: SpanItem, b: SpanItem) => a.offsetMs - b.offsetMs;
  roots.sort(byOffset);
  children.forEach((list) => list.sort(byOffset));

  const ordered: PositionedSpan[] = [];
  const visit = (node: SpanItem, depth: number) => {
    ordered.push({ span: node, depth });
    const kids = children.get(node.spanId) ?? [];
    kids.forEach((k) => visit(k, depth + 1));
  };
  roots.forEach((r) => visit(r, 0));
  return ordered;
}

function filterAttributeKeys(attrs: Record<string, string>, prefixes: string[]): Array<[string, string]> {
  return Object.entries(attrs)
    .filter(([k]) => prefixes.some((p) => k.startsWith(p)))
    .sort(([a], [b]) => a.localeCompare(b));
}

export const TracesPage: React.FC = () => {
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();

  const [serviceFilter, setServiceFilter] = useState<string>(searchParams.get('service') ?? '');
  const [envFilter, setEnvFilter] = useState<string | undefined>(searchParams.get('environment') || undefined);
  const [statusFilter, setStatusFilter] = useState<string | undefined>(undefined);
  const [minDurationMs, setMinDurationMs] = useState<number | undefined>(undefined);
  const [searchText, setSearchText] = useState<string>('');
  const [range, setRange] = useState<TimeRangeKey>('24h');
  const [refreshTick, setRefreshTick] = useState(0);

  const selectedTraceId = searchParams.get('traceId');
  const [selectedSpanId, setSelectedSpanId] = useState<string | null>(null);
  const [traceLogsOpen, setTraceLogsOpen] = useState(false);

  useEffect(() => {
    const svc = searchParams.get('service');
    if (svc !== null) {
      setServiceFilter(svc);
    }
    const env = searchParams.get('environment');
    if (env) {
      setEnvFilter(env);
    }
  }, [searchParams]);

  const timeWindow = useMemo(() => {
    const now = Date.now();
    return {
      from: new Date(now - RANGE_MS[range]).toISOString(),
      to: new Date(now).toISOString(),
    };
  }, [range, refreshTick]);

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
      timeWindow.from,
      timeWindow.to,
    ],
    queryFn: () =>
      apiClient.fetchTelemetryTraces({
        service: serviceFilter.trim() || undefined,
        environment: envFilter,
        status: statusFilter,
        minDurationMs,
        search: searchText.trim() || undefined,
        from: timeWindow.from,
        to: timeWindow.to,
        limit: 50,
        offset: 0,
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
    enabled: Boolean(selectedTraceId) && traceLogsOpen,
  });

  const positionedSpans = useMemo(
    () => (traceDetail ? buildSpanTree(traceDetail.spans) : []),
    [traceDetail]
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
    [positionedSpans, selectedSpanId]
  );

  const maxDepth = useMemo(
    () => positionedSpans.reduce((max, p) => Math.max(max, p.depth), 0),
    [positionedSpans]
  );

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
  };

  const { data: traceProfile, isLoading: traceProfileLoading } = useQuery({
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

  if (selectedTraceId) {
    const totalMs = Math.max(traceDetail?.totalDurationMs ?? 0, 0.01);
    const httpAttrs = selectedSpan
      ? filterAttributeKeys(selectedSpan.spanAttributes, ['http.', 'url.', 'server.', 'client.'])
      : [];
    const dbAttrs = selectedSpan
      ? filterAttributeKeys(selectedSpan.spanAttributes, ['db.'])
      : [];
    const identityAttrs = selectedSpan
      ? filterAttributeKeys(selectedSpan.resourceAttributes, ['pulsetrace.'])
      : [];

    return (
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <Card>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 }}>
            <Space>
              <Button icon={<ArrowLeftOutlined />} onClick={closeTrace}>
                Back to Traces
              </Button>
              <div>
                <Typography.Title level={4} style={{ margin: 0 }}>
                  {traceDetail ? `${traceDetail.rootServiceName} — ${traceDetail.rootSpanName}` : 'Trace Detail'}
                </Typography.Title>
                <Typography.Text code>{selectedTraceId}</Typography.Text>
              </div>
            </Space>
            {traceDetail && (
              <Space wrap>
                <Tag color="blue">{traceDetail.spanCount} spans</Tag>
                <Tag color={traceDetail.errorCount > 0 ? 'red' : 'green'}>
                  {traceDetail.errorCount} errors
                </Tag>
                <Tag>{traceDetail.totalDurationMs.toFixed(2)} ms</Tag>
                <Button icon={<FileTextOutlined />} onClick={() => setTraceLogsOpen(true)}>
                  View Logs for Trace
                </Button>
                <Button onClick={() => navigate('/services')}>Service Inventory</Button>
              </Space>
            )}
          </div>
        </Card>

        {detailError && (
          <Alert
            type="error"
            showIcon
            message="Failed to load trace details"
            description={(detailError as unknown as ApiErrorPayload).message || 'Unable to fetch trace spans.'}
            action={
              <Button size="small" onClick={() => refetchDetail()}>
                Retry
              </Button>
            }
          />
        )}

        {detailLoading ? (
          <Card>
            <div style={{ textAlign: 'center', padding: 48 }}>
              <Spin size="large" />
            </div>
          </Card>
        ) : !traceDetail || traceDetail.spans.length === 0 ? (
          <Card>
            <Empty description="No spans found for this trace ID." />
          </Card>
        ) : (
          <Row gutter={16} align="top">
            <Col xs={24} lg={15}>
              <Space direction="vertical" size={16} style={{ width: '100%' }}>
                {/* Synchronized Flame Graph */}
                <Card size="small" title="Flame Graph (Synchronized)">
                  <div style={{ overflowX: 'auto' }}>
                    {Array.from({ length: maxDepth + 1 }).map((_, depth) => {
                      const rowSpans = positionedSpans.filter((p) => p.depth === depth);
                      return (
                        <div
                          key={depth}
                          style={{
                            position: 'relative',
                            height: 26,
                            marginBottom: 4,
                            background: 'var(--pt-bg-subtle)',
                            borderRadius: 4,
                          }}
                        >
                          {rowSpans.map(({ span }) => {
                            const leftPct = Math.max(0, Math.min(100, (span.offsetMs / totalMs) * 100));
                            const widthPct = Math.max(1.5, Math.min(100 - leftPct, (span.durationMs / totalMs) * 100));
                            const isSelected = span.spanId === selectedSpanId;
                            const isError = span.statusCode === 'Error';
                            return (
                              <button
                                key={span.spanId}
                                type="button"
                                data-testid={`flame-span-${span.spanId}`}
                                onClick={() => setSelectedSpanId(span.spanId)}
                                title={`${span.serviceName}: ${span.spanName} (${span.durationMs.toFixed(2)} ms)`}
                                style={{
                                  position: 'absolute',
                                  left: `${leftPct}%`,
                                  width: `${widthPct}%`,
                                  top: 1,
                                  height: 24,
                                  border: isSelected ? '2px solid var(--pt-text-primary)' : '1px solid rgba(255,255,255,0.28)',
                                  borderRadius: 3,
                                  background: serviceColor(span.serviceName, isError),
                                  color: '#fff',
                                  fontSize: 11,
                                  padding: '0 4px',
                                  overflow: 'hidden',
                                  textOverflow: 'ellipsis',
                                  whiteSpace: 'nowrap',
                                  cursor: 'pointer',
                                  textAlign: 'left',
                                }}
                              >
                                {span.spanName}
                              </button>
                            );
                          })}
                        </div>
                      );
                    })}
                  </div>
                </Card>

                {/* Synchronized Timeline Waterfall */}
                <Card size="small" title="Span Timeline Waterfall">
                  <Space direction="vertical" size={4} style={{ width: '100%' }}>
                    {positionedSpans.map(({ span, depth }) => {
                      const leftPct = Math.max(0, Math.min(100, (span.offsetMs / totalMs) * 100));
                      const widthPct = Math.max(1.5, Math.min(100 - leftPct, (span.durationMs / totalMs) * 100));
                      const isSelected = span.spanId === selectedSpanId;
                      const isError = span.statusCode === 'Error';
                      return (
                        <div
                          key={span.spanId}
                          role="button"
                          tabIndex={0}
                          data-testid={`waterfall-span-${span.spanId}`}
                          onClick={() => setSelectedSpanId(span.spanId)}
                          onKeyDown={(e) => {
                            if (e.key === 'Enter' || e.key === ' ') setSelectedSpanId(span.spanId);
                          }}
                          style={{
                            display: 'grid',
                            gridTemplateColumns: 'minmax(220px, 42%) 1fr',
                            alignItems: 'center',
                            gap: 12,
                            padding: '6px 8px',
                            borderRadius: 6,
                            cursor: 'pointer',
                            background: isSelected ? 'var(--pt-selected-row)' : 'var(--pt-bg-surface)',
                            border: isSelected ? '1px solid var(--pt-accent)' : '1px solid var(--pt-border)',
                          }}
                        >
                          <div style={{ paddingLeft: depth * 14, overflow: 'hidden' }}>
                            <Space size={6} style={{ maxWidth: '100%' }}>
                              <Tag color={isError ? 'red' : 'blue'} style={{ margin: 0 }}>
                                {span.serviceName}
                              </Tag>
                              <Typography.Text ellipsis style={{ fontWeight: isSelected ? 600 : 400 }}>
                                {span.spanName}
                              </Typography.Text>
                            </Space>
                          </div>
                          <div style={{ position: 'relative', height: 20, background: 'var(--pt-bg-subtle)', borderRadius: 4 }}>
                            <div
                              style={{
                                position: 'absolute',
                                left: `${leftPct}%`,
                                width: `${widthPct}%`,
                                top: 2,
                                height: 16,
                                borderRadius: 3,
                                background: serviceColor(span.serviceName, isError),
                              }}
                            />
                            <span
                              className="pt-num"
                              style={{
                                position: 'absolute',
                                right: 6,
                                top: 1,
                                fontSize: 11,
                                color: 'var(--pt-text-secondary)',
                              }}
                            >
                              {span.durationMs.toFixed(2)} ms
                            </span>
                          </div>
                        </div>
                      );
                    })}
                  </Space>
                </Card>
              </Space>
            </Col>

            {/* Span Details */}
            <Col xs={24} lg={9}>
              <Card size="small" title="Span Details">
                {!selectedSpan ? (
                  <Empty description="Select a span in the Flame Graph or Waterfall" />
                ) : (
                  <Space direction="vertical" size={12} style={{ width: '100%' }}>
                    <Descriptions size="small" column={1} bordered>
                      <Descriptions.Item label="Operation">{selectedSpan.spanName}</Descriptions.Item>
                      <Descriptions.Item label="Service">{selectedSpan.serviceName}</Descriptions.Item>
                      <Descriptions.Item label="Kind">{selectedSpan.spanKind}</Descriptions.Item>
                      <Descriptions.Item label="Status">
                        <Tag color={selectedSpan.statusCode === 'Error' ? 'red' : 'green'}>
                          {selectedSpan.statusCode}
                        </Tag>
                        {selectedSpan.statusMessage && (
                          <Typography.Text type="danger"> {selectedSpan.statusMessage}</Typography.Text>
                        )}
                      </Descriptions.Item>
                      <Descriptions.Item label="Timing">
                        +{selectedSpan.offsetMs.toFixed(2)} ms offset · {selectedSpan.durationMs.toFixed(2)} ms duration
                      </Descriptions.Item>
                      <Descriptions.Item label="Span ID">
                        <code>{selectedSpan.spanId}</code>
                      </Descriptions.Item>
                    </Descriptions>

                    {httpAttrs.length > 0 && (
                      <Card size="small" title="HTTP Attributes" type="inner">
                        <Descriptions size="small" column={1}>
                          {httpAttrs.map(([k, v]) => (
                            <Descriptions.Item key={k} label={k}>
                              <code>{v}</code>
                            </Descriptions.Item>
                          ))}
                        </Descriptions>
                      </Card>
                    )}

                    {dbAttrs.length > 0 && (
                      <Card size="small" title="Database / SQL Attributes" type="inner">
                        <Descriptions size="small" column={1}>
                          {dbAttrs.map(([k, v]) => (
                            <Descriptions.Item key={k} label={k}>
                              <code>{v}</code>
                            </Descriptions.Item>
                          ))}
                        </Descriptions>
                      </Card>
                    )}

                    {selectedSpan.events.length > 0 && (
                      <Card size="small" title={`Events & Exceptions (${selectedSpan.events.length})`} type="inner">
                        <Space direction="vertical" size={8} style={{ width: '100%' }}>
                          {selectedSpan.events.map((ev, idx) => (
                            <Card key={`${ev.name}-${idx}`} size="small">
                              <Space direction="vertical" size={4} style={{ width: '100%' }}>
                                <Space>
                                  <Tag color={ev.name === 'exception' ? 'red' : 'default'}>{ev.name}</Tag>
                                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                    {ev.timestamp}
                                  </Typography.Text>
                                </Space>
                                {Object.entries(ev.attributes).map(([ak, av]) => (
                                  <div key={ak} style={{ fontSize: 12 }}>
                                    <strong>{ak}: </strong>
                                    <code style={{ whiteSpace: 'pre-wrap', wordBreak: 'break-word' }}>{av}</code>
                                  </div>
                                ))}
                              </Space>
                            </Card>
                          ))}
                        </Space>
                      </Card>
                    )}

                    <Card
                      size="small"
                      title="Continuous Profiling Correlation"
                      type="inner"
                      extra={
                        traceProfile && (
                          <Tag
                            color={
                              traceProfile.correlationMode === 'EXACT_SPAN'
                                ? 'green'
                                : traceProfile.correlationMode === 'TEMPORAL_WINDOW'
                                  ? 'orange'
                                  : 'default'
                            }
                          >
                            {traceProfile.correlationLabel}
                          </Tag>
                        )
                      }
                    >
                      {traceProfileLoading ? (
                        <Spin size="small" />
                      ) : !traceProfile ? (
                        <Typography.Text type="secondary">
                          Select a span to check correlated profiling data.
                        </Typography.Text>
                      ) : (
                        <Space direction="vertical" size={8} style={{ width: '100%' }}>
                          <Typography.Text style={{ fontSize: 12 }}>{traceProfile.explanation}</Typography.Text>
                          {traceProfile.topHotspots.length > 0 && (
                            <Space direction="vertical" size={2} style={{ width: '100%' }}>
                              {traceProfile.topHotspots.slice(0, 4).map((h) => (
                                <div
                                  key={h.functionName}
                                  style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12, gap: 8 }}
                                >
                                  <Typography.Text ellipsis style={{ maxWidth: 230 }}>
                                    {h.functionName}
                                  </Typography.Text>
                                  <Tag>{h.pctOfTotal.toFixed(1)}%</Tag>
                                </div>
                              ))}
                            </Space>
                          )}
                          <Button
                            size="small"
                            type="primary"
                            ghost
                            onClick={() => {
                              const sp = new URLSearchParams({
                                serviceName: selectedSpan.serviceName,
                                traceId: selectedTraceId,
                                from: String(traceProfile.fromMs),
                                to: String(traceProfile.toMs),
                              });
                              if (traceProfile.correlationMode === 'EXACT_SPAN' && selectedSpan.spanId) {
                                sp.set('spanId', selectedSpan.spanId);
                              }
                              navigate(`/profiling?${sp.toString()}`);
                            }}
                          >
                            Open in Profiling Explorer
                          </Button>
                        </Space>
                      )}
                    </Card>

                    <Collapse
                      size="small"
                      items={[
                        {
                          key: 'identity',
                          label: `PulseTrace Identity (${identityAttrs.length})`,
                          children:
                            identityAttrs.length === 0 ? (
                              <Typography.Text type="secondary">None</Typography.Text>
                            ) : (
                              <Descriptions size="small" column={1}>
                                {identityAttrs.map(([k, v]) => (
                                  <Descriptions.Item key={k} label={k}>
                                    <code>{v}</code>
                                  </Descriptions.Item>
                                ))}
                              </Descriptions>
                            ),
                        },
                        {
                          key: 'all-span',
                          label: `All Span Attributes (${Object.keys(selectedSpan.spanAttributes).length})`,
                          children: (
                            <Descriptions size="small" column={1}>
                              {Object.entries(selectedSpan.spanAttributes).map(([k, v]) => (
                                <Descriptions.Item key={k} label={k}>
                                  <code>{v}</code>
                                </Descriptions.Item>
                              ))}
                            </Descriptions>
                          ),
                        },
                      ]}
                    />
                  </Space>
                )}
              </Card>
            </Col>
          </Row>
        )}

        <Drawer
          title={`Logs for Trace ${selectedTraceId}`}
          width={720}
          open={traceLogsOpen}
          onClose={() => setTraceLogsOpen(false)}
          extra={
            <Button
              size="small"
              type="primary"
              onClick={() => navigate(`/logs?traceId=${encodeURIComponent(selectedTraceId)}`)}
            >
              Open in Log Explorer
            </Button>
          }
        >
          {traceLogsQuery.isLoading ? (
            <div style={{ textAlign: 'center', padding: 32 }}>
              <Spin />
            </div>
          ) : (traceLogsQuery.data ?? []).length === 0 ? (
            <Empty description="No correlated logs found for this trace ID." />
          ) : (
            <Table
              rowKey={(r, idx) => `${r.timestamp}-${r.spanId}-${idx}`}
              dataSource={traceLogsQuery.data ?? []}
              size="small"
              pagination={{ pageSize: 20 }}
              columns={[
                {
                  title: 'Time',
                  dataIndex: 'timestamp',
                  width: 170,
                  render: (v: string) => new Date(v).toLocaleTimeString(),
                },
                {
                  title: 'Severity',
                  dataIndex: 'severityText',
                  width: 90,
                  render: (v: string) => (
                    <Tag color={v === 'ERROR' || v === 'FATAL' ? 'red' : v === 'WARN' ? 'orange' : 'blue'}>
                      {v || 'INFO'}
                    </Tag>
                  ),
                },
                { title: 'Service', dataIndex: 'serviceName', width: 130 },
                { title: 'Message', dataIndex: 'body', ellipsis: true },
              ]}
            />
          )}
        </Drawer>
      </Space>
    );
  }

  const columns = [
    {
      title: 'Trace ID',
      dataIndex: 'traceId',
      key: 'traceId',
      render: (traceId: string) => (
        <Button type="link" style={{ padding: 0, fontFamily: 'monospace' }} onClick={() => openTrace(traceId)}>
          {traceId.slice(0, 16)}…
        </Button>
      ),
    },
    {
      title: 'Root Service',
      dataIndex: 'rootServiceName',
      key: 'rootServiceName',
      render: (svc: string) => (
        <Button type="link" style={{ padding: 0 }} onClick={() => navigate('/services')}>
          {svc}
        </Button>
      ),
    },
    {
      title: 'Operation',
      dataIndex: 'rootSpanName',
      key: 'rootSpanName',
    },
    {
      title: 'Environment',
      dataIndex: 'environment',
      key: 'environment',
      render: (env: string) => <Tag color="blue">{env || 'default'}</Tag>,
    },
    {
      title: 'HTTP',
      key: 'http',
      render: (_: unknown, record: TraceSummaryItem) =>
        record.httpMethod || record.httpStatusCode ? (
          <Space size={4}>
            {record.httpMethod && <Tag>{record.httpMethod}</Tag>}
            {record.httpStatusCode && (
              <Tag color={Number(record.httpStatusCode) >= 500 ? 'red' : 'default'}>
                {record.httpStatusCode}
              </Tag>
            )}
          </Space>
        ) : (
          <Typography.Text type="secondary">—</Typography.Text>
        ),
    },
    {
      title: 'Spans / Errors',
      key: 'spans',
      render: (_: unknown, record: TraceSummaryItem) => (
        <Space size={4}>
          <Tag>{record.spanCount} spans</Tag>
          {record.errorCount > 0 && <Tag color="red">{record.errorCount} err</Tag>}
        </Space>
      ),
    },
    {
      title: 'Duration',
      dataIndex: 'durationMs',
      key: 'durationMs',
      render: (d: number) => `${d.toFixed(2)} ms`,
    },
    {
      title: 'Start Time',
      dataIndex: 'startTime',
      key: 'startTime',
      render: (ts: string) => <Typography.Text type="secondary">{ts}</Typography.Text>,
    },
  ];

  const items = traceSearch?.items ?? [];
  const apiError = listError as ApiErrorPayload | null;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Card>
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 }}>
            <div>
              <Typography.Title level={3} style={{ margin: 0 }}>
                Trace Investigation
              </Typography.Title>
              <Typography.Text type="secondary">
                Search distributed traces and inspect synchronized Flame Graph &amp; Span Waterfall
              </Typography.Text>
            </div>
            <Space>
              <Segmented<TimeRangeKey>
                options={['15m', '1h', '6h', '24h', '7d']}
                value={range}
                onChange={(v) => setRange(v)}
              />
              <Button
                icon={<ReloadOutlined />}
                loading={listFetching}
                onClick={() => {
                  setRefreshTick((t) => t + 1);
                  refetchList();
                }}
              >
                Refresh
              </Button>
            </Space>
          </div>

          <Space wrap>
            <Input
              allowClear
              placeholder="Service name"
              style={{ width: 180 }}
              value={serviceFilter}
              onChange={(e) => setServiceFilter(e.target.value)}
            />
            <Select
              allowClear
              placeholder="Environment"
              style={{ width: 150 }}
              value={envFilter}
              onChange={setEnvFilter}
              options={environments.map((e) => ({ label: e.name, value: e.name }))}
            />
            <Select
              allowClear
              placeholder="Status"
              style={{ width: 130 }}
              value={statusFilter}
              onChange={setStatusFilter}
              options={[
                { label: 'Errors Only', value: 'ERROR' },
                { label: 'OK Only', value: 'OK' },
              ]}
            />
            <InputNumber
              min={0}
              placeholder="Min duration (ms)"
              style={{ width: 160 }}
              value={minDurationMs}
              onChange={(v) => setMinDurationMs(v ?? undefined)}
            />
            <Input
              allowClear
              placeholder="Search trace ID, operation, route, SQL"
              prefix={<SearchOutlined />}
              style={{ width: 260 }}
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
            />
          </Space>
        </Space>
      </Card>

      {apiError && (
        <Alert
          type="error"
          showIcon
          message="Failed to search traces"
          description={apiError.message || 'Unable to query ClickHouse traces.'}
          action={
            <Button size="small" onClick={() => refetchList()}>
              Retry
            </Button>
          }
        />
      )}

      <Card>
        <Table<TraceSummaryItem>
          rowKey="traceId"
          loading={listLoading}
          dataSource={items}
          columns={columns}
          scroll={{ x: 'max-content' }}
          pagination={{ pageSize: 20, showSizeChanger: false }}
          onRow={(record) => ({
            onClick: () => openTrace(record.traceId),
            style: { cursor: 'pointer' },
          })}
          locale={{
            emptyText: (
              <Empty description="No traces match your current filters.">
                <Button onClick={() => navigate('/services')}>Back to Service Inventory</Button>
              </Empty>
            ),
          }}
        />
      </Card>
    </Space>
  );
};
