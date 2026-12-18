import React, { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Empty,
  Input,
  Progress,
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
  BugOutlined,
  GlobalOutlined,
  ReloadOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import {
  apiClient,
  type ApiErrorPayload,
  type RumErrorSummaryItem,
  type RumRoutePerformanceItem,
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

function ratingColor(rating: string): string {
  if (rating === 'good') return 'green';
  if (rating === 'needs-improvement') return 'orange';
  return 'red';
}

export const RumPage: React.FC = () => {
  const navigate = useNavigate();
  const [windowMins, setWindowMins] = useState<number>(60);
  const [appName, setAppName] = useState<string>('');
  const [environment, setEnvironment] = useState<string>('');

  const timeRange = useMemo(() => {
    const to = new Date();
    const from = new Date(to.getTime() - windowMins * 60 * 1000);
    return { from: from.toISOString(), to: to.toISOString() };
  }, [windowMins]);

  const overviewQuery = useQuery({
    queryKey: ['rum', 'overview', appName, environment, windowMins],
    queryFn: () =>
      apiClient.getRumOverview({
        appName: appName || undefined,
        environment: environment || undefined,
        ...timeRange,
      }),
  });

  const routesQuery = useQuery({
    queryKey: ['rum', 'routes', appName, environment, windowMins],
    queryFn: () =>
      apiClient.getRumRoutes({
        appName: appName || undefined,
        environment: environment || undefined,
        ...timeRange,
        limit: 25,
      }),
  });

  const errorsQuery = useQuery({
    queryKey: ['rum', 'errors', appName, environment, windowMins],
    queryFn: () =>
      apiClient.getRumErrors({
        appName: appName || undefined,
        environment: environment || undefined,
        ...timeRange,
        limit: 25,
      }),
  });

  const overview = overviewQuery.data;
  const routes = routesQuery.data ?? [];
  const errors = errorsQuery.data ?? [];

  const chartSeries = useMemo(() => {
    const pts = [...(overview?.timeseries ?? [])].sort(
      (a, b) => new Date(a.bucket).getTime() - new Date(b.bucket).getTime(),
    );
    return {
      timestamps: pts.map((p) => Math.floor(new Date(p.bucket).getTime() / 1000)),
      lcp: pts.map((p) => p.lcpP75Ms),
      inp: pts.map((p) => p.inpP75Ms),
      pageViews: pts.map((p) => p.pageViews),
      jsErrors: pts.map((p) => p.jsErrors),
    };
  }, [overview]);

  const refetchAll = () => {
    void overviewQuery.refetch();
    void routesQuery.refetch();
    void errorsQuery.refetch();
  };

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Browser RUM & Core Web Vitals"
        subtitle="Real-user LCP, INP, CLS, FCP, TTFB, route breakdowns, JS errors, and backend trace correlation."
        badge={<Tag color="purple">Phase 8C</Tag>}
        actions={
          <Space>
            <Select
              aria-label="RUM time window"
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
            <Input
              allowClear
              placeholder="Filter by app name..."
              value={appName}
              onChange={(e) => setAppName(e.target.value)}
              style={{ width: 200 }}
            />
            <Input
              allowClear
              placeholder="Environment (e.g. production)"
              value={environment}
              onChange={(e) => setEnvironment(e.target.value)}
              style={{ width: 200 }}
            />
          </Space>
        }
      />

      {overviewQuery.error && (
        <Alert
          type="error"
          showIcon
          message="Failed to load Browser RUM data"
          description={
            (overviewQuery.error as unknown as ApiErrorPayload)?.message ||
            'Unable to query RUM metrics.'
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
            label="Page Views"
            value={overview?.pageViews ?? 0}
            tone="accent"
            prefix={<GlobalOutlined />}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="JS Errors"
            value={overview?.jsErrors ?? 0}
            tone={(overview?.jsErrors ?? 0) > 0 ? 'danger' : 'neutral'}
            prefix={<BugOutlined />}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="JS Error Rate"
            value={overview?.jsErrorRatePct ?? 0}
            decimals={2}
            suffix="%"
            tone={(overview?.jsErrorRatePct ?? 0) > 2 ? 'danger' : 'neutral'}
          />
        </Col>
        <Col xs={12} md={6}>
          <MetricCard
            label="Tracked Routes"
            value={routes.length}
            tone="success"
            prefix={<ThunderboltOutlined />}
          />
        </Col>
      </Row>

      <Card
        title="Core Web Vitals (p75)"
        extra={
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            Retention: 14d raw events · 30d 1m vitals rollup
          </Typography.Text>
        }
      >
        {overviewQuery.isLoading ? (
          <div style={{ textAlign: 'center', padding: 32 }}>
            <Spin />
          </div>
        ) : !overview || overview.vitals.length === 0 ? (
          <Empty description="No Core Web Vitals recorded yet." />
        ) : (
          <Row gutter={[16, 16]}>
            {overview.vitals.map((v) => {
              const sampleTag =
                v.sampleCount < 30 ? (
                  <Tag color="gold">Low sample (n={v.sampleCount} &lt; 30)</Tag>
                ) : v.sampleCount < 100 ? (
                  <Tag color="blue">Moderate (n={v.sampleCount})</Tag>
                ) : (
                  <Tag color="green">Stable (n={v.sampleCount})</Tag>
                );
              return (
                <Col xs={24} sm={12} md={8} lg={4} key={v.vitalName} style={{ minWidth: 190 }}>
                  <Card size="small">
                    <Space direction="vertical" size={6} style={{ width: '100%' }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                        <Typography.Text strong>{v.vitalName}</Typography.Text>
                        <Tag color={ratingColor(v.rating)}>{v.rating}</Tag>
                      </div>
                      <Typography.Title level={4} style={{ margin: 0 }}>
                        {v.vitalName === 'CLS' ? v.p75Value.toFixed(3) : `${v.p75Value.toFixed(0)} ms`}
                      </Typography.Title>
                      <div>{sampleTag}</div>
                      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                        {v.sampleCount} samples · {v.goodPct.toFixed(0)}% good
                      </Typography.Text>
                      <Progress
                        percent={Math.round(v.goodPct)}
                        size="small"
                        showInfo={false}
                        strokeColor="#10b981"
                      />
                    </Space>
                  </Card>
                </Col>
              );
            })}
          </Row>
        )}
      </Card>

      <Row gutter={[16, 16]}>
        <Col xs={24} lg={12}>
          <Card size="small">
            <UPlotTimeSeriesChart
              title="LCP & INP (p75 ms)"
              timestamps={chartSeries.timestamps}
              unit="ms"
              series={[
                { label: 'LCP p75', stroke: '#6366f1', values: chartSeries.lcp },
                { label: 'INP p75', stroke: '#f59e0b', values: chartSeries.inp },
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card size="small">
            <UPlotTimeSeriesChart
              title="Page Views & JS Errors"
              timestamps={chartSeries.timestamps}
              series={[
                { label: 'Page Views', stroke: '#10b981', values: chartSeries.pageViews },
                { label: 'JS Errors', stroke: '#ef4444', values: chartSeries.jsErrors },
              ]}
            />
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]}>
        <Col xs={24} lg={14}>
          <Card title="Route Performance">
            {routes.length === 0 ? (
              <Empty description="No route metrics yet." />
            ) : (
              <Table<RumRoutePerformanceItem>
                rowKey="route"
                dataSource={routes}
                size="small"
                pagination={{ pageSize: 8 }}
                columns={[
                  { title: 'Route', dataIndex: 'route', render: (v: string) => <code>{v}</code> },
                  { title: 'Views', dataIndex: 'pageViews' },
                  {
                    title: 'LCP p75',
                    dataIndex: 'lcpP75Ms',
                    render: (v: number) => `${v.toFixed(0)} ms`,
                  },
                  {
                    title: 'INP p75',
                    dataIndex: 'inpP75Ms',
                    render: (v: number) => `${v.toFixed(0)} ms`,
                  },
                  {
                    title: 'CLS p75',
                    dataIndex: 'clsP75',
                    render: (v: number) => v.toFixed(3),
                  },
                  {
                    title: 'JS Errors',
                    dataIndex: 'jsErrors',
                    render: (v: number) => (
                      <Tag color={v > 0 ? 'red' : 'default'}>{v}</Tag>
                    ),
                  },
                ]}
              />
            )}
          </Card>
        </Col>
        <Col xs={24} lg={10}>
          <Card title="Browsers & Devices">
            <Space direction="vertical" size={12} style={{ width: '100%' }}>
              <div>
                <Typography.Text strong>Browsers</Typography.Text>
                {(overview?.browsers ?? []).length === 0 ? (
                  <div>
                    <Typography.Text type="secondary">No browser data</Typography.Text>
                  </div>
                ) : (
                  (overview?.browsers ?? []).map((b) => (
                    <div key={b.name} style={{ marginTop: 6 }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between' }}>
                        <span>{b.name}</span>
                        <span>
                          {b.count} ({b.sharePct.toFixed(1)}%)
                        </span>
                      </div>
                      <Progress percent={Math.round(b.sharePct)} size="small" showInfo={false} />
                    </div>
                  ))
                )}
              </div>
              <div>
                <Typography.Text strong>Devices</Typography.Text>
                {(overview?.devices ?? []).length === 0 ? (
                  <div>
                    <Typography.Text type="secondary">No device data</Typography.Text>
                  </div>
                ) : (
                  (overview?.devices ?? []).map((d) => (
                    <div key={d.name} style={{ marginTop: 6 }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between' }}>
                        <span>{d.name}</span>
                        <span>
                          {d.count} ({d.sharePct.toFixed(1)}%)
                        </span>
                      </div>
                      <Progress
                        percent={Math.round(d.sharePct)}
                        size="small"
                        showInfo={false}
                        strokeColor="#6366f1"
                      />
                    </div>
                  ))
                )}
              </div>
            </Space>
          </Card>
        </Col>
      </Row>

      <Card title="JavaScript Errors">
        {errors.length === 0 ? (
          <Empty description="No JavaScript errors recorded." />
        ) : (
          <Table<RumErrorSummaryItem>
            rowKey={(r, idx) => `${r.errorMessage}-${r.route}-${idx}`}
            dataSource={errors}
            size="small"
            pagination={{ pageSize: 8 }}
            columns={[
              {
                title: 'Error Message',
                dataIndex: 'errorMessage',
                ellipsis: true,
              },
              { title: 'Route', dataIndex: 'route', render: (v: string) => <code>{v}</code> },
              { title: 'Browser', dataIndex: 'browserName' },
              { title: 'Occurrences', dataIndex: 'occurrences' },
              {
                title: 'Trace',
                dataIndex: 'sampleTraceId',
                render: (tid?: string | null) =>
                  tid ? (
                    <Button
                      size="small"
                      type="link"
                      icon={<ApartmentOutlined />}
                      onClick={() => navigate(`/traces?traceId=${encodeURIComponent(tid)}`)}
                    >
                      {tid.slice(0, 8)}...
                    </Button>
                  ) : (
                    '—'
                  ),
              },
            ]}
          />
        )}
      </Card>
    </Space>
  );
};
