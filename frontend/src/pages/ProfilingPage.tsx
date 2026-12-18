import React, { useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Alert,
  Button,
  Card,
  Col,
  Empty,
  Row,
  Segmented,
  Select,
  Space,
  Spin,
  Statistic,
  Table,
  Tabs,
  Tag,
  Typography,
} from 'antd';
import {
  ArrowLeftOutlined,
  FireOutlined,
  ReloadOutlined,
  SwapOutlined,
} from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { ProfileMoverItem, apiClient } from '../api/client';
import { FlamegraphExplorer, formatUnitValue } from '../components/FlamegraphExplorer';
import { PageHeader } from '../components/PageHeader';

type TimeRangeKey = '15m' | '1h' | '6h' | '24h' | '7d';

const RANGE_MS: Record<TimeRangeKey, number> = {
  '15m': 15 * 60 * 1000,
  '1h': 60 * 60 * 1000,
  '6h': 6 * 60 * 60 * 1000,
  '24h': 24 * 60 * 60 * 1000,
  '7d': 7 * 24 * 60 * 60 * 1000,
};

const PROFILE_TYPE_OPTIONS = [
  { value: 'cpu', label: 'CPU Time (process_cpu)' },
  { value: 'alloc_bytes', label: 'Allocation Bytes (TLAB)' },
  { value: 'alloc_objects', label: 'Allocation Objects' },
  { value: 'inuse_space', label: 'In-Use Heap Space' },
  { value: 'mutex_delay', label: 'Mutex / Lock Delay' },
  { value: 'block_delay', label: 'Block Delay' },
  { value: 'wall', label: 'Wall Clock' },
];

