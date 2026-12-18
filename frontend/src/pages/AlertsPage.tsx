import React, { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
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
  Switch,
  Table,
  Tabs,
  Tag,
  Typography,
  message,
} from 'antd';
import {
  AlertOutlined,
  BellOutlined,
  CheckCircleOutlined,
  DeleteOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
  RobotOutlined,
  SendOutlined,
  StopOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import {
  AlertHistoryItem,
  AlertInstanceItem,
  AlertRuleCreatePayload,
  AlertRuleItem,
  NotificationChannelItem,
  NotificationDeliveryItem,
  apiClient,
} from '../api/client';
import { MetricCard } from '../components/MetricCard';
import { PageHeader } from '../components/PageHeader';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';

const STATE_COLOR: Record<string, string> = {
  FIRING: 'red',
  PENDING: 'orange',
  ACKNOWLEDGED: 'gold',
  SILENCED: 'purple',
  RESOLVED: 'green',
};

const SEV_COLOR: Record<string, string> = {
  CRITICAL: 'red',
  WARNING: 'orange',
  INFO: 'blue',
};

export const AlertsPage: React.FC = () => {
  const navigate = useNavigate();
  const qc = useQueryClient();

  const [ruleModalOpen, setRuleModalOpen] = useState(false);
  const [ruleForm] = Form.useForm<AlertRuleCreatePayload>();
  const [ruleType, setRuleType] = useState<'THRESHOLD' | 'BASELINE'>('THRESHOLD');

  const [channelModalOpen, setChannelModalOpen] = useState(false);
  const [channelForm] = Form.useForm();
  const [channelType, setChannelType] = useState<'WEBHOOK' | 'SLACK' | 'PAGERDUTY' | 'EMAIL' | 'ALERTMANAGER'>('WEBHOOK');

  const [silenceModalInstance, setSilenceModalInstance] = useState<AlertInstanceItem | null>(null);
  const [silenceMinutes, setSilenceMinutes] = useState(60);
  const [silenceReason, setSilenceReason] = useState('');

  const [baselineSignal, setBaselineSignal] = useState('P95_LATENCY_MS');
  const [baselineService, setBaselineService] = useState<string | undefined>();
  const [baselineMethod, setBaselineMethod] = useState<'EWMA' | 'Z_SCORE' | 'SEASONAL_HOURLY'>('EWMA');

  const { data: signals = [] } = useQuery({
    queryKey: ['alert-signals'],
    queryFn: apiClient.fetchAlertSignals,
  });

  const { data: rules = [], isLoading: rulesLoading } = useQuery({
    queryKey: ['alert-rules'],
    queryFn: apiClient.listAlertRules,
  });

  const { data: instances = [], isLoading: instancesLoading } = useQuery({
    queryKey: ['alert-instances'],
    queryFn: () => apiClient.listAlertInstances(),
  });

  const { data: history = [] } = useQuery({
    queryKey: ['alert-history'],
    queryFn: () => apiClient.listAlertHistory(),
  });

  const { data: channels = [] } = useQuery({
    queryKey: ['notification-channels'],
    queryFn: apiClient.listNotificationChannels,
  });

  const { data: deliveries = [] } = useQuery({
    queryKey: ['notification-deliveries'],
    queryFn: apiClient.listNotificationDeliveries,
  });

  const { data: environments = [] } = useQuery({
    queryKey: ['environments'],
    queryFn: apiClient.listEnvironments,
  });

  const { data: baselinePreview, refetch: refetchBaseline, isFetching: baselineFetching } = useQuery({
    queryKey: ['baseline-preview', baselineSignal, baselineService, baselineMethod],
    queryFn: () =>
      apiClient.previewBaseline({
        signal: baselineSignal,
        service: baselineService,
        method: baselineMethod,
        sensitivity: 3.0,
        windowHours: 24,
        minDataPoints: 10,
      }),
  });

  const invalidateAll = () => {
    qc.invalidateQueries({ queryKey: ['alert-rules'] });
    qc.invalidateQueries({ queryKey: ['alert-instances'] });
    qc.invalidateQueries({ queryKey: ['alert-history'] });
    qc.invalidateQueries({ queryKey: ['notification-channels'] });
    qc.invalidateQueries({ queryKey: ['notification-deliveries'] });
  };

  const createRuleMut = useMutation({
    mutationFn: apiClient.createAlertRule,
    onSuccess: () => {
      message.success('Alert rule created');
      setRuleModalOpen(false);
      ruleForm.resetFields();
      invalidateAll();
    },
    onError: (e: { message?: string }) => message.error(e.message || 'Failed to create alert rule'),
  });

  const deleteRuleMut = useMutation({
    mutationFn: apiClient.deleteAlertRule,
    onSuccess: () => {
      message.success('Alert rule deleted');
      invalidateAll();
    },
  });

  const evalRuleMut = useMutation({
    mutationFn: apiClient.evaluateAlertRule,
    onSuccess: (res) => {
      message.info(`${res.ruleName}: ${res.status} (${res.evaluationMs} ms) — ${res.message}`);
      invalidateAll();
    },
  });

  const evalAllMut = useMutation({
    mutationFn: apiClient.evaluateAllAlerts,
    onSuccess: (list) => {
      message.success(`Evaluated ${list.length} enabled alert rule(s)`);
      invalidateAll();
    },
  });

  const ackMut = useMutation({
    mutationFn: (id: string) => apiClient.acknowledgeAlertInstance(id, 'Acknowledged via console'),
    onSuccess: () => {
      message.success('Alert acknowledged');
      invalidateAll();
    },
  });

  const resolveMut = useMutation({
    mutationFn: (id: string) => apiClient.resolveAlertInstance(id, 'Resolved via console'),
    onSuccess: () => {
      message.success('Alert resolved');
      invalidateAll();
    },
  });

  const silenceMut = useMutation({
    mutationFn: (vars: { id: string; minutes: number; reason: string }) =>
      apiClient.silenceAlertInstance(vars.id, vars.minutes, vars.reason),
    onSuccess: () => {
      message.success('Alert silenced');
      setSilenceModalInstance(null);
      invalidateAll();
    },
  });

  const createChannelMut = useMutation({
    mutationFn: apiClient.createNotificationChannel,
    onSuccess: () => {
      message.success('Notification channel added');
      setChannelModalOpen(false);
      channelForm.resetFields();
      invalidateAll();
    },
    onError: (e: { message?: string }) => message.error(e.message || 'Failed to create channel'),
  });

  const testChannelMut = useMutation({
    mutationFn: apiClient.testNotificationChannel,
    onSuccess: (res) => {
      if (res.status === 'SENT') {
        message.success(`Test delivered (${res.attemptCount} attempt, HTTP ${res.httpStatus ?? 200})`);
      } else {
        message.warning(`Delivery ${res.status}: ${res.errorMessage || 'Check target'}`);
      }
    },
  });

  const deleteChannelMut = useMutation({
    mutationFn: apiClient.deleteNotificationChannel,
    onSuccess: () => {
      message.success('Notification channel deleted');
      invalidateAll();
    },
  });

  const firingCount = instances.filter((i) => i.state === 'FIRING').length;
  const ackCount = instances.filter((i) => i.state === 'ACKNOWLEDGED').length;
  const pendingOrSilenced = instances.filter((i) => i.state === 'PENDING' || i.state === 'SILENCED').length;
  const enabledRules = rules.filter((r) => r.enabled).length;

  const baselineChartData = useMemo(() => {
    const pts = baselinePreview?.series ?? [];
    if (pts.length === 0) return { timestamps: [] as number[], series: [] };
    const ts = pts.map((p) => Math.floor(new Date(p.timestamp).getTime() / 1000));
    const vals = pts.map((p) => p.value);
    const series = [{ label: baselineSignal, stroke: '#6366f1', values: vals }];
    if (baselinePreview?.expectedBaseline != null) {
      series.push({
        label: 'Baseline',
        stroke: '#10b981',
        values: pts.map(() => baselinePreview.expectedBaseline!),
      });
    }
    if (baselinePreview?.upperBound != null) {
      series.push({
        label: 'Upper Bound',
        stroke: '#ef4444',
        values: pts.map(() => baselinePreview.upperBound!),
      });
    }
    return { timestamps: ts, series };
  }, [baselinePreview, baselineSignal]);

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Alerting & Baselines"
        subtitle="Threshold rules, EWMA/Z-Score adaptive baselines, persistent lifecycle, and multi-channel notifications"
        actions={
          <>
            <Button
              icon={<PlayCircleOutlined />}
              loading={evalAllMut.isPending}
              onClick={() => evalAllMut.mutate()}
            >
              Evaluate All
            </Button>
            <Button
              icon={<ReloadOutlined />}
              onClick={invalidateAll}
            >
              Refresh
            </Button>
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={() => {
                setRuleType('THRESHOLD');
                ruleForm.setFieldsValue({
                  ruleType: 'THRESHOLD',
                  metric: 'P95_LATENCY_MS',
                  operator: 'GT',
                  severity: 'CRITICAL',
                  aggregationWindowSeconds: 300,
                  evaluationIntervalSeconds: 60,
                  consecutiveBreaches: 1,
                  cooldownSeconds: 300,
                  enabled: true,
                });
                setRuleModalOpen(true);
              }}
            >
              New Alert Rule
            </Button>
          </>
        }
      />

      <Row gutter={[16, 16]}>
        <Col xs={24} sm={12} lg={6}>
          <MetricCard
            label="Firing Alerts"
            value={firingCount}
            tone={firingCount > 0 ? 'danger' : 'success'}
            prefix={<AlertOutlined />}
          />
        </Col>
        <Col xs={24} sm={12} lg={6}>
          <MetricCard
            label="Acknowledged"
            value={ackCount}
            tone={ackCount > 0 ? 'warning' : 'neutral'}
            prefix={<CheckCircleOutlined />}
          />
        </Col>
        <Col xs={24} sm={12} lg={6}>
          <MetricCard
            label="Pending / Silenced"
            value={pendingOrSilenced}
            tone="neutral"
            prefix={<StopOutlined />}
          />
        </Col>
        <Col xs={24} sm={12} lg={6}>
          <MetricCard
            label="Enabled Rules"
            value={enabledRules}
            tone="accent"
            prefix={<BellOutlined />}
          />
        </Col>
      </Row>

      <Card>
        <Tabs
          defaultActiveKey="instances"
          items={[
            {
              key: 'instances',
              label: `Alert Instances (${instances.length})`,
              children: (
                <Table<AlertInstanceItem>
                  rowKey="id"
                  loading={instancesLoading}
                  dataSource={instances}
                  scroll={{ x: 'max-content' }}
                  locale={{ emptyText: <Empty description="No alert instances recorded yet. Evaluate rules to check live telemetry." /> }}
                  columns={[
                    {
                      title: 'State',
                      dataIndex: 'state',
                      render: (s: string) => <Tag color={STATE_COLOR[s] ?? 'default'}>{s}</Tag>,
                    },
                    {
                      title: 'Severity',
                      dataIndex: 'severity',
                      render: (s: string) => <Tag color={SEV_COLOR[s] ?? 'default'}>{s}</Tag>,
                    },
                    { title: 'Rule', dataIndex: 'ruleName', render: (v: string) => <strong>{v}</strong> },
                    { title: 'Service', dataIndex: 'serviceName', render: (v?: string | null) => v || 'all' },
                    {
                      title: 'Observed / Expected',
                      key: 'obs',
                      render: (_: unknown, r: AlertInstanceItem) => (
                        <span>
                          {r.observedValue != null ? r.observedValue.toFixed(2) : '—'}
                          {' / '}
                          {r.expectedBaseline != null ? r.expectedBaseline.toFixed(2) : '—'}
                          {r.confidence ? <Tag style={{ marginLeft: 6 }}>{r.confidence}</Tag> : null}
                        </span>
                      ),
                    },
                    { title: 'Summary', dataIndex: 'summary', render: (v?: string | null) => v || '—' },
                    {
                      title: 'Actions',
                      key: 'actions',
                      render: (_: unknown, r: AlertInstanceItem) => (
                        <Space size={6} wrap>
                          {(r.state === 'FIRING' || r.state === 'PENDING') && (
                            <Button size="small" onClick={() => ackMut.mutate(r.id)}>Ack</Button>
                          )}
                          {r.state !== 'RESOLVED' && (
                            <Button size="small" onClick={() => resolveMut.mutate(r.id)}>Resolve</Button>
                          )}
                          {r.state !== 'RESOLVED' && r.state !== 'SILENCED' && (
                            <Button size="small" onClick={() => setSilenceModalInstance(r)}>Silence</Button>
                          )}
                          {r.serviceName && (
                            <Button
                              size="small"
                              type="link"
                              icon={<RobotOutlined />}
                              onClick={() =>
                                navigate(`/rca?service=${encodeURIComponent(r.serviceName!)}${r.environment ? `&environment=${encodeURIComponent(r.environment)}` : ''}`)
                              }
                            >
                              RCA
                            </Button>
                          )}
                        </Space>
                      ),
                    },
                  ]}
                />
              ),
            },
            {
              key: 'rules',
              label: `Alert Rules (${rules.length})`,
              children: (
                <Table<AlertRuleItem>
                  rowKey="id"
                  loading={rulesLoading}
                  dataSource={rules}
                  scroll={{ x: 'max-content' }}
                  locale={{ emptyText: <Empty description="No alert rules configured yet." /> }}
                  columns={[
                    { title: 'Name', dataIndex: 'name', render: (v: string) => <strong>{v}</strong> },
                    { title: 'Type', dataIndex: 'ruleType', render: (t: string) => <Tag color={t === 'BASELINE' ? 'geekblue' : 'cyan'}>{t}</Tag> },
                    { title: 'Metric', dataIndex: 'metric' },
                    { title: 'Service', dataIndex: 'serviceName', render: (v?: string | null) => v || 'all' },
                    {
                      title: 'Condition',
                      key: 'cond',
                      render: (_: unknown, r: AlertRuleItem) =>
                        r.ruleType === 'BASELINE'
                          ? `${r.baselineMethod || 'EWMA'} (${r.baselineSensitivity ?? 3}σ, min ${r.minDataPoints ?? 10} pts)`
                          : `${r.operator} ${r.threshold}`,
                    },
                    { title: 'Severity', dataIndex: 'severity', render: (s: string) => <Tag color={SEV_COLOR[s] ?? 'default'}>{s}</Tag> },
                    { title: 'Breaches', dataIndex: 'consecutiveBreaches' },
                    {
                      title: 'Actions',
                      key: 'actions',
                      render: (_: unknown, r: AlertRuleItem) => (
                        <Space size={6}>
                          <Button size="small" icon={<PlayCircleOutlined />} onClick={() => evalRuleMut.mutate(r.id)}>
                            Evaluate
                          </Button>
                          <Popconfirm title="Delete this alert rule?" onConfirm={() => deleteRuleMut.mutate(r.id)}>
                            <Button size="small" danger icon={<DeleteOutlined />} />
                          </Popconfirm>
                        </Space>
                      ),
                    },
                  ]}
                />
              ),
            },
            {
              key: 'baselines',
              label: 'Baseline Explorer',
              children: (
                <Space direction="vertical" size={14} style={{ width: '100%' }}>
                  <Space wrap>
                    <Select
                      style={{ width: 230 }}
                      value={baselineSignal}
                      onChange={setBaselineSignal}
                      options={signals.map((s) => ({ label: `${s.label} (${s.unit})`, value: s.id }))}
                    />
                    <Input
                      placeholder="Service (optional)"
                      style={{ width: 200 }}
                      value={baselineService}
                      onChange={(e) => setBaselineService(e.target.value || undefined)}
                    />
                    <Select
                      style={{ width: 170 }}
                      value={baselineMethod}
                      onChange={(v) => setBaselineMethod(v)}
                      options={[
                        { label: 'EWMA', value: 'EWMA' },
                        { label: 'Z-Score', value: 'Z_SCORE' },
                        { label: 'Seasonal Hourly', value: 'SEASONAL_HOURLY' },
                      ]}
                    />
                    <Button icon={<ReloadOutlined />} loading={baselineFetching} onClick={() => refetchBaseline()}>
                      Analyze Baseline
                    </Button>
                  </Space>

                  {baselinePreview && (
                    <>
                      {baselinePreview.warmingUp ? (
                        <Alert
                          type="info"
                          showIcon
                          message={`Baseline warming up (${baselinePreview.sampleCount} historical 1m buckets)`}
                          description="Insufficient historical data to compute statistical bounds or confidence."
                        />
                      ) : (
                        <Alert
                          type={baselinePreview.deviationSigma != null && Math.abs(baselinePreview.deviationSigma) >= 3 ? 'warning' : 'success'}
                          showIcon
                          message={`Method: ${baselinePreview.detectionMethod} · Confidence: ${baselinePreview.confidence} (${baselinePreview.sampleCount} buckets)`}
                          description={`Observed=${baselinePreview.observedValue?.toFixed(2) ?? 'N/A'} | Expected=${baselinePreview.expectedBaseline?.toFixed(2) ?? 'N/A'} | Upper=${baselinePreview.upperBound?.toFixed(2) ?? 'N/A'} | Deviation=${baselinePreview.deviationSigma?.toFixed(2) ?? '0.00'}σ`}
                        />
                      )}
                      <UPlotTimeSeriesChart
                        title={`${baselineSignal} (${baselineMethod})`}
                        timestamps={baselineChartData.timestamps}
                        series={baselineChartData.series}
                        height={240}
                      />
                    </>
                  )}
                </Space>
              ),
            },
            {
              key: 'history',
              label: `History (${history.length})`,
              children: (
                <Table<AlertHistoryItem>
                  rowKey="id"
                  dataSource={history}
                  scroll={{ x: 'max-content' }}
                  columns={[
                    { title: 'Time', dataIndex: 'createdAt' },
                    { title: 'Event', dataIndex: 'eventType', render: (e: string) => <Tag>{e}</Tag> },
                    {
                      title: 'Transition',
                      key: 'tr',
                      render: (_: unknown, h: AlertHistoryItem) => `${h.fromState ?? '—'} → ${h.toState}`,
                    },
                    { title: 'Actor', dataIndex: 'actor' },
                    { title: 'Message', dataIndex: 'message', render: (m?: string | null) => m || '—' },
                  ]}
                />
              ),
            },
            {
              key: 'notifications',
              label: `Notifications (${channels.length})`,
              children: (
                <Space direction="vertical" size={16} style={{ width: '100%' }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                    <Typography.Text type="secondary">
                      Credentials and webhook tokens are encrypted at rest and masked in API responses.
                    </Typography.Text>
                    <Button type="primary" icon={<PlusOutlined />} onClick={() => setChannelModalOpen(true)}>
                      Add Channel
                    </Button>
                  </div>

                  <Table<NotificationChannelItem>
                    rowKey="id"
                    dataSource={channels}
                    scroll={{ x: 'max-content' }}
                    columns={[
                      { title: 'Name', dataIndex: 'name', render: (v: string) => <strong>{v}</strong> },
                      { title: 'Type', dataIndex: 'channelType', render: (t: string) => <Tag color="blue">{t}</Tag> },
                      { title: 'Masked Target', dataIndex: 'targetMasked' },
                      { title: 'Rate Limit/hr', dataIndex: 'rateLimitPerHour' },
                      {
                        title: 'Actions',
                        key: 'actions',
                        render: (_: unknown, c: NotificationChannelItem) => (
                          <Space size={6}>
                            <Button size="small" icon={<SendOutlined />} onClick={() => testChannelMut.mutate(c.id)}>
                              Test
                            </Button>
                            <Popconfirm title="Delete this channel?" onConfirm={() => deleteChannelMut.mutate(c.id)}>
                              <Button size="small" danger icon={<DeleteOutlined />} />
                            </Popconfirm>
                          </Space>
                        ),
                      },
                    ]}
                  />

                  <Typography.Title level={5} style={{ margin: 0 }}>Recent Deliveries</Typography.Title>
                  <Table<NotificationDeliveryItem>
                    rowKey="id"
                    dataSource={deliveries}
                    scroll={{ x: 'max-content' }}
                    size="small"
                    columns={[
                      { title: 'Time', dataIndex: 'createdAt' },
                      { title: 'Type', dataIndex: 'channelType' },
                      {
                        title: 'Status',
                        dataIndex: 'status',
                        render: (s: string) => <Tag color={s === 'SENT' ? 'green' : s === 'RATE_LIMITED' ? 'orange' : 'red'}>{s}</Tag>,
                      },
                      { title: 'Attempts', dataIndex: 'attemptCount' },
                      { title: 'HTTP', dataIndex: 'httpStatus', render: (v?: number | null) => v ?? '—' },
                      { title: 'Summary', dataIndex: 'payloadSummary' },
                    ]}
                  />
                </Space>
              ),
            },
          ]}
        />
      </Card>

      <Modal
        title="Create Alert Rule"
        open={ruleModalOpen}
        width={680}
        onCancel={() => setRuleModalOpen(false)}
        onOk={() => ruleForm.submit()}
        confirmLoading={createRuleMut.isPending}
      >
        <Form
          form={ruleForm}
          layout="vertical"
          onFinish={(vals) => createRuleMut.mutate({ ...vals, ruleType })}
        >
          <Row gutter={12}>
            <Col span={14}>
              <Form.Item name="name" label="Rule Name" rules={[{ required: true }]}>
                <Input placeholder="High P95 Latency on Checkout" />
              </Form.Item>
            </Col>
            <Col span={10}>
              <Form.Item label="Rule Type">
                <Select<'THRESHOLD' | 'BASELINE'>
                  value={ruleType}
                  onChange={(v) => setRuleType(v)}
                  options={[
                    { label: 'Threshold', value: 'THRESHOLD' },
                    { label: 'Dynamic Baseline', value: 'BASELINE' },
                  ]}
                />
              </Form.Item>
            </Col>
          </Row>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="metric" label="Telemetry Signal" rules={[{ required: true }]}>
                <Select options={signals.map((s) => ({ label: `${s.label} (${s.unit})`, value: s.id }))} />
              </Form.Item>
            </Col>
            <Col span={6}>
              <Form.Item name="serviceName" label="Service (optional)">
                <Input placeholder="orders-api" />
              </Form.Item>
            </Col>
            <Col span={6}>
              <Form.Item name="environment" label="Environment">
                <Select
                  allowClear
                  options={environments.map((e) => ({ label: e.name, value: e.name }))}
                />
              </Form.Item>
            </Col>
          </Row>
          <Row gutter={12}>
            <Col span={6}>
              <Form.Item name="operator" label="Operator" rules={[{ required: true }]}>
                <Select
                  options={['GT', 'GTE', 'LT', 'LTE', 'EQ', 'NEQ'].map((o) => ({ label: o, value: o }))}
                />
              </Form.Item>
            </Col>
            {ruleType === 'THRESHOLD' ? (
              <Col span={6}>
                <Form.Item name="threshold" label="Threshold" rules={[{ required: true }]}>
                  <InputNumber style={{ width: '100%' }} />
                </Form.Item>
              </Col>
            ) : (
              <>
                <Col span={6}>
                  <Form.Item name="baselineMethod" label="Method" initialValue="EWMA">
                    <Select
                      options={[
                        { label: 'EWMA', value: 'EWMA' },
                        { label: 'Z_SCORE', value: 'Z_SCORE' },
                        { label: 'SEASONAL_HOURLY', value: 'SEASONAL_HOURLY' },
                      ]}
                    />
                  </Form.Item>
                </Col>
                <Col span={6}>
                  <Form.Item name="baselineSensitivity" label="Sensitivity (σ)" initialValue={3.0}>
                    <InputNumber min={0.5} step={0.5} style={{ width: '100%' }} />
                  </Form.Item>
                </Col>
              </>
            )}
            <Col span={6}>
              <Form.Item name="severity" label="Severity" rules={[{ required: true }]}>
                <Select
                  options={['CRITICAL', 'WARNING', 'INFO'].map((s) => ({ label: s, value: s }))}
                />
              </Form.Item>
            </Col>
          </Row>
          <Row gutter={12}>
            <Col span={8}>
              <Form.Item name="aggregationWindowSeconds" label="Window (sec)" initialValue={300}>
                <InputNumber min={60} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
            <Col span={8}>
              <Form.Item name="consecutiveBreaches" label="Consecutive Breaches" initialValue={1}>
                <InputNumber min={1} max={20} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
            <Col span={8}>
              <Form.Item name="cooldownSeconds" label="Cooldown (sec)" initialValue={300}>
                <InputNumber min={0} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="notificationChannelIds" label="Notification Channels">
            <Select
              mode="multiple"
              allowClear
              options={channels.map((c) => ({ label: `${c.name} (${c.channelType})`, value: c.id }))}
            />
          </Form.Item>
          <Form.Item name="enabled" label="Enabled" valuePropName="checked" initialValue={true}>
            <Switch />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title="Add Notification Channel"
        open={channelModalOpen}
        onCancel={() => setChannelModalOpen(false)}
        onOk={() => channelForm.submit()}
        confirmLoading={createChannelMut.isPending}
      >
        <Form
          form={channelForm}
          layout="vertical"
          onFinish={(vals) => {
            const config: Record<string, string> = {};
            if (channelType === 'PAGERDUTY') {
              config.routingKey = vals.routingKey;
            } else if (channelType === 'EMAIL') {
              config.to = vals.email;
            } else {
              config.url = vals.url;
            }
            createChannelMut.mutate({
              name: vals.name,
              channelType,
              config,
              rateLimitPerHour: vals.rateLimitPerHour ?? 30,
            });
          }}
        >
          <Form.Item name="name" label="Channel Name" rules={[{ required: true }]}>
            <Input placeholder="Primary Slack / Alertmanager" />
          </Form.Item>
          <Form.Item label="Channel Type">
            <Select
              value={channelType}
              onChange={(v) => setChannelType(v)}
              options={[
                { label: 'Webhook', value: 'WEBHOOK' },
                { label: 'Slack', value: 'SLACK' },
                { label: 'Prometheus Alertmanager', value: 'ALERTMANAGER' },
                { label: 'PagerDuty', value: 'PAGERDUTY' },
                { label: 'Email', value: 'EMAIL' },
              ]}
            />
          </Form.Item>
          {channelType === 'PAGERDUTY' ? (
            <Form.Item name="routingKey" label="PagerDuty Routing Key" rules={[{ required: true }]}>
              <Input.Password placeholder="Integration routing key" />
            </Form.Item>
          ) : channelType === 'EMAIL' ? (
            <Form.Item name="email" label="Recipient Email" rules={[{ required: true }]}>
              <Input placeholder="oncall@example.com" />
            </Form.Item>
          ) : (
            <Form.Item name="url" label="Destination URL" rules={[{ required: true }]}>
              <Input placeholder="http://127.0.0.1:9093" />
            </Form.Item>
          )}
          <Form.Item name="rateLimitPerHour" label="Rate Limit / Hour" initialValue={30}>
            <InputNumber min={1} max={1000} style={{ width: '100%' }} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title="Silence Alert Instance"
        open={Boolean(silenceModalInstance)}
        onCancel={() => setSilenceModalInstance(null)}
        onOk={() => {
          if (silenceModalInstance) {
            silenceMut.mutate({
              id: silenceModalInstance.id,
              minutes: silenceMinutes,
              reason: silenceReason,
            });
          }
        }}
        confirmLoading={silenceMut.isPending}
      >
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <Typography.Text>Silence duration (minutes):</Typography.Text>
          <InputNumber min={1} max={10080} value={silenceMinutes} onChange={(v) => setSilenceMinutes(v ?? 60)} style={{ width: '100%' }} />
          <Input placeholder="Reason (optional)" value={silenceReason} onChange={(e) => setSilenceReason(e.target.value)} />
        </Space>
      </Modal>
    </Space>
  );
};
