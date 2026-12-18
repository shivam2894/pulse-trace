import React, { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Alert,
  Button,
  Card,
  Col,
  Empty,
  Input,
  Row,
  Segmented,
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
  NodeIndexOutlined,
  ReloadOutlined,
  RobotOutlined,
} from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { RcaCandidateItem, apiClient } from '../api/client';
import { MetricCard } from '../components/MetricCard';
import { PageHeader } from '../components/PageHeader';

type TimeRangeKey = '15m' | '1h' | '6h' | '24h' | '7d';

const RANGE_MS: Record<TimeRangeKey, number> = {
  '15m': 15 * 60 * 1000,
  '1h': 60 * 60 * 1000,
  '6h': 6 * 60 * 60 * 1000,
  '24h': 24 * 60 * 60 * 1000,
  '7d': 7 * 24 * 60 * 60 * 1000,
};

const CLASS_COLOR: Record<string, string> = {
  CONFIRMED_CAUSE: 'red',
  LIKELY_UPSTREAM_CAUSE: 'orange',
  OBSERVED_CORRELATION: 'blue',
};

export const RcaPage: React.FC = () => {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();

  const [service, setService] = useState(() => searchParams.get('service') || 'orders-gateway');
  const [environment, setEnvironment] = useState<string | undefined>(() => searchParams.get('environment') || undefined);
  const [range, setRange] = useState<TimeRangeKey>('24h');
  const [refreshTick, setRefreshTick] = useState(0);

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

  const { data: rca, isLoading, isFetching, refetch } = useQuery({
    queryKey: ['rca-analysis', service, environment, timeWindow.from, timeWindow.to],
    queryFn: () =>
      apiClient.analyzeRca({
        service,
        environment,
        from: timeWindow.from,
        to: timeWindow.to,
      }),
    enabled: Boolean(service.trim()),
  });

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Causal Root-Cause Analysis"
        subtitle="Deterministic graph-based upstream/downstream differentiation with temporal onset and trace evidence"
        actions={
          <>
            <Segmented<TimeRangeKey>
              options={['15m', '1h', '6h', '24h', '7d']}
              value={range}
              onChange={setRange}
            />
            <Button
              icon={<ReloadOutlined />}
              loading={isFetching}
              onClick={() => {
                setRefreshTick((t) => t + 1);
                refetch();
              }}
            >
              Analyze
            </Button>
          </>
        }
      />

      <Card size="small">
        <Space wrap>
          <Input
            style={{ width: 240 }}
            placeholder="Target service name"
            value={service}
            onChange={(e) => setService(e.target.value)}
            prefix={<RobotOutlined />}
          />
          <Select
            allowClear
            placeholder="All environments"
            style={{ width: 170 }}
            value={environment}
            onChange={setEnvironment}
            options={environments.map((e) => ({ label: e.name, value: e.name }))}
          />
          <Button icon={<ApartmentOutlined />} onClick={() => navigate(`/topology`)}>
            Open Topology
          </Button>
          <Button icon={<BugOutlined />} onClick={() => navigate(`/errors`)}>
            Open Errors
          </Button>
        </Space>
      </Card>

      {isLoading ? (
        <Card>
          <div style={{ textAlign: 'center', padding: 48 }}>
            <Spin size="large" />
          </div>
        </Card>
      ) : !rca ? (
        <Card>
          <Empty description="Enter a service name to run causal root-cause analysis." />
        </Card>
      ) : (
        <>
          <Row gutter={[16, 16]}>
            <Col xs={24} sm={8}>
              <MetricCard label="Nodes Analyzed" value={rca.totalNodesAnalyzed} tone="accent" />
            </Col>
            <Col xs={24} sm={8}>
              <MetricCard label="Candidate Causes" value={rca.candidates.length} tone={rca.candidates.length > 0 ? 'warning' : 'success'} />
            </Col>
            <Col xs={24} sm={8}>
              <MetricCard label="Correlated Firing Alerts" value={rca.firingAlertsCorrelated} tone={rca.firingAlertsCorrelated > 0 ? 'danger' : 'neutral'} />
            </Col>
          </Row>

          <Alert
            type={rca.candidates[0]?.classification === 'CONFIRMED_CAUSE' ? 'error' : rca.candidates.length > 0 ? 'warning' : 'success'}
            showIcon
            message={`Causal Chain (${rca.analysisMs} ms)`}
            description={rca.causalChainSummary}
          />

          {rca.deploymentCorrelations && rca.deploymentCorrelations.length > 0 && (
            <Card title="Recent Deployment Correlations" size="small">
              <Table
                rowKey="deploymentId"
                size="small"
                pagination={false}
                dataSource={rca.deploymentCorrelations}
                columns={[
                  { title: 'Service', dataIndex: 'serviceName' },
                  { title: 'Version', dataIndex: 'version', render: (v: string) => <Tag color="blue">{v}</Tag> },
                  { title: 'Status', dataIndex: 'status', render: (s: string) => <Tag>{s}</Tag> },
                  {
                    title: 'Correlation',
                    dataIndex: 'classification',
                    render: (c: string) => (
                      <Tag color={c === 'REGRESSION_OBSERVED' ? 'red' : c === 'POSSIBLE_DEPLOYMENT_CORRELATION' ? 'orange' : 'default'}>
                        {c}
                      </Tag>
                    ),
                  },
                  { title: 'Deployed (UTC)', dataIndex: 'deployedAt' },
                  { title: 'Summary', dataIndex: 'summary' },
                ]}
              />
            </Card>
          )}

          <Card title="Ranked Root-Cause Candidates" size="small">
            {rca.candidates.length === 0 ? (
              <Empty description="No degraded dependencies or abnormal latency/error spikes detected in this window." />
            ) : (
              <Table<RcaCandidateItem>
                rowKey="nodeId"
                dataSource={rca.candidates}
                scroll={{ x: 'max-content' }}
                pagination={false}
                columns={[
                  {
                    title: 'Node',
                    key: 'node',
                    render: (_: unknown, c: RcaCandidateItem) => (
                      <Space direction="vertical" size={2}>
                        <strong>{c.nodeId}</strong>
                        <Tag>{c.nodeType}</Tag>
                      </Space>
                    ),
                  },
                  {
                    title: 'Classification',
                    dataIndex: 'classification',
                    render: (cl: string) => <Tag color={CLASS_COLOR[cl] ?? 'default'}>{cl}</Tag>,
                  },
                  {
                    title: 'Evidence Score',
                    dataIndex: 'evidenceScore',
                    render: (s: number) => <strong>{s} / 100</strong>,
                  },
                  {
                    title: 'Onset (UTC)',
                    dataIndex: 'onsetTime',
                    render: (t?: string | null) => t || '—',
                  },
                  {
                    title: 'Latency & Error Delta',
                    key: 'delta',
                    render: (_: unknown, c: RcaCandidateItem) => (
                      <Space direction="vertical" size={2}>
                        <Typography.Text>
                          P95: {c.baselineP95Ms.toFixed(1)} ms → <strong>{c.peakP95Ms.toFixed(1)} ms</strong>
                        </Typography.Text>
                        <Typography.Text type="secondary">
                          Error: {c.baselineErrorRatePct.toFixed(2)}% → {c.peakErrorRatePct.toFixed(2)}%
                        </Typography.Text>
                      </Space>
                    ),
                  },
                  {
                    title: 'Supporting Evidence',
                    key: 'bullets',
                    render: (_: unknown, c: RcaCandidateItem) => (
                      <Space direction="vertical" size={4}>
                        {c.evidenceBullets.map((b) => (
                          <Typography.Text key={b} style={{ fontSize: 12 }}>
                            • {b}
                          </Typography.Text>
                        ))}
                        {c.traceIds.length > 0 && (
                          <Space size={4} wrap>
                            {c.traceIds.slice(0, 3).map((tid) => (
                              <Button
                                key={tid}
                                size="small"
                                type="link"
                                icon={<NodeIndexOutlined />}
                                onClick={() => navigate(`/traces?traceId=${encodeURIComponent(tid)}`)}
                              >
                                {tid.slice(0, 10)}…
                              </Button>
                            ))}
                          </Space>
                        )}
                      </Space>
                    ),
                  },
                ]}
              />
            )}
          </Card>

          {rca.profilingEvidence && rca.profilingEvidence.length > 0 && (
            <Card title="Continuous Profiling Evidence (Temporal Association)">
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                {rca.profilingEvidence.map((pe) => (
                  <Card
                    key={`${pe.serviceName}-${pe.profileType}`}
                    size="small"
                    type="inner"
                    title={
                      <Space>
                        <strong>{pe.serviceName}</strong>
                        <Tag color="blue">{pe.correlationStrength}</Tag>
                      </Space>
                    }
                    extra={
                      <Button
                        size="small"
                        onClick={() =>
                          navigate(
                            `/profiling?serviceName=${encodeURIComponent(pe.serviceName)}&from=${pe.fromMs}&to=${pe.toMs}`,
                          )
                        }
                      >
                        View Flamegraph
                      </Button>
                    }
                  >
                    <Space direction="vertical" size={6} style={{ width: '100%' }}>
                      <Typography.Text>{pe.summary}</Typography.Text>
                      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                        Limitation: {pe.limitations}
                      </Typography.Text>
                      {pe.topHotspots.length > 0 && (
                        <Space wrap>
                          {pe.topHotspots.slice(0, 4).map((h) => (
                            <Tag key={h.functionName}>
                              {h.functionName}: {h.pctOfTotal.toFixed(1)}%
                            </Tag>
                          ))}
                        </Space>
                      )}
                    </Space>
                  </Card>
                ))}
              </Space>
            </Card>
          )}
        </>
      )}
    </Space>
  );
};
