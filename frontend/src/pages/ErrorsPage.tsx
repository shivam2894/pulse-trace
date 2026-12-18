import React, { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Descriptions,
  Empty,
  Input,
  Row,
  Segmented,
  Select,
  Space,
  Spin,
  Statistic,
  Switch,
  Table,
  Tag,
  Typography,
} from 'antd';
import { ArrowLeftOutlined, BugOutlined, CheckCircleOutlined, FireOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate, useSearchParams } from 'react-router-dom';
import {
  apiClient,
  ApiErrorPayload,
  ErrorGroupSummaryItem,
  ErrorOccurrenceItem,
  StackFrameItem,
} from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';

type TimeRangeKey = '15m' | '1h' | '6h' | '24h' | '7d';

const RANGE_MS: Record<TimeRangeKey, number> = {
  '15m': 15 * 60 * 1000,
  '1h': 60 * 60 * 1000,
  '6h': 6 * 60 * 60 * 1000,
  '24h': 24 * 60 * 60 * 1000,
  '7d': 7 * 24 * 60 * 60 * 1000,
};

const ErrorTrendSparkline: React.FC<{ series: number[] }> = ({ series }) => {
  if (!series || series.length === 0) {
    return <Typography.Text type="secondary">—</Typography.Text>;
  }
  const width = 96;
  const height = 24;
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
    <svg width={width} height={height} viewBox={`0 0 ${width} ${height}`} aria-label="error-trend-sparkline">
      <polyline
        fill="none"
        stroke="#cf1322"
        strokeWidth="1.8"
        strokeLinejoin="round"
        strokeLinecap="round"
        points={points}
      />
    </svg>
  );
};

function culpritTag(status: 'IDENTIFIED' | 'INFERRED' | 'UNAVAILABLE') {
  if (status === 'IDENTIFIED') return <Tag color="gold">Identified App Frame</Tag>;
  if (status === 'INFERRED') return <Tag color="orange">Inferred (Library Only)</Tag>;
  return <Tag>Unavailable</Tag>;
}

