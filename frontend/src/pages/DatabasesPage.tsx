import React, { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Empty,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Row,
  Select,
  Space,
  Spin,
  Switch,
  Table,
  Tabs,
  Tag,
  Typography,
  message,
} from 'antd';
import {
  ApiOutlined,
  DatabaseOutlined,
  DeleteOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import {
  apiClient,
  type ApiErrorPayload,
  type CreateDbTargetPayload,
  type DbEngine,
  type DbTargetItem,
} from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';

const ENGINE_OPTIONS: { label: string; value: DbEngine; defaultPort: number }[] = [
  { label: 'PostgreSQL', value: 'POSTGRESQL', defaultPort: 5432 },
  { label: 'MySQL', value: 'MYSQL', defaultPort: 3306 },
  { label: 'MariaDB', value: 'MARIADB', defaultPort: 3306 },
  { label: 'Redis', value: 'REDIS', defaultPort: 6379 },
  { label: 'Oracle Database', value: 'ORACLE', defaultPort: 1521 },
  { label: 'Microsoft SQL Server', value: 'SQLSERVER', defaultPort: 1433 },
  { label: 'MongoDB', value: 'MONGODB', defaultPort: 27017 },
];

export const DatabasesPage: React.FC = () => {
  const navigate = useNavigate();
  const qc = useQueryClient();
  const [modalOpen, setModalOpen] = useState(false);
  const [selectedTargetId, setSelectedTargetId] = useState<string | null>(null);
  const [form] = Form.useForm<CreateDbTargetPayload>();

  const targetsQuery = useQuery({
    queryKey: ['dbm', 'targets'],
    queryFn: apiClient.listDbTargets,
  });

  const targets = targetsQuery.data ?? [];
  const activeTarget: DbTargetItem | null = useMemo(
    () => targets.find((t) => t.id === selectedTargetId) ?? targets[0] ?? null,
    [targets, selectedTargetId],
  );

  const overviewQuery = useQuery({
    queryKey: ['dbm', 'overview', activeTarget?.id],
    queryFn: () => apiClient.getDbOverview(activeTarget!.id, { engine: activeTarget!.engine }),
    enabled: Boolean(activeTarget),
  });

  const queriesQuery = useQuery({
    queryKey: ['dbm', 'queries', activeTarget?.id],
    queryFn: () => apiClient.getDbQueries(activeTarget!.id, { limit: 25 }),
    enabled: Boolean(activeTarget),
  });

  const sessionsQuery = useQuery({
    queryKey: ['dbm', 'sessions', activeTarget?.id],
    queryFn: () => apiClient.getDbSessions(activeTarget!.id, { limit: 50 }),
    enabled: Boolean(activeTarget),
  });

  const locksAndWaitsQuery = useQuery({
    queryKey: ['dbm', 'locks-and-waits', activeTarget?.id],
    queryFn: () => apiClient.getDbLocksAndWaits(activeTarget!.id),
    enabled: Boolean(activeTarget),
  });

  const [traceLinkQuery, setTraceLinkQuery] = useState<{ queryId: string; normalizedSql: string } | null>(null);
  const traceLinksQuery = useQuery({
    queryKey: ['dbm', 'trace-links', activeTarget?.id, traceLinkQuery?.queryId],
    queryFn: () =>
      apiClient.getDbTraceLinks(activeTarget!.id, {
        queryId: traceLinkQuery?.queryId,
        normalizedSql: traceLinkQuery?.normalizedSql,
      }),
    enabled: Boolean(activeTarget && traceLinkQuery),
  });

  const [explainSql, setExplainSql] = useState('SELECT 1');
  const [explainResult, setExplainResult] = useState<string | null>(null);
  const toggleExplainOptInMutation = useMutation({
    mutationFn: (enabled: boolean) => apiClient.setDbExplainOptIn(activeTarget!.id, enabled),
    onSuccess: (res) => {
      message.success(`Safe EXPLAIN ${res.explainOptIn ? 'enabled' : 'disabled'} for ${activeTarget?.displayName}`);
      qc.invalidateQueries({ queryKey: ['dbm', 'locks-and-waits', activeTarget?.id] });
    },
    onError: (err: Error) => message.error(err.message || 'Failed to toggle Safe EXPLAIN'),
  });
  const runExplainMutation = useMutation({
    mutationFn: () => apiClient.runDbSafeExplain(activeTarget!.id, explainSql),
    onSuccess: (res) => {
      setExplainResult(res.explainPlan);
      message.success(`Safe EXPLAIN completed in ${res.elapsedMs}ms`);
    },
    onError: (err: Error) => message.error(err.message || 'Safe EXPLAIN failed'),
  });

  const createMutation = useMutation({
    mutationFn: apiClient.createDbTarget,
    onSuccess: (created) => {
      message.success(`Registered ${created.displayName}`);
      setModalOpen(false);
      form.resetFields();
      setSelectedTargetId(created.id);
      void qc.invalidateQueries({ queryKey: ['dbm', 'targets'] });
    },
    onError: (err: ApiErrorPayload) => message.error(err.message),
  });

  const toggleMutation = useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) =>
      apiClient.updateDbTarget(id, { enabled }),
    onSuccess: () => void qc.invalidateQueries({ queryKey: ['dbm', 'targets'] }),
  });

  const deleteMutation = useMutation({
    mutationFn: apiClient.deleteDbTarget,
    onSuccess: () => {
      message.success('Database target removed');
      setSelectedTargetId(null);
      void qc.invalidateQueries({ queryKey: ['dbm', 'targets'] });
    },
  });

  const testMutation = useMutation({
    mutationFn: apiClient.testDbTarget,
    onSuccess: (res) => {
      if (res.connected) {
        message.success(`${res.message} (${res.latencyMs} ms)`);
      } else {
        message.error(`Connection failed: ${res.message}`);
      }
    },
  });

  const scrapeMutation = useMutation({
    mutationFn: apiClient.scrapeDbTargetNow,
    onSuccess: (res) => {
      message.info(`Scrape finished: ${res.lastScrapeStatus}`);
      void qc.invalidateQueries({ queryKey: ['dbm'] });
    },
  });

  const latest = overviewQuery.data?.latestMetrics ?? {};
  const connSeries = useMemo(() => {
    const pts = (overviewQuery.data?.timeseries ?? []).filter(
      (p) => p.metricName === 'db.connections.active',
    );
    return {
      timestamps: pts.map((p) => Math.floor(new Date(p.timestamp).getTime() / 1000)),
      values: pts.map((p) => p.value),
    };
  }, [overviewQuery.data]);

  const hitRatioSeries = useMemo(() => {
    const pts = (overviewQuery.data?.timeseries ?? []).filter(
      (p) => p.metricName === 'db.cache.hit_ratio_pct',
    );
    return {
      timestamps: pts.map((p) => Math.floor(new Date(p.timestamp).getTime() / 1000)),
      values: pts.map((p) => p.value),
    };
  }, [overviewQuery.data]);

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Independent Database Monitoring"
        subtitle="Out-of-band PostgreSQL, MySQL, MariaDB, and Redis health, normalized top SQL, active/blocked sessions, and lock chains."
        badge={<Tag color="purple">Phase 9 M2</Tag>}
        actions={
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => void qc.invalidateQueries({ queryKey: ['dbm'] })}>
              Refresh
            </Button>
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={() => {
                form.setFieldsValue({ engine: 'POSTGRESQL', port: 5432, scrapeIntervalSec: 15, enabled: true });
                setModalOpen(true);
              }}
            >
              Add Database Target
            </Button>
          </Space>
        }
      />

      {targetsQuery.error && (
        <Alert
          type="error"
          showIcon
          message="Failed to load database targets"
          description={(targetsQuery.error as unknown as ApiErrorPayload)?.message || 'Unable to fetch DBM targets.'}
        />
      )}

      <Card title={`Registered Database Targets (${targets.length})`}>
        {targetsQuery.isLoading ? (
          <div style={{ textAlign: 'center', padding: 32 }}>
            <Spin />
          </div>
        ) : targets.length === 0 ? (
          <Empty description="No database targets registered yet. Click 'Add Database Target' to monitor PostgreSQL, MySQL/MariaDB, or Redis." />
        ) : (
          <Table<DbTargetItem>
            rowKey="id"
            dataSource={targets}
            pagination={false}
            onRow={(r) => ({
              onClick: () => setSelectedTargetId(r.id),
              style: {
                cursor: 'pointer',
                background: activeTarget?.id === r.id ? 'rgba(99, 102, 241, 0.08)' : undefined,
              },
            })}
            columns={[
              {
                title: 'Target',
                render: (_, r) => (
                  <Space>
                    <DatabaseOutlined />
                    <Typography.Text strong>{r.displayName}</Typography.Text>
                    <Tag color="blue">{r.engine}</Tag>
                  </Space>
                ),
              },
              {
                title: 'Endpoint (Masked)',
                dataIndex: 'targetMasked',
                render: (v: string) => <code>{v}</code>,
              },
              {
                title: 'Scrape Status',
                render: (_, r) => (
                  <Space direction="vertical" size={2}>
                    <Tag color={r.lastScrapeStatus === 'OK' ? 'green' : r.lastScrapeStatus === 'ERROR' ? 'red' : 'default'}>
                      {r.lastScrapeStatus}
                    </Tag>
                    {r.lastScrapeError && (
                      <Typography.Text type="danger" style={{ fontSize: 11 }}>
                        {r.lastScrapeError}
                      </Typography.Text>
                    )}
                  </Space>
                ),
              },
              {
                title: 'Enabled',
                render: (_, r) => (
                  <Switch
                    checked={r.enabled}
                    onClick={(_, e) => e.stopPropagation()}
                    onChange={(checked) => toggleMutation.mutate({ id: r.id, enabled: checked })}
                  />
                ),
              },
              {
                title: 'Actions',
                render: (_, r) => (
                  <Space onClick={(e) => e.stopPropagation()}>
                    <Button size="small" icon={<ApiOutlined />} onClick={() => testMutation.mutate(r.id)}>
                      Test
                    </Button>
                    <Button size="small" icon={<PlayCircleOutlined />} onClick={() => scrapeMutation.mutate(r.id)}>
                      Scrape
                    </Button>
                    <Popconfirm title="Delete database target?" onConfirm={() => deleteMutation.mutate(r.id)}>
                      <Button size="small" danger icon={<DeleteOutlined />} />
                    </Popconfirm>
                  </Space>
                ),
              },
            ]}
          />
        )}
      </Card>

      {activeTarget && (
        <>
          {activeTarget.permissionWarnings && (
            <Alert
              type="warning"
              showIcon
              message="Insufficient Database Permissions (Partial Metrics)"
              description={activeTarget.permissionWarnings}
            />
          )}
          <Row gutter={[16, 16]}>
            <Col xs={12} md={6}>
              <MetricCard
                label={
                  activeTarget.engine === 'ORACLE'
                    ? 'Active Sessions'
                    : activeTarget.engine === 'MONGODB'
                      ? 'Current Connections'
                      : 'Active Connections'
                }
                value={
                  activeTarget.engine === 'ORACLE'
                    ? (latest['active_sessions'] ?? null)
                    : activeTarget.engine === 'SQLSERVER'
                      ? (latest['active_connections'] ?? null)
                      : activeTarget.engine === 'MONGODB'
                        ? (latest['connections_current'] ?? null)
                        : (latest['db.connections.active'] ?? null)
                }
                decimals={0}
                tone="accent"
              />
            </Col>
            <Col xs={12} md={6}>
              <MetricCard
                label={
                  activeTarget.engine === 'ORACLE'
                    ? 'Session Utilization'
                    : activeTarget.engine === 'SQLSERVER'
                      ? 'I/O Latency'
                      : activeTarget.engine === 'MONGODB'
                        ? 'WiredTiger Cache Used'
                        : 'Cache Hit Ratio'
                }
                value={
                  activeTarget.engine === 'ORACLE'
                    ? (latest['session_utilization_pct'] ?? null)
                    : activeTarget.engine === 'SQLSERVER'
                      ? (latest['io_latency_ms'] ?? null)
                      : activeTarget.engine === 'MONGODB'
                        ? (latest['wt_cache_used_pct'] ?? null)
                        : (latest['db.cache.hit_ratio_pct'] ?? null)
                }
                decimals={1}
                suffix={activeTarget.engine === 'SQLSERVER' ? 'ms' : '%'}
                tone="success"
              />
            </Col>
            <Col xs={12} md={6}>
              <MetricCard
                label={
                  activeTarget.engine === 'REDIS'
                    ? 'Ops / sec'
                    : activeTarget.engine === 'ORACLE'
                      ? 'Tablespace Used'
                      : activeTarget.engine === 'SQLSERVER'
                        ? 'Wait Time (ms)'
                        : activeTarget.engine === 'MONGODB'
                          ? 'Query Operations'
                          : 'Active Sessions'
                }
                value={
                  activeTarget.engine === 'REDIS'
                    ? (latest['redis.ops_per_sec'] ?? null)
                    : activeTarget.engine === 'ORACLE'
                      ? (latest['tablespace_used_pct'] ?? null)
                      : activeTarget.engine === 'SQLSERVER'
                        ? (latest['wait_time_ms'] ?? null)
                        : activeTarget.engine === 'MONGODB'
                          ? (latest['op_query'] ?? null)
                          : (latest['db.sessions.active'] ?? null)
                }
                decimals={activeTarget.engine === 'ORACLE' ? 1 : 0}
                suffix={activeTarget.engine === 'ORACLE' ? '%' : undefined}
              />
            </Col>
            <Col xs={12} md={6}>
              <MetricCard
                label={
                  activeTarget.engine === 'REDIS'
                    ? 'Used Memory (MB)'
                    : activeTarget.engine === 'SQLSERVER'
                      ? 'Blocked Requests'
                      : activeTarget.engine === 'MONGODB'
                        ? 'Replication Lag (s)'
                        : 'Blocked Sessions'
                }
                value={
                  activeTarget.engine === 'REDIS'
                    ? (latest['redis.used_memory_bytes'] !== undefined
                        ? Number((latest['redis.used_memory_bytes'] / (1024 * 1024)).toFixed(2))
                        : null)
                    : activeTarget.engine === 'ORACLE'
                      ? (latest['blocking_sessions'] ?? null)
                      : activeTarget.engine === 'SQLSERVER'
                        ? (latest['blocked_requests'] ?? null)
                        : activeTarget.engine === 'MONGODB'
                          ? (latest['replication_lag_sec'] ?? null)
                          : (latest['db.sessions.blocked'] ?? null)
                }
                decimals={activeTarget.engine === 'REDIS' ? 2 : 0}
                tone={
                  activeTarget.engine !== 'REDIS' && (latest['db.sessions.blocked'] ?? 0) > 0
                    ? 'danger'
                    : 'neutral'
                }
              />
            </Col>
          </Row>

          {activeTarget.engine === 'POSTGRESQL' && latest['db.pg_stat_statements.available'] === 0 && (
            <Alert
              type="warning"
              showIcon
              message="pg_stat_statements is not enabled on this PostgreSQL target"
              description="Top normalized SQL statistics require the pg_stat_statements extension and pg_monitor privileges. Active/blocked sessions and database health metrics continue to be collected."
            />
          )}

          <Card title={`Telemetry: ${activeTarget.displayName} (${activeTarget.engine})`}>
            <Tabs
              items={[
                {
                  key: 'overview',
                  label: 'Health Charts',
                  children: (
                    <Row gutter={[16, 16]}>
                      <Col xs={24} lg={12}>
                        {connSeries.timestamps.length > 0 ? (
                          <UPlotTimeSeriesChart
                            title="Active Connections"
                            timestamps={connSeries.timestamps}
                            series={[{ label: 'Connections', stroke: '#6366f1', values: connSeries.values }]}
                          />
                        ) : (
                          <Empty description="No connection series collected yet." />
                        )}
                      </Col>
                      <Col xs={24} lg={12}>
                        {hitRatioSeries.timestamps.length > 0 ? (
                          <UPlotTimeSeriesChart
                            title="Cache Hit Ratio (%)"
                            timestamps={hitRatioSeries.timestamps}
                            unit="%"
                            series={[{ label: 'Hit Ratio %', stroke: '#10b981', values: hitRatioSeries.values }]}
                          />
                        ) : (
                          <Empty description="No cache hit series collected yet." />
                        )}
                      </Col>
                    </Row>
                  ),
                },
                {
                  key: 'queries',
                  label: activeTarget.engine === 'REDIS'
                    ? `Redis Slowlog (${(queriesQuery.data ?? []).length})`
                    : `Top Normalized SQL (${(queriesQuery.data ?? []).length})`,
                  children: (
                    <Table
                      rowKey="queryId"
                      loading={queriesQuery.isLoading}
                      dataSource={queriesQuery.data ?? []}
                      pagination={{ pageSize: 10 }}
                      columns={[
                        { title: 'Query ID', dataIndex: 'queryId', width: 130, render: (v: string) => <code>{v}</code> },
                        { title: 'Normalized Query / Command', dataIndex: 'normalizedSql', ellipsis: true },
                        { title: 'Calls', dataIndex: 'totalCalls', width: 90 },
                        { title: 'Total (ms)', dataIndex: 'totalTimeMs', width: 110, render: (v: number) => v.toFixed(2) },
                        { title: 'Mean (ms)', dataIndex: 'meanTimeMs', width: 110, render: (v: number) => v.toFixed(2) },
                        { title: 'Rows', dataIndex: 'totalRows', width: 90 },
                        {
                          title: 'Traces',
                          key: 'traces',
                          width: 110,
                          render: (_: unknown, row: { queryId: string; normalizedSql: string }) => (
                            <Button
                              size="small"
                              onClick={() => setTraceLinkQuery({ queryId: row.queryId, normalizedSql: row.normalizedSql })}
                            >
                              Trace Links
                            </Button>
                          ),
                        },
                      ]}
                    />
                  ),
                },
                {
                  key: 'sessions',
                  label: `Sessions & Locks (${(sessionsQuery.data ?? []).length})`,
                  children: (
                    <Table
                      rowKey={(r) => `${r.pid}-${r.timestamp}`}
                      loading={sessionsQuery.isLoading}
                      dataSource={sessionsQuery.data ?? []}
                      pagination={{ pageSize: 12 }}
                      columns={[
                        { title: 'PID', dataIndex: 'pid', width: 80 },
                        { title: 'User', dataIndex: 'username', width: 110 },
                        {
                          title: 'State',
                          dataIndex: 'state',
                          width: 110,
                          render: (s: string) => <Tag color={s === 'active' ? 'blue' : 'default'}>{s || 'unknown'}</Tag>,
                        },
                        { title: 'Wait Event', dataIndex: 'waitEvent', width: 130 },
                        {
                          title: 'Blocking PID',
                          dataIndex: 'blockingPid',
                          width: 110,
                          render: (b: string) => (b ? <Tag color="red">{b}</Tag> : '—'),
                        },
                        { title: 'Duration (ms)', dataIndex: 'durationMs', width: 115, render: (v: number) => v.toFixed(1) },
                        { title: 'Normalized SQL', dataIndex: 'normalizedSql', ellipsis: true },
                        {
                          title: 'Trace',
                          dataIndex: 'traceId',
                          width: 110,
                          render: (tid: string) =>
                            tid ? (
                              <Button size="small" onClick={() => navigate(`/traces?traceId=${tid}`)}>
                                Trace
                              </Button>
                            ) : (
                              '—'
                            ),
                        },
                      ]}
                    />
                  ),
                },
                {
                  key: 'locks-waits',
                  label: `Wait States & Lock Chains (${locksAndWaitsQuery.data?.blockedSessionCount ?? 0} blocked)`,
                  children: (
                    <Space direction="vertical" size={16} style={{ width: '100%' }}>
                      {locksAndWaitsQuery.data?.capabilityNote && (
                        <Alert
                          type="info"
                          showIcon
                          message="Engine Capability Boundary"
                          description={locksAndWaitsQuery.data.capabilityNote}
                        />
                      )}
                      {!locksAndWaitsQuery.data?.capabilityNote && (
                        <>
                          <Row gutter={16}>
                            <Col span={8}>
                              <MetricCard
                                label="Root Blockers"
                                value={locksAndWaitsQuery.data?.rootBlockerCount ?? 0}
                              />
                            </Col>
                            <Col span={8}>
                              <MetricCard
                                label="Blocked Sessions"
                                value={locksAndWaitsQuery.data?.blockedSessionCount ?? 0}
                              />
                            </Col>
                            <Col span={8}>
                              <MetricCard
                                label="Blocking Edges"
                                value={locksAndWaitsQuery.data?.edges.length ?? 0}
                              />
                            </Col>
                          </Row>
                          <Card size="small" title="Normalized Wait-State Breakdown">
                            <Table
                              rowKey="waitEvent"
                              size="small"
                              pagination={false}
                              dataSource={locksAndWaitsQuery.data?.waitStates ?? []}
                              columns={[
                                { title: 'Wait Event', dataIndex: 'waitEvent' },
                                {
                                  title: 'Category',
                                  dataIndex: 'waitCategory',
                                  render: (c: string) => <Tag color={c === 'LOCK' ? 'red' : 'blue'}>{c}</Tag>,
                                },
                                { title: 'Sessions', dataIndex: 'sessionCount' },
                                { title: 'Blocked', dataIndex: 'blockedCount' },
                                { title: 'Total (ms)', dataIndex: 'totalDurationMs', render: (v: number) => v.toFixed(1) },
                                { title: 'Max (ms)', dataIndex: 'maxDurationMs', render: (v: number) => v.toFixed(1) },
                              ]}
                            />
                          </Card>
                          <Card size="small" title="Blocking-Session Chain">
                            <Table
                              rowKey={(e) => `${e.blockerPid}-${e.blockedPid}`}
                              size="small"
                              pagination={false}
                              dataSource={locksAndWaitsQuery.data?.edges ?? []}
                              locale={{ emptyText: 'No active blocking chains in selected window.' }}
                              columns={[
                                {
                                  title: 'Root / Blocker PID',
                                  dataIndex: 'blockerPid',
                                  render: (p: string) => <Tag color="red">PID {p}</Tag>,
                                },
                                {
                                  title: 'Blocked PID',
                                  dataIndex: 'blockedPid',
                                  render: (p: string) => <Tag color="orange">PID {p}</Tag>,
                                },
                                { title: 'Wait Event', dataIndex: 'waitEvent' },
                              ]}
                            />
                          </Card>
                        </>
                      )}
                    </Space>
                  ),
                },
                {
                  key: 'safe-explain',
                  label: 'Safe EXPLAIN (Opt-In)',
                  children: (
                    <Space direction="vertical" size={16} style={{ width: '100%' }}>
                      <Alert
                        type="warning"
                        showIcon
                        message="Audited Read-Only EXPLAIN"
                        description="Only single SELECT statements are permitted. EXPLAIN ANALYZE, DML, DDL, and multi-statement SQL are strictly blocked and all executions are recorded in the Audit Log."
                      />
                      <Space>
                        <Typography.Text strong>Target Opt-In:</Typography.Text>
                        <Switch
                          checked={Boolean(locksAndWaitsQuery.data?.explainOptIn)}
                          loading={toggleExplainOptInMutation.isPending}
                          disabled={activeTarget.engine === 'REDIS' || activeTarget.engine === 'MONGODB'}
                          onChange={(checked) => toggleExplainOptInMutation.mutate(checked)}
                        />
                        <Typography.Text type="secondary">
                          {locksAndWaitsQuery.data?.explainOptIn ? 'Enabled for this target' : 'Disabled by default'}
                        </Typography.Text>
                      </Space>
                      <Input.TextArea
                        rows={4}
                        value={explainSql}
                        onChange={(e) => setExplainSql(e.target.value)}
                        placeholder="SELECT id, name FROM orders WHERE status = 'OPEN' LIMIT 20"
                        style={{ fontFamily: 'monospace', fontSize: 12 }}
                      />
                      <Button
                        type="primary"
                        loading={runExplainMutation.isPending}
                        disabled={!locksAndWaitsQuery.data?.explainOptIn || !explainSql.trim()}
                        onClick={() => runExplainMutation.mutate()}
                      >
                        Run Safe EXPLAIN
                      </Button>
                      {explainResult && (
                        <Card size="small" title="Execution Plan">
                          <pre style={{ maxHeight: 320, overflow: 'auto', margin: 0, fontSize: 12 }}>
                            {explainResult}
                          </pre>
                        </Card>
                      )}
                    </Space>
                  ),
                },
              ]}
            />
          </Card>
        </>
      )}

      <Modal
        title={traceLinkQuery ? `Correlated Traces — ${traceLinkQuery.queryId}` : 'Correlated Traces'}
        open={Boolean(traceLinkQuery)}
        onCancel={() => setTraceLinkQuery(null)}
        footer={null}
        width={760}
      >
        <Table
          rowKey={(r) => `${r.traceId}-${r.spanId}`}
          loading={traceLinksQuery.isLoading}
          dataSource={traceLinksQuery.data?.traces ?? []}
          pagination={{ pageSize: 8 }}
          locale={{ emptyText: 'No correlated trace spans found in this time window.' }}
          columns={[
            {
              title: 'Trace ID',
              dataIndex: 'traceId',
              render: (tid: string) => (
                <Button type="link" size="small" onClick={() => navigate(`/traces?traceId=${tid}`)}>
                  {tid.slice(0, 16)}...
                </Button>
              ),
            },
            { title: 'Service', dataIndex: 'serviceName' },
            {
              title: 'Correlation',
              dataIndex: 'correlationType',
              render: (c: string) => (
                <Tag color={c === 'EXACT_TRACE_ID' ? 'green' : 'gold'}>{c}</Tag>
              ),
            },
            { title: 'Duration (ms)', dataIndex: 'durationMs', render: (v: number) => v.toFixed(2) },
          ]}
        />
      </Modal>

      <Modal
        title="Register Database Target"
        open={modalOpen}
        onCancel={() => setModalOpen(false)}
        onOk={() => form.submit()}
        confirmLoading={createMutation.isPending}
      >
        <Form
          form={form}
          layout="vertical"
          onFinish={(vals) => createMutation.mutate(vals)}
          onValuesChange={(changed) => {
            if (changed.engine) {
              const found = ENGINE_OPTIONS.find((e) => e.value === changed.engine);
              if (found) form.setFieldValue('port', found.defaultPort);
            }
          }}
        >
          <Form.Item name="engine" label="Database Engine" rules={[{ required: true }]}>
            <Select options={ENGINE_OPTIONS.map((e) => ({ label: e.label, value: e.value }))} />
          </Form.Item>
          <Form.Item name="displayName" label="Display Name" rules={[{ required: true }]}>
            <Input placeholder="orders-postgres-primary" />
          </Form.Item>
          <Row gutter={12}>
            <Col span={16}>
              <Form.Item name="host" label="Host" rules={[{ required: true }]}>
                <Input placeholder="localhost" />
              </Form.Item>
            </Col>
            <Col span={8}>
              <Form.Item name="port" label="Port" rules={[{ required: true }]}>
                <InputNumber min={1} max={65535} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="databaseName" label="Database / Service Name (e.g. FREEPDB1, master, admin)">
            <Input placeholder="apm_control" />
          </Form.Item>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="username" label="Monitoring Username">
                <Input placeholder="pulsetrace_dbm" />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="password" label="Password (AES-256-GCM Encrypted)">
                <Input.Password placeholder="••••••••" />
              </Form.Item>
            </Col>
          </Row>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="scrapeIntervalSec" label="Scrape Interval (seconds)">
                <InputNumber min={5} max={3600} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
            <Col span={6}>
              <Form.Item name="tlsEnabled" label="TLS / SSL" valuePropName="checked">
                <Switch />
              </Form.Item>
            </Col>
            <Col span={6}>
              <Form.Item name="profilingOptIn" label="Mongo Profile" valuePropName="checked">
                <Switch />
              </Form.Item>
            </Col>
          </Row>
        </Form>
      </Modal>
    </Space>
  );
};