export const ProfilingPage: React.FC = () => {
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();

  const initialService = searchParams.get('serviceName') || '';
  const initialEnv = searchParams.get('environment') || undefined;
  const initialType = searchParams.get('profileType') || 'cpu';
  const initialTab = searchParams.get('tab') === 'compare' ? 'compare' : 'flamegraph';
  const returnTraceId = searchParams.get('traceId') || '';
  const spanIdFilter = searchParams.get('spanId') || '';

  const [serviceName, setServiceName] = useState(initialService);
  const [environment, setEnvironment] = useState<string | undefined>(initialEnv);
  const [profileType, setProfileType] = useState(initialType);
  const [range, setRange] = useState<TimeRangeKey>('1h');
  const [activeTab, setActiveTab] = useState(initialTab);
  const [refreshTick, setRefreshTick] = useState(0);

  const explicitFrom = searchParams.get('from') ? Number(searchParams.get('from')) : undefined;
  const explicitTo = searchParams.get('to') ? Number(searchParams.get('to')) : undefined;
  const explicitBaseFrom = searchParams.get('baselineFrom') ? Number(searchParams.get('baselineFrom')) : undefined;
  const explicitBaseTo = searchParams.get('baselineTo') ? Number(searchParams.get('baselineTo')) : undefined;
  const explicitCompFrom = searchParams.get('comparisonFrom') ? Number(searchParams.get('comparisonFrom')) : undefined;
  const explicitCompTo = searchParams.get('comparisonTo') ? Number(searchParams.get('comparisonTo')) : undefined;

  const timeWindow = useMemo(() => {
    if (explicitFrom && explicitTo && explicitFrom < explicitTo) {
      return { from: explicitFrom, to: explicitTo };
    }
    const now = Date.now();
    return { from: now - RANGE_MS[range], to: now };
  }, [explicitFrom, explicitTo, range, refreshTick]);

  const compareWindows = useMemo(() => {
    if (explicitBaseFrom && explicitBaseTo && explicitCompFrom && explicitCompTo) {
      return {
        baselineFrom: explicitBaseFrom,
        baselineTo: explicitBaseTo,
        comparisonFrom: explicitCompFrom,
        comparisonTo: explicitCompTo,
      };
    }
    const span = RANGE_MS[range];
    const now = Date.now();
    return {
      baselineFrom: now - span * 2,
      baselineTo: now - span,
      comparisonFrom: now - span,
      comparisonTo: now,
    };
  }, [explicitBaseFrom, explicitBaseTo, explicitCompFrom, explicitCompTo, range, refreshTick]);

  const { data: status, isLoading: statusLoading } = useQuery({
    queryKey: ['profiling', 'status'],
    queryFn: apiClient.getProfilingStatus,
  });

  const { data: labelServices } = useQuery({
    queryKey: ['profiling', 'services', timeWindow.from, timeWindow.to],
    queryFn: () => apiClient.listProfilingLabelValues('service_name', timeWindow.from, timeWindow.to),
    enabled: Boolean(status?.enabled && status?.available),
  });

  const { data: telemetryServices = [] } = useQuery({
    queryKey: ['telemetry', 'services-for-profiling'],
    queryFn: () => apiClient.fetchTelemetryServices({}),
  });

  const { data: environments = [] } = useQuery({
    queryKey: ['environments'],
    queryFn: apiClient.listEnvironments,
  });

  const serviceOptions = useMemo(() => {
    const set = new Set<string>();
    (labelServices?.names ?? []).forEach((s) => {
      if (s) set.add(s);
    });
    telemetryServices.forEach((s) => {
      if (s.serviceName) set.add(s.serviceName);
    });
    if (serviceName) set.add(serviceName);
    return Array.from(set).sort().map((s) => ({ value: s, label: s }));
  }, [labelServices, telemetryServices, serviceName]);

  useEffect(() => {
    if (!serviceName && serviceOptions.length > 0) {
      setServiceName(serviceOptions[0].value);
    }
  }, [serviceName, serviceOptions]);

  const canQuery = Boolean(status?.enabled && status?.available && serviceName);

  const {
    data: flamegraphData,
    isLoading: fgLoading,
    isError: fgError,
    error: fgErrObj,
  } = useQuery({
    queryKey: ['profiling', 'flamegraph', serviceName, environment, profileType, spanIdFilter, timeWindow.from, timeWindow.to],
    queryFn: () =>
      apiClient.getProfilingFlamegraph({
        serviceName,
        environment,
        profileType,
        spanId: spanIdFilter || undefined,
        from: timeWindow.from,
        to: timeWindow.to,
      }),
    enabled: canQuery && activeTab === 'flamegraph',
  });

  const {
    data: compareData,
    isLoading: compareLoading,
    isError: compareError,
    error: compareErrObj,
  } = useQuery({
    queryKey: [
      'profiling',
      'compare',
      serviceName,
      environment,
      profileType,
      compareWindows.baselineFrom,
      compareWindows.baselineTo,
      compareWindows.comparisonFrom,
      compareWindows.comparisonTo,
    ],
    queryFn: () =>
      apiClient.compareProfiles({
        serviceName,
        environment,
        profileType,
        baselineFrom: compareWindows.baselineFrom,
        baselineTo: compareWindows.baselineTo,
        comparisonFrom: compareWindows.comparisonFrom,
        comparisonTo: compareWindows.comparisonTo,
      }),
    enabled: canQuery && activeTab === 'compare',
  });

  const fgPayload = flamegraphData?.flamegraph || flamegraphData?.flamebearer;
  const fgTotal = fgPayload?.total ?? 0;
  const fgNamesCount = fgPayload?.names?.length ?? 0;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Continuous Profiling"
        subtitle="Explore CPU and memory allocation flamegraphs, compare deployment windows, and inspect function-level hot spots"
        actions={
          <Space wrap>
            {returnTraceId && (
              <Button
                icon={<ArrowLeftOutlined />}
                onClick={() => navigate(`/traces?traceId=${encodeURIComponent(returnTraceId)}`)}
              >
                Back to Trace
              </Button>
            )}
            <Segmented<TimeRangeKey>
              options={['15m', '1h', '6h', '24h', '7d']}
              value={range}
              onChange={(val) => {
                setRange(val);
                const next = new URLSearchParams(searchParams);
                next.delete('from');
                next.delete('to');
                setSearchParams(next, { replace: true });
              }}
            />
            <Button icon={<ReloadOutlined />} onClick={() => setRefreshTick((t) => t + 1)}>
              Refresh
            </Button>
          </Space>
        }
      />

      {statusLoading ? (
        <Card>
          <Spin tip="Checking profiling backend status..." />
        </Card>
      ) : !status?.enabled ? (
        <Alert
          type="info"
          showIcon
          message="Continuous profiling is currently disabled"
          description="Enable Pyroscope in platform configuration (APM_PROFILING_ENABLED=true) and enable profiling on your Java agent (-Dpulsetrace.profiling.enabled=true) to collect CPU and allocation flamegraphs."
        />
      ) : !status.available ? (
        <Alert
          type="warning"
          showIcon
          message="Profiling backend unavailable"
          description={status.message || 'The profiling backend is temporarily unreachable. Trace, metric, and log observability remain unaffected.'}
        />
      ) : null}

      <Card size="small">
        <Row gutter={[12, 12]} align="middle">
          <Col xs={24} sm={12} md={8}>
            <Typography.Text type="secondary" style={{ fontSize: 12, display: 'block', marginBottom: 4 }}>
              Service
            </Typography.Text>
            <Select
              showSearch
              style={{ width: '100%' }}
              placeholder="Select profiled service"
              value={serviceName || undefined}
              options={serviceOptions}
              onChange={(v) => setServiceName(v)}
            />
          </Col>
          <Col xs={24} sm={12} md={6}>
            <Typography.Text type="secondary" style={{ fontSize: 12, display: 'block', marginBottom: 4 }}>
              Environment
            </Typography.Text>
            <Select
              allowClear
              style={{ width: '100%' }}
              placeholder="All environments"
              value={environment}
              options={environments.map((e) => ({ value: e.name, label: e.name }))}
              onChange={(v) => setEnvironment(v)}
            />
          </Col>
          <Col xs={24} sm={12} md={10}>
            <Typography.Text type="secondary" style={{ fontSize: 12, display: 'block', marginBottom: 4 }}>
              Profile Type
            </Typography.Text>
            <Select
              style={{ width: '100%' }}
              value={profileType}
              options={PROFILE_TYPE_OPTIONS}
              onChange={(v) => setProfileType(v)}
            />
          </Col>
        </Row>
        {spanIdFilter && (
          <Alert
            style={{ marginTop: 12 }}
            type="info"
            showIcon
            message={`Filtered by span_id: ${spanIdFilter}`}
            action={
              <Button
                size="small"
                onClick={() => {
                  const next = new URLSearchParams(searchParams);
                  next.delete('spanId');
                  setSearchParams(next, { replace: true });
                }}
              >
                Clear Span Filter
              </Button>
            }
          />
        )}
      </Card>

      <Tabs
        activeKey={activeTab}
        onChange={setActiveTab}
        items={[
          {
            key: 'flamegraph',
            label: (
              <span>
                <FireOutlined /> Flamegraph Explorer
              </span>
            ),
            children: (
              <Space direction="vertical" size={16} style={{ width: '100%' }}>
                <Row gutter={[16, 16]}>
                  <Col xs={24} sm={8}>
                    <Card size="small">
                      <Statistic
                        title="Sampled Total"
                        value={fgTotal > 0 ? formatUnitValue(fgTotal, profileType) : 'No samples'}
                      />
                      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                        {serviceName || 'No service selected'}
                      </Typography.Text>
                    </Card>
                  </Col>
                  <Col xs={24} sm={8}>
                    <Card size="small">
                      <Statistic title="Observed Symbols" value={fgNamesCount} />
                      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                        Unique stack frames
                      </Typography.Text>
                    </Card>
                  </Col>
                  <Col xs={24} sm={8}>
                    <Card size="small">
                      <Statistic
                        title="Correlation Scope"
                        value={spanIdFilter ? 'Exact Span' : 'Service Window'}
                      />
                      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                        {spanIdFilter ? `span_id=${spanIdFilter}` : `${range} window`}
                      </Typography.Text>
                    </Card>
                  </Col>
                </Row>

                <Card>
                  {fgLoading ? (
                    <div style={{ padding: 48, textAlign: 'center' }}>
                      <Spin tip="Loading flamegraph..." />
                    </div>
                  ) : fgError ? (
                    <Alert
                      type="error"
                      showIcon
                      message="Failed to load flamegraph"
                      description={fgErrObj instanceof Error ? fgErrObj.message : 'Unexpected profiling query error'}
                    />
                  ) : !serviceName ? (
                    <Empty description="Select a service to inspect continuous profiles." />
                  ) : (
                    <FlamegraphExplorer data={flamegraphData} profileType={profileType} />
                  )}
                </Card>
              </Space>
            ),
          },
          {
            key: 'compare',
            label: (
              <span>
                <SwapOutlined /> Compare Windows
              </span>
            ),
            children: (
              <Space direction="vertical" size={16} style={{ width: '100%' }}>
                {compareLoading ? (
                  <Card>
                    <div style={{ padding: 48, textAlign: 'center' }}>
                      <Spin tip="Comparing baseline and comparison windows..." />
                    </div>
                  </Card>
                ) : compareError ? (
                  <Alert
                    type="error"
                    showIcon
                    message="Failed to compare profile windows"
                    description={compareErrObj instanceof Error ? compareErrObj.message : 'Unexpected comparison error'}
                  />
                ) : !compareData ? (
                  <Card>
                    <Empty description="Select a service to compare profiling windows." />
                  </Card>
                ) : (
                  <>
                    <Alert
                      type={!compareData.baselineAvailable || !compareData.comparisonAvailable ? 'warning' : 'info'}
                      showIcon
                      message={
                        !compareData.baselineAvailable || !compareData.comparisonAvailable
                          ? 'Incomplete profile coverage for comparison'
                          : 'Window Comparison Summary'
                      }
                      description={compareData.explanation}
                    />
                    <Row gutter={[16, 16]}>
                      <Col xs={24} sm={8}>
                        <Card size="small">
                          <Statistic
                            title="Baseline Window"
                            value={compareData.baselineAvailable ? formatUnitValue(compareData.baselineTotal, profileType) : 'Unavailable'}
                          />
                          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                            {`${new Date(compareData.baselineFromMs).toLocaleTimeString()} – ${new Date(compareData.baselineToMs).toLocaleTimeString()}`}
                          </Typography.Text>
                        </Card>
                      </Col>
                      <Col xs={24} sm={8}>
                        <Card size="small">
                          <Statistic
                            title="Comparison Window"
                            value={compareData.comparisonAvailable ? formatUnitValue(compareData.comparisonTotal, profileType) : 'Unavailable'}
                          />
                          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                            {`${new Date(compareData.comparisonFromMs).toLocaleTimeString()} – ${new Date(compareData.comparisonToMs).toLocaleTimeString()}`}
                          </Typography.Text>
                        </Card>
                      </Col>
                      <Col xs={24} sm={8}>
                        <Card size="small">
                          <Statistic
                            title="Net Change"
                            value={
                              compareData.deltaPct !== null && compareData.baselineAvailable && compareData.comparisonAvailable
                                ? `${compareData.deltaPct > 0 ? '+' : ''}${compareData.deltaPct}%`
                                : 'N/A'
                            }
                          />
                          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                            Relative sample volume delta
                          </Typography.Text>
                        </Card>
                      </Col>
                    </Row>
                    <Card title="Top Function Movers (Self Time / Allocation Delta)">
                      <Table<ProfileMoverItem>
                        rowKey="functionName"
                        size="small"
                        pagination={{ pageSize: 10 }}
                        dataSource={compareData.topMovers}
                        locale={{ emptyText: 'No function-level differences available for the selected windows.' }}
                        columns={[
                          {
                            title: 'Function / Symbol',
                            dataIndex: 'functionName',
                            ellipsis: true,
                          },
                          {
                            title: 'Baseline %',
                            dataIndex: 'baselinePct',
                            width: 110,
                            render: (v: number) => `${v.toFixed(2)}%`,
                          },
                          {
                            title: 'Comparison %',
                            dataIndex: 'comparisonPct',
                            width: 120,
                            render: (v: number) => `${v.toFixed(2)}%`,
                          },
                          {
                            title: 'Delta (pts)',
                            dataIndex: 'deltaPctPoints',
                            width: 110,
                            render: (v: number) => `${v > 0 ? '+' : ''}${v.toFixed(2)}%`,
                          },
                          {
                            title: 'Direction',
                            dataIndex: 'direction',
                            width: 120,
                            render: (dir: string) => (
                              <Tag color={dir === 'INCREASED' ? 'red' : dir === 'DECREASED' ? 'green' : 'default'}>
                                {dir}
                              </Tag>
                            ),
                          },
                        ]}
                      />
                    </Card>
                  </>
                )}
              </Space>
            ),
          },
        ]}
      />
    </Space>
  );
};