export const ErrorsPage: React.FC = () => {
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();

  const [serviceFilter, setServiceFilter] = useState(searchParams.get('service') ?? '');
  const [envFilter, setEnvFilter] = useState<string | undefined>(searchParams.get('environment') || undefined);
  const [exceptionTypeFilter, setExceptionTypeFilter] = useState('');
  const [searchText, setSearchText] = useState('');
  const [range, setRange] = useState<TimeRangeKey>('24h');
  const [refreshTick, setRefreshTick] = useState(0);
  const [showLibraryFrames, setShowLibraryFrames] = useState(false);
  const [showRawStack, setShowRawStack] = useState(false);

  const selectedFingerprint = searchParams.get('fingerprint');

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
    data: errorSearch,
    isLoading: listLoading,
    isFetching: listFetching,
    error: listError,
    refetch: refetchList,
  } = useQuery({
    queryKey: [
      'telemetry',
      'errors',
      serviceFilter,
      envFilter,
      exceptionTypeFilter,
      searchText,
      timeWindow.from,
      timeWindow.to,
    ],
    queryFn: () =>
      apiClient.fetchTelemetryErrors({
        service: serviceFilter.trim() || undefined,
        environment: envFilter,
        exceptionType: exceptionTypeFilter.trim() || undefined,
        search: searchText.trim() || undefined,
        from: timeWindow.from,
        to: timeWindow.to,
        limit: 50,
        offset: 0,
      }),
    enabled: !selectedFingerprint,
  });

  const {
    data: errorDetail,
    isLoading: detailLoading,
    error: detailError,
    refetch: refetchDetail,
  } = useQuery({
    queryKey: ['telemetry', 'error-detail', selectedFingerprint, serviceFilter, envFilter, timeWindow.from, timeWindow.to],
    queryFn: () =>
      apiClient.fetchTelemetryErrorDetail(selectedFingerprint!, {
        service: serviceFilter.trim() || undefined,
        environment: envFilter,
        from: timeWindow.from,
        to: timeWindow.to,
      }),
    enabled: Boolean(selectedFingerprint),
  });

  const openGroup = (fingerprint: string) => {
    const next = new URLSearchParams(searchParams);
    next.set('fingerprint', fingerprint);
    setSearchParams(next);
  };

  const closeGroup = () => {
    const next = new URLSearchParams(searchParams);
    next.delete('fingerprint');
    setSearchParams(next);
  };

  if (selectedFingerprint) {
    const frames: StackFrameItem[] = errorDetail?.stackFrames ?? [];
    const libraryCount = frames.filter((f) => f.libraryFrame).length;
    const visibleFrames = showLibraryFrames ? frames : frames.filter((f) => !f.libraryFrame);

    return (
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <Card>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 }}>
            <Space>
              <Button icon={<ArrowLeftOutlined />} onClick={closeGroup}>
                Back to Error Groups
              </Button>
              <div>
                <Typography.Title level={4} style={{ margin: 0 }}>
                  {errorDetail?.exceptionType ?? 'Error Group'}
                </Typography.Title>
                <Typography.Text code>{selectedFingerprint}</Typography.Text>
              </div>
            </Space>
            {errorDetail && (
              <Space wrap>
                <Tag color="blue">{errorDetail.serviceName}</Tag>
                <Tag>{errorDetail.environment}</Tag>
                <Tag color="red">{errorDetail.occurrenceCount} occurrences</Tag>
                <Tag>{errorDetail.affectedTracesCount} traces</Tag>
              </Space>
            )}
          </div>
        </Card>

        {detailError && (
          <Alert
            type="error"
            showIcon
            message="Failed to load error group details"
            description={(detailError as unknown as ApiErrorPayload).message || 'Unable to fetch error group.'}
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
        ) : !errorDetail ? (
          <Card>
            <Empty description="Error group not found in the selected time range." />
          </Card>
        ) : (
          <>
            <Card size="small">
              <Descriptions size="small" column={{ xs: 1, md: 2 }} bordered>
                <Descriptions.Item label="Sample Message">{errorDetail.sampleMessage || '—'}</Descriptions.Item>
                <Descriptions.Item label="Normalized Pattern">
                  <code>{errorDetail.normalizedMessage || '—'}</code>
                </Descriptions.Item>
                <Descriptions.Item label="First Seen">{errorDetail.firstSeen}</Descriptions.Item>
                <Descriptions.Item label="Last Seen">{errorDetail.lastSeen}</Descriptions.Item>
                <Descriptions.Item label="Culprit" span={2}>
                  <Space wrap>
                    {culpritTag(errorDetail.culpritStatus)}
                    {errorDetail.culprit ? (
                      <Typography.Text code strong>
                        {errorDetail.culprit}
                      </Typography.Text>
                    ) : (
                      <Typography.Text type="secondary">
                        No stack trace frames captured in telemetry
                      </Typography.Text>
                    )}
                  </Space>
                </Descriptions.Item>
              </Descriptions>
            </Card>

            <Card
              size="small"
              title="Stack Trace & Culprit Analysis"
              extra={
                <Space>
                  {libraryCount > 0 && (
                    <Space size={6}>
                      <Typography.Text type="secondary">
                        Show library frames ({libraryCount} collapsed)
                      </Typography.Text>
                      <Switch
                        aria-label="Show library frames"
                        checked={showLibraryFrames}
                        onChange={setShowLibraryFrames}
                      />
                    </Space>
                  )}
                  {errorDetail.rawStacktrace && (
                    <Button size="small" onClick={() => setShowRawStack((v) => !v)}>
                      {showRawStack ? 'Parsed Frames' : 'Raw Stack Trace'}
                    </Button>
                  )}
                </Space>
              }
            >
              {showRawStack && errorDetail.rawStacktrace ? (
                <pre
                  style={{
                    background: 'var(--pt-bg-code)',
                    border: '1px solid var(--pt-border)',
                    color: 'var(--pt-text-primary)',
                    padding: 12,
                    borderRadius: 6,
                    overflowX: 'auto',
                    fontSize: 12,
                    margin: 0,
                  }}
                >
                  {errorDetail.rawStacktrace}
                </pre>
              ) : visibleFrames.length === 0 ? (
                <Empty
                  image={Empty.PRESENTED_IMAGE_SIMPLE}
                  description={
                    frames.length > 0
                      ? 'Only framework/library frames present. Toggle "Show library frames" to inspect them.'
                      : 'No stack trace was emitted with this error.'
                  }
                />
              ) : (
                <Space direction="vertical" size={6} style={{ width: '100%' }}>
                  {visibleFrames.map((f, idx) => (
                    <div
                      key={`${f.className}-${f.methodName}-${idx}`}
                      data-testid={f.culprit ? 'culprit-frame' : f.libraryFrame ? 'library-frame' : 'app-frame'}
                      style={{
                        padding: '8px 12px',
                        borderRadius: 6,
                        background: f.culprit
                          ? 'var(--pt-culprit-bg)'
                          : f.libraryFrame
                          ? 'var(--pt-bg-subtle)'
                          : 'var(--pt-app-frame-bg)',
                        border: f.culprit
                          ? '1px solid var(--pt-culprit-border)'
                          : '1px solid var(--pt-border)',
                        borderLeft: f.culprit ? '4px solid var(--pt-warning)' : undefined,
                      }}
                    >
                      <Space wrap>
                        {f.culprit && <Tag color="gold">Culprit</Tag>}
                        {f.libraryFrame && <Tag>Library</Tag>}
                        {!f.libraryFrame && !f.culprit && <Tag color="green">App</Tag>}
                        <Typography.Text
                          code
                          type={f.libraryFrame ? 'secondary' : undefined}
                          strong={f.culprit}
                        >
                          {f.raw}
                        </Typography.Text>
                      </Space>
                    </div>
                  ))}
                </Space>
              )}
            </Card>

            <Card size="small" title={`Recent Occurrences (${errorDetail.occurrences.length})`}>
              <Table<ErrorOccurrenceItem>
                rowKey={(o) => `${o.traceId}-${o.spanId}`}
                dataSource={errorDetail.occurrences}
                pagination={{ pageSize: 10, showSizeChanger: false }}
                columns={[
                  {
                    title: 'Trace ID',
                    dataIndex: 'traceId',
                    key: 'traceId',
                    render: (traceId: string) => (
                      <Button
                        type="link"
                        style={{ padding: 0, fontFamily: 'monospace' }}
                        onClick={() => navigate(`/traces?traceId=${encodeURIComponent(traceId)}`)}
                      >
                        {traceId.slice(0, 16)}…
                      </Button>
                    ),
                  },
                  { title: 'Span', dataIndex: 'spanName', key: 'spanName' },
                  {
                    title: 'HTTP',
                    key: 'http',
                    render: (_: unknown, r: ErrorOccurrenceItem) =>
                      r.httpMethod || r.httpStatusCode ? (
                        <Space size={4}>
                          {r.httpMethod && <Tag>{r.httpMethod}</Tag>}
                          {r.httpRoute && <code>{r.httpRoute}</code>}
                          {r.httpStatusCode && <Tag color="red">{r.httpStatusCode}</Tag>}
                        </Space>
                      ) : (
                        '—'
                      ),
                  },
                  { title: 'Message', dataIndex: 'message', key: 'message' },
                  { title: 'Timestamp', dataIndex: 'timestamp', key: 'timestamp' },
                ]}
              />
            </Card>
          </>
        )}
      </Space>
    );
  }

  const groups = errorSearch?.items ?? [];
  const totalOccurrences = groups.reduce((sum, g) => sum + g.occurrenceCount, 0);
  const identifiedCount = groups.filter((g) => g.culpritStatus === 'IDENTIFIED').length;
  const apiError = listError as unknown as ApiErrorPayload | null;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Error Investigation"
        subtitle="Deterministic exception grouping, culprit frame highlighting, and trace correlation"
        actions={
          <>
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
          </>
        }
        filters={
          <>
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
            <Input
              allowClear
              placeholder="Exception type"
              style={{ width: 200 }}
              value={exceptionTypeFilter}
              onChange={(e) => setExceptionTypeFilter(e.target.value)}
            />
            <Input
              allowClear
              placeholder="Search message, culprit, or fingerprint"
              prefix={<SearchOutlined />}
              style={{ width: 260 }}
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
            />
          </>
        }
      />

      <Row gutter={[16, 16]}>
        <Col xs={24} sm={8}>
          <MetricCard
            label="Error Groups"
            value={groups.length}
            tone={groups.length > 0 ? 'danger' : 'success'}
            prefix={<BugOutlined />}
          />
        </Col>
        <Col xs={24} sm={8}>
          <MetricCard
            label="Total Occurrences"
            value={totalOccurrences}
            tone={totalOccurrences > 0 ? 'warning' : 'neutral'}
            prefix={<FireOutlined />}
          />
        </Col>
        <Col xs={24} sm={8}>
          <MetricCard
            label="Identified Culprits"
            value={identifiedCount}
            tone="accent"
            prefix={<CheckCircleOutlined />}
          />
        </Col>
      </Row>

      {errorSearch?.rawScanCapped && (
        <Alert
          type="info"
          showIcon
          message="Showing stack-frame groups from the latest 500 error spans"
          description={`Total rollup error count in this window: ${(errorSearch.totalRollupErrors ?? totalOccurrences).toLocaleString()}.`}
        />
      )}

      {apiError && (
        <Alert
          type="error"
          showIcon
          message="Failed to load error groups"
          description={apiError.message || 'Unable to query ClickHouse error telemetry.'}
          action={
            <Button size="small" onClick={() => refetchList()}>
              Retry
            </Button>
          }
        />
      )}

      <Card>
        <Table<ErrorGroupSummaryItem>
          rowKey="fingerprint"
          loading={listLoading}
          dataSource={groups}
          scroll={{ x: 'max-content' }}
          pagination={{ pageSize: 20, showSizeChanger: false }}
          onRow={(record) => ({
            onClick: () => openGroup(record.fingerprint),
            style: { cursor: 'pointer' },
          })}
          locale={{
            emptyText: (
              <Empty description="No error groups recorded in the selected time range." />
            ),
          }}
          columns={[
            {
              title: 'Exception',
              key: 'exception',
              render: (_: unknown, r: ErrorGroupSummaryItem) => (
                <div>
                  <Button
                    type="link"
                    style={{ padding: 0, fontWeight: 600 }}
                    onClick={(e) => {
                      e.stopPropagation();
                      openGroup(r.fingerprint);
                    }}
                  >
                    {r.exceptionType}
                  </Button>
                  <div style={{ fontSize: 12, color: '#595959' }}>{r.sampleMessage}</div>
                </div>
              ),
            },
            {
              title: 'Service / Env',
              key: 'service',
              render: (_: unknown, r: ErrorGroupSummaryItem) => (
                <Space size={4}>
                  <Tag color="blue">{r.serviceName}</Tag>
                  <Tag>{r.environment}</Tag>
                </Space>
              ),
            },
            {
              title: 'Culprit',
              key: 'culprit',
              render: (_: unknown, r: ErrorGroupSummaryItem) => (
                <div>
                  {culpritTag(r.culpritStatus)}
                  {r.culprit && (
                    <div style={{ fontSize: 12, fontFamily: 'monospace', marginTop: 2 }}>{r.culprit}</div>
                  )}
                </div>
              ),
            },
            {
              title: 'Trend',
              dataIndex: 'trendSeries',
              key: 'trendSeries',
              render: (series: number[]) => <ErrorTrendSparkline series={series} />,
            },
            {
              title: 'Occurrences',
              key: 'occurrenceCount',
              render: (_: unknown, r: ErrorGroupSummaryItem) => (
                <div>
                  <strong>{(r.rollupErrorCount ?? r.occurrenceCount).toLocaleString()}</strong>
                  <div style={{ fontSize: 11, color: 'var(--pt-text-muted)' }}>
                    {r.affectedTracesCount} traces
                  </div>
                </div>
              ),
            },
            {
              title: 'Latest Trace',
              key: 'latestTraceId',
              render: (_: unknown, r: ErrorGroupSummaryItem) =>
                r.latestTraceId ? (
                  <Button
                    size="small"
                    onClick={(e) => {
                      e.stopPropagation();
                      navigate(`/traces?traceId=${encodeURIComponent(r.latestTraceId!)}`);
                    }}
                  >
                    View Trace
                  </Button>
                ) : (
                  '—'
                ),
            },
          ]}
        />
      </Card>
    </Space>
  );
};
