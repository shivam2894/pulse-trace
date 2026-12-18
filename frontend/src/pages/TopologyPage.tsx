import React, { useEffect, useMemo, useRef, useState } from 'react';
import cytoscape, { Core } from 'cytoscape';
import {
  Alert,
  Button,
  Card,
  Col,
  Descriptions,
  Empty,
  Row,
  Segmented,
  Select,
  Space,
  Spin,
  Table,
  Tag,
  Tooltip,
  Typography,
} from 'antd';
import {
  ApartmentOutlined,
  BranchesOutlined,
  ExpandOutlined,
  ReloadOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import {
  apiClient,
  ApiErrorPayload,
  TopologyEdgeItem,
  TopologyNodeItem,
  TraceSummaryItem,
} from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { StatusBadge, StatusKind } from '../components/StatusBadge';
import { useTheme } from '../theme/ThemeProvider';

type TimeRangeKey = '15m' | '1h' | '6h' | '24h' | '7d';

const RANGE_MS: Record<TimeRangeKey, number> = {
  '15m': 15 * 60 * 1000,
  '1h': 60 * 60 * 1000,
  '6h': 6 * 60 * 60 * 1000,
  '24h': 24 * 60 * 60 * 1000,
  '7d': 7 * 24 * 60 * 60 * 1000,
};

const HEALTH_COLOR: Record<string, string> = {
  HEALTHY: '#10b981',
  DEGRADED: '#f59e0b',
  ERROR: '#ef4444',
  UNKNOWN: '#64748b',
};

export const TopologyPage: React.FC = () => {
  const navigate = useNavigate();
  const { resolvedTheme } = useTheme();
  const isDark = resolvedTheme === 'dark';

  const [range, setRange] = useState<TimeRangeKey>('24h');
  const [environment, setEnvironment] = useState<string | undefined>();
  const [focusService, setFocusService] = useState<string | undefined>();
  const [depth, setDepth] = useState<number>(0);
  const [dependencyType, setDependencyType] = useState<string | undefined>();
  const [healthStatus, setHealthStatus] = useState<string | undefined>();
  const [refreshTick, setRefreshTick] = useState(0);

  const [selectedNode, setSelectedNode] = useState<TopologyNodeItem | null>(null);
  const [selectedEdge, setSelectedEdge] = useState<TopologyEdgeItem | null>(null);

  const cyContainerRef = useRef<HTMLDivElement | null>(null);
  const cyRef = useRef<Core | null>(null);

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
    data: graph,
    isLoading,
    isFetching,
    error,
    refetch,
  } = useQuery({
    queryKey: [
      'topology',
      environment,
      focusService,
      depth,
      dependencyType,
      healthStatus,
      timeWindow.from,
      timeWindow.to,
    ],
    queryFn: () =>
      apiClient.fetchTopology({
        environment,
        focusService,
        depth,
        dependencyType,
        healthStatus,
        from: timeWindow.from,
        to: timeWindow.to,
      }),
  });

  const nodes = useMemo(() => graph?.nodes ?? [], [graph?.nodes]);
  const edges = useMemo(() => graph?.edges ?? [], [graph?.edges]);

  const traceQueryParams = useMemo(() => {
    if (selectedEdge) {
      return {
        source: selectedEdge.source,
        target: selectedEdge.dependencyType === 'SERVICE' ? undefined : selectedEdge.target.split(' ')[0],
        environment: selectedEdge.environment,
      };
    }
    if (selectedNode && selectedNode.nodeType === 'SERVICE') {
      return { source: selectedNode.id, environment: selectedNode.environment };
    }
    return null;
  }, [selectedNode, selectedEdge]);

  const { data: relatedTraces = [], isLoading: tracesLoading } = useQuery({
    queryKey: ['topology', 'traces', traceQueryParams, timeWindow.from, timeWindow.to],
    queryFn: () =>
      apiClient.fetchTopologyTraces({
        source: traceQueryParams?.source,
        target: traceQueryParams?.target,
        environment: traceQueryParams?.environment,
        from: timeWindow.from,
        to: timeWindow.to,
        limit: 8,
      }),
    enabled: Boolean(traceQueryParams),
  });

  useEffect(() => {
    const el = cyContainerRef.current;
    if (!el || nodes.length === 0) {
      cyRef.current?.destroy();
      cyRef.current = null;
      return undefined;
    }

    const nodeBg = isDark ? '#181f2e' : '#ffffff';
    const textColor = isDark ? '#f1f5f9' : '#0f172a';
    const edgeLabelBg = isDark ? '#0f141e' : '#f8fafc';

    try {
      const cy = cytoscape({
        container: el,
        elements: [
          ...nodes.map((n) => ({
            data: {
              id: n.id,
              label: `${n.label}\n${n.rpm.toFixed(1)} rpm`,
              nodeType: n.nodeType,
              healthColor: HEALTH_COLOR[n.health] ?? '#64748b',
              shape: n.nodeType === 'SERVICE' ? 'round-rectangle' : 'diamond',
            },
          })),
          ...edges.map((e) => ({
            data: {
              id: e.id,
              source: e.source,
              target: e.target,
              label: `${e.p95LatencyMs.toFixed(0)}ms · ${e.errorRate.toFixed(1)}%`,
              healthColor: HEALTH_COLOR[e.health] ?? '#64748b',
              lineStyle: e.dependencyType === 'SERVICE' ? 'solid' : 'dashed',
            },
          })),
        ],
        style: [
          {
            selector: 'node',
            style: {
              'background-color': nodeBg,
              'border-color': 'data(healthColor)',
              'border-width': 2.5,
              label: 'data(label)',
              color: textColor,
              'font-size': 11,
              'font-weight': 600,
              'text-valign': 'center',
              'text-halign': 'center',
              'text-wrap': 'wrap',
              width: 130,
              height: 52,
              shape: 'data(shape)' as unknown as cytoscape.Css.Node['shape'],
            },
          },
          {
            selector: 'node:selected',
            style: {
              'border-width': 4,
              'border-color': '#6366f1',
            },
          },
          {
            selector: 'edge',
            style: {
              width: 2.2,
              'line-color': 'data(healthColor)',
              'target-arrow-color': 'data(healthColor)',
              'target-arrow-shape': 'triangle',
              'curve-style': 'bezier',
              'line-style': 'data(lineStyle)' as unknown as cytoscape.Css.Edge['line-style'],
              label: 'data(label)',
              'font-size': 10,
              color: textColor,
              'text-background-color': edgeLabelBg,
              'text-background-opacity': 0.85,
              'text-background-padding': '2px',
            },
          },
          {
            selector: 'edge:selected',
            style: {
              width: 3.5,
              'line-color': '#6366f1',
              'target-arrow-color': '#6366f1',
            },
          },
        ],
        layout: {
          name: 'breadthfirst',
          directed: true,
          padding: 28,
          spacingFactor: 1.35,
        },
      });

      cy.on('tap', 'node', (evt) => {
        const id = evt.target.id();
        const found = nodes.find((n) => n.id === id) ?? null;
        setSelectedNode(found);
        setSelectedEdge(null);
      });

      cy.on('tap', 'edge', (evt) => {
        const id = evt.target.id();
        const found = edges.find((e) => e.id === id) ?? null;
        setSelectedEdge(found);
        setSelectedNode(null);
      });

      cyRef.current = cy;
      return () => {
        cy.destroy();
        cyRef.current = null;
      };
    } catch {
      return undefined;
    }
  }, [nodes, edges, isDark]);

  const unhealthyCount = nodes.filter((n) => n.health === 'ERROR' || n.health === 'DEGRADED').length;
  const apiError = error as unknown as ApiErrorPayload | null;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Service Topology"
        subtitle="Telemetry-derived service, database, cache, and external dependency map"
        badge={
          graph?.sampling ? (
            <Tooltip title={`${graph.healthThresholds} · ${graph.sampling.metricSource}`}>
              <Tag color="geekblue" data-testid="topology-sampling-badge">
                Tail-Sampled Topology ({graph.sampling.resolutionUsed})
              </Tag>
            </Tooltip>
          ) : undefined
        }
        actions={
          <>
            <Segmented<TimeRangeKey>
              options={['15m', '1h', '6h', '24h', '7d']}
              value={range}
              onChange={setRange}
            />
            <Button
              icon={<ExpandOutlined />}
              onClick={() => cyRef.current?.fit(undefined, 28)}
            >
              Fit Graph
            </Button>
            <Button
              icon={<ReloadOutlined />}
              loading={isFetching}
              onClick={() => {
                setRefreshTick((t) => t + 1);
                refetch();
              }}
            >
              Refresh
            </Button>
          </>
        }
        filters={
          <>
            <Select
              allowClear
              placeholder="All environments"
              style={{ width: 160 }}
              value={environment}
              onChange={setEnvironment}
              options={environments.map((e) => ({ label: e.name, value: e.name }))}
            />
            <Select
              allowClear
              showSearch
              placeholder="Focus on service"
              style={{ width: 200 }}
              value={focusService}
              onChange={setFocusService}
              options={nodes
                .filter((n) => n.nodeType === 'SERVICE')
                .map((n) => ({ label: n.label, value: n.id }))}
            />
            <Segmented<number>
              aria-label="Topology depth"
              value={depth}
              onChange={(v) => setDepth(v)}
              options={[
                { label: 'Full Map', value: 0 },
                { label: '1 Hop', value: 1 },
                { label: '2 Hops', value: 2 },
              ]}
            />
            <Select
              allowClear
              placeholder="Dependency type"
              style={{ width: 160 }}
              value={dependencyType}
              onChange={setDependencyType}
              options={[
                { label: 'Service', value: 'SERVICE' },
                { label: 'Database', value: 'DATABASE' },
                { label: 'Cache', value: 'CACHE' },
                { label: 'Messaging', value: 'MESSAGING' },
                { label: 'External', value: 'EXTERNAL' },
              ]}
            />
            <Select
              allowClear
              placeholder="Health"
              style={{ width: 140 }}
              value={healthStatus}
              onChange={setHealthStatus}
              options={[
                { label: 'Healthy', value: 'HEALTHY' },
                { label: 'Degraded', value: 'DEGRADED' },
                { label: 'Error', value: 'ERROR' },
              ]}
            />
          </>
        }
      />

      <Row gutter={[16, 16]}>
        <Col xs={24} sm={8}>
          <MetricCard label="Nodes" value={nodes.length} tone="accent" prefix={<ApartmentOutlined />} />
        </Col>
        <Col xs={24} sm={8}>
          <MetricCard label="Dependencies" value={edges.length} tone="neutral" prefix={<BranchesOutlined />} />
        </Col>
        <Col xs={24} sm={8}>
          <MetricCard
            label="Degraded / Error Nodes"
            value={unhealthyCount}
            tone={unhealthyCount > 0 ? 'danger' : 'success'}
            prefix={<WarningOutlined />}
          />
        </Col>
      </Row>

      {apiError && (
        <Alert
          type="error"
          showIcon
          message="Failed to load topology"
          description={apiError.message || 'Unable to query topology edges.'}
          action={<Button size="small" onClick={() => refetch()}>Retry</Button>}
        />
      )}

      <Row gutter={[16, 16]} align="top">
        <Col xs={24} lg={16}>
          <Card size="small" title="Dependency Graph (Cytoscape.js)">
            <div style={{ position: 'relative', width: '100%', height: 460 }}>
              <div
                ref={cyContainerRef}
                data-testid="topology-graph-canvas"
                style={{
                  width: '100%',
                  height: 460,
                  background: 'var(--pt-bg-subtle)',
                  borderRadius: 8,
                  border: '1px solid var(--pt-border)',
                  visibility: isLoading || nodes.length === 0 ? 'hidden' : 'visible',
                }}
              />
              {isLoading && (
                <div
                  style={{
                    position: 'absolute',
                    inset: 0,
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                    background: 'var(--pt-bg-subtle)',
                    borderRadius: 8,
                  }}
                >
                  <Spin size="large" />
                </div>
              )}
              {!isLoading && nodes.length === 0 && (
                <div
                  style={{
                    position: 'absolute',
                    inset: 0,
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                    background: 'var(--pt-bg-subtle)',
                    borderRadius: 8,
                  }}
                >
                  <Empty description="No topology nodes or edges discovered for the selected window." />
                </div>
              )}
            </div>
          </Card>
        </Col>

        <Col xs={24} lg={8}>
          <Card size="small" title="Node & Edge Inspector">
            {!selectedNode && !selectedEdge ? (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                <Typography.Text type="secondary">
                  Click any node or edge in the graph (or select from the list below) to inspect metrics and traces.
                </Typography.Text>
                <Select
                  placeholder="Quick select node"
                  style={{ width: '100%' }}
                  onChange={(id: string) => {
                    setSelectedNode(nodes.find((n) => n.id === id) ?? null);
                    setSelectedEdge(null);
                  }}
                  options={nodes.map((n) => ({ label: `${n.label} (${n.nodeType})`, value: n.id }))}
                />
              </Space>
            ) : selectedNode ? (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                <Space>
                  <Typography.Title level={5} style={{ margin: 0 }}>{selectedNode.label}</Typography.Title>
                  <Tag>{selectedNode.nodeType}</Tag>
                  <StatusBadge status={selectedNode.health as StatusKind} />
                </Space>
                <Descriptions size="small" column={1} bordered>
                  <Descriptions.Item label="Environment">{selectedNode.environment}</Descriptions.Item>
                  <Descriptions.Item label="Throughput">{selectedNode.rpm.toFixed(2)} RPM ({selectedNode.requestCount} reqs)</Descriptions.Item>
                  <Descriptions.Item label="P95 / Avg">{selectedNode.p95LatencyMs.toFixed(2)} ms / {selectedNode.avgLatencyMs.toFixed(2)} ms</Descriptions.Item>
                  <Descriptions.Item label="Error Rate">{selectedNode.errorRate.toFixed(2)}% ({selectedNode.errorCount} err)</Descriptions.Item>
                </Descriptions>
                <Typography.Text strong>Outgoing Dependencies ({edges.filter((e) => e.source === selectedNode.id).length})</Typography.Text>
                <Space wrap>
                  {edges.filter((e) => e.source === selectedNode.id).map((e) => (
                    <Button key={e.id} size="small" onClick={() => { setSelectedEdge(e); setSelectedNode(null); }}>
                      → {e.target}
                    </Button>
                  ))}
                </Space>
              </Space>
            ) : selectedEdge ? (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                <Space wrap>
                  <Typography.Text strong>{selectedEdge.source} → {selectedEdge.target}</Typography.Text>
                  <Tag color="blue">{selectedEdge.dependencyType}</Tag>
                  <StatusBadge status={selectedEdge.health as StatusKind} />
                </Space>
                <Descriptions size="small" column={1} bordered>
                  <Descriptions.Item label="Protocol">{selectedEdge.protocol}</Descriptions.Item>
                  <Descriptions.Item label="Throughput">{selectedEdge.rpm.toFixed(2)} RPM ({selectedEdge.requestCount} calls)</Descriptions.Item>
                  <Descriptions.Item label="P95 / Avg">{selectedEdge.p95LatencyMs.toFixed(2)} ms / {selectedEdge.avgLatencyMs.toFixed(2)} ms</Descriptions.Item>
                  <Descriptions.Item label="Error Rate">{selectedEdge.errorRate.toFixed(2)}%</Descriptions.Item>
                </Descriptions>
              </Space>
            ) : null}

            {traceQueryParams && (
              <div style={{ marginTop: 16 }}>
                <Typography.Text strong style={{ display: 'block', marginBottom: 8 }}>
                  Related Traces
                </Typography.Text>
                <Table<TraceSummaryItem>
                  size="small"
                  rowKey="traceId"
                  loading={tracesLoading}
                  dataSource={relatedTraces}
                  pagination={false}
                  scroll={{ x: 'max-content' }}
                  columns={[
                    {
                      title: 'Trace',
                      dataIndex: 'traceId',
                      render: (tid: string) => (
                        <Button
                          type="link"
                          size="small"
                          style={{ padding: 0, fontFamily: 'monospace' }}
                          onClick={() => navigate(`/traces?traceId=${encodeURIComponent(tid)}`)}
                        >
                          {tid.slice(0, 12)}…
                        </Button>
                      ),
                    },
                    { title: 'Operation', dataIndex: 'rootSpanName' },
                    { title: 'Duration', dataIndex: 'durationMs', render: (d: number) => `${d.toFixed(1)} ms` },
                  ]}
                />
              </div>
            )}
          </Card>
        </Col>
      </Row>
    </Space>
  );
};
