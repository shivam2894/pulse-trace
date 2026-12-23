import React, { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Input,
  Row,
  Segmented,
  Select,
  Space,
  Tag,
  Typography,
} from 'antd';
import {
  AppstoreOutlined,
  BugOutlined,
  CheckCircleOutlined,
  ClearOutlined,
  FireOutlined,
  ReloadOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { apiClient, ApiErrorPayload, ErrorGroupSummaryItem } from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { StatusBadge } from '../components/StatusBadge';
import { VirtualizedTable, VirtualTableColumn } from '../components/VirtualizedTable';
import { ErrorGroupDetailView } from '../components/errors/ErrorGroupDetailView';
import { useGlobalContext } from '../context/GlobalContext';
import {
  ErrorSortKey,
  formatErrorTimestamp,
  getEffectiveOccurrences,
  sortErrorGroups,
} from '../utils/errorUtils';

type TimeRangeKey = '15m' | '1h' | '6h' | '24h' | '7d';
const PAGE_LIMIT = 50;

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
        stroke="var(--pt-danger)"
        strokeWidth="1.8"
        strokeLinejoin="round"
        strokeLinecap="round"
        points={points}
      />
    </svg>
  );
};

export const ErrorsPage: React.FC = () => {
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

  const [serviceFilter, setServiceFilter] = useState(searchParams.get('service') ?? '');
  const [exceptionTypeFilter, setExceptionTypeFilter] = useState('');
  const [searchText, setSearchText] = useState('');
  const [culpritFilter, setCulpritFilter] = useState<'IDENTIFIED' | 'INFERRED' | 'UNAVAILABLE' | undefined>();
  const [sortBy, setSortBy] = useState<ErrorSortKey>('occurrences');
  const [offset, setOffset] = useState(0);

  const selectedFingerprint = searchParams.get('fingerprint');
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
  }, [serviceFilter, envFilter, exceptionTypeFilter, searchText, culpritFilter, timeRange, fromIso, toIso]);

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
      timeRange,
      fromIso,
      toIso,
      offset,
    ],
    queryFn: () =>
      apiClient.fetchTelemetryErrors({
        service: serviceFilter.trim() || undefined,
        environment: envFilter,
        exceptionType: exceptionTypeFilter.trim() || undefined,
        search: searchText.trim() || undefined,
        from: fromIso,
        to: toIso,
        limit: PAGE_LIMIT,
        offset,
      }),
    enabled: !selectedFingerprint,
  });

  const {
    data: errorDetail,
    isLoading: detailLoading,
    error: detailError,
    refetch: refetchDetail,
  } = useQuery({
    queryKey: [
      'telemetry',
      'error-detail',
      selectedFingerprint,
      serviceFilter,
      envFilter,
      timeRange,
      fromIso,
      toIso,
    ],
    queryFn: () =>
      apiClient.fetchTelemetryErrorDetail(selectedFingerprint!, {
        service: serviceFilter.trim() || undefined,
        environment: envFilter,
        from: fromIso,
        to: toIso,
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

  const groups = useMemo(() => {
    const raw = errorSearch?.items ?? [];
    const filtered = culpritFilter ? raw.filter((g) => g.culpritStatus === culpritFilter) : raw;
    return sortErrorGroups(filtered, sortBy);
  }, [errorSearch?.items, culpritFilter, sortBy]);

  if (selectedFingerprint) {
    return (
      <ErrorGroupDetailView
        fingerprint={selectedFingerprint}
        errorDetail={errorDetail}
        isLoading={detailLoading}
        error={detailError}
        onRetry={() => void refetchDetail()}
        onBack={closeGroup}
      />
    );
  }

  const totalOccurrences = groups.reduce((sum, g) => sum + getEffectiveOccurrences(g), 0);
  const identifiedCount = groups.filter((g) => g.culpritStatus === 'IDENTIFIED').length;
  const affectedServicesCount = new Set(groups.map((g) => g.serviceName)).size;
  const apiError = listError as unknown as ApiErrorPayload | null;
  const hasFilters = Boolean(serviceFilter || envFilter || exceptionTypeFilter || searchText || culpritFilter);

  const columns: VirtualTableColumn<ErrorGroupSummaryItem>[] = [
    {
      id: 'exception',
      header: 'Exception',
      cell: (r) => (
        <div style={{ minWidth: 0 }}>
          <Button
            type="link"
            style={{ padding: 0, fontWeight: 600, height: 'auto' }}
            onClick={(e) => {
              e.stopPropagation();
              openGroup(r.fingerprint);
            }}
          >
            {r.exceptionType}
          </Button>
          <Typography.Text
            type="secondary"
            ellipsis
            style={{ fontSize: 12, display: 'block' }}
          >
            {r.sampleMessage || r.normalizedMessage}
          </Typography.Text>
        </div>
      ),
    },
    {
      id: 'service',
      header: 'Service / Env',
      size: 190,
      cell: (r) => (
        <Space size={4} wrap>
          <Tag color="blue">{r.serviceName}</Tag>
          <Tag>{r.environment}</Tag>
        </Space>
      ),
    },
    {
      id: 'culprit',
      header: 'Culprit',
      size: 210,
      cell: (r) => (
        <div style={{ minWidth: 0 }}>
          <StatusBadge status={r.culpritStatus} />
          {r.culprit && (
            <Typography.Text
              ellipsis
              className="pt-mono"
              style={{ fontSize: 11, display: 'block', marginTop: 2 }}
            >
              {r.culprit}
            </Typography.Text>
          )}
        </div>
      ),
    },
    {
      id: 'trend',
      header: 'Trend',
      size: 110,
      cell: (r) => <ErrorTrendSparkline series={r.trendSeries} />,
    },
    {
      id: 'occurrences',
      header: 'Occurrences',
      size: 120,
      cell: (r) => (
        <div>
          <strong className="pt-num">{getEffectiveOccurrences(r).toLocaleString()}</strong>
          <div style={{ fontSize: 11, color: 'var(--pt-text-muted)' }} className="pt-num">
            {r.affectedTracesCount} traces
          </div>
        </div>
      ),
    },
    {
      id: 'lastSeen',
      header: 'Last Seen',
      size: 165,
      cell: (r) => (
        <span className="pt-num" style={{ fontSize: 11, color: 'var(--pt-text-secondary)' }}>
          {formatErrorTimestamp(r.lastSeen)}
        </span>
      ),
    },
    {
      id: 'trace',
      header: 'Latest Trace',
      size: 110,
      cell: (r) =>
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
  ];

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Error Investigation"
        subtitle="Deterministic exception grouping, culprit frame highlighting, and trace correlation"
        breadcrumbs={[{ label: 'Investigate' }, { label: 'Errors' }]}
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
              placeholder="Service name"
              style={{ width: 170 }}
              value={serviceFilter}
              onChange={(e) => setServiceFilter(e.target.value)}
            />
            <Select
              allowClear
              placeholder="Environment"
              style={{ width: 150 }}
              value={envFilter}
              onChange={(val) => setGlobalEnv(val ?? '')}
              options={environments.map((e) => ({ label: e.name, value: e.name }))}
            />
            <Input
              allowClear
              placeholder="Exception type"
              style={{ width: 180 }}
              value={exceptionTypeFilter}
              onChange={(e) => setExceptionTypeFilter(e.target.value)}
            />
            <Input
              allowClear
              placeholder="Search message, culprit, or fingerprint"
              prefix={<SearchOutlined />}
              style={{ width: 240 }}
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
            />
            <Select<'IDENTIFIED' | 'INFERRED' | 'UNAVAILABLE'>
              allowClear
              placeholder="Culprit status"
              aria-label="Filter by culprit status"
              style={{ width: 165 }}
              value={culpritFilter}
              onChange={setCulpritFilter}
              options={[
                { label: 'Identified App Frame', value: 'IDENTIFIED' },
                { label: 'Inferred (Library)', value: 'INFERRED' },
                { label: 'Unavailable', value: 'UNAVAILABLE' },
              ]}
            />
            <Select<ErrorSortKey>
              aria-label="Sort error groups"
              style={{ width: 165 }}
              value={sortBy}
              onChange={setSortBy}
              options={[
                { label: 'Most Occurrences', value: 'occurrences' },
                { label: 'Most Recent', value: 'lastSeen' },
                { label: 'Most Traces', value: 'affectedTraces' },
                { label: 'Exception A–Z', value: 'exceptionType' },
              ]}
            />
            {hasFilters && (
              <Button
                icon={<ClearOutlined />}
                onClick={() => {
                  setServiceFilter('');
                  setGlobalEnv('');
                  setExceptionTypeFilter('');
                  setSearchText('');
                  setCulpritFilter(undefined);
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
            label="Error Groups"
            value={listError ? null : groups.length}
            loading={listLoading}
            tone={groups.length > 0 ? 'danger' : 'success'}
            prefix={<BugOutlined />}
            subtext={`Page limit ${PAGE_LIMIT} · Offset ${offset}`}
          />
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Total Occurrences"
            value={listError ? null : totalOccurrences}
            loading={listLoading}
            tone={totalOccurrences > 0 ? 'warning' : 'neutral'}
            prefix={<FireOutlined />}
          />
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Identified Culprits"
            value={listError ? null : identifiedCount}
            loading={listLoading}
            tone="accent"
            prefix={<CheckCircleOutlined />}
          />
        </Col>
        <Col xs={24} sm={12} xl={6}>
          <MetricCard
            label="Affected Services"
            value={listError ? null : affectedServicesCount}
            loading={listLoading}
            prefix={<AppstoreOutlined />}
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
            <Button size="small" onClick={() => void refetchList()}>
              Retry
            </Button>
          }
        />
      )}

      <Card
        size="small"
        title={`Error Groups (${groups.length})`}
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
              disabled={(errorSearch?.items.length ?? 0) < PAGE_LIMIT}
              onClick={() => setOffset((o) => o + PAGE_LIMIT)}
            >
              Next
            </Button>
          </Space>
        }
      >
        <VirtualizedTable<ErrorGroupSummaryItem>
          data={groups}
          columns={columns}
          getRowId={(r) => r.fingerprint}
          loading={listLoading}
          height={480}
          rowHeight={60}
          ariaLabel="Error groups explorer table"
          onRowClick={(r) => openGroup(r.fingerprint)}
          emptyText={
            hasFilters
              ? 'No error groups matched the active filters.'
              : 'No error groups recorded in the selected time range.'
          }
        />
      </Card>
    </Space>
  );
};
