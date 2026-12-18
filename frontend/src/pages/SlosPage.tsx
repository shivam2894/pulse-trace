import React, { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert,
  Button,
  Card,
  Col,
  Descriptions,
  Drawer,
  Empty,
  Form,
  Input,
  InputNumber,
  Modal,
  Progress,
  Row,
  Select,
  Space,
  Spin,
  Switch,
  Table,
  Tabs,
  Tag,
  Typography,
} from 'antd';
import {
  CheckCircleOutlined,
  DeleteOutlined,
  DeploymentUnitOutlined,
  EditOutlined,
  PlusOutlined,
  ReloadOutlined,
  RocketOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import {
  apiClient,
  BurnRateWindowPairItem,
  DeploymentMarkerItem,
  SloCreatePayload,
  SloHealthState,
  SloItem,
} from '../api/client';
import { MetricCard } from '../components/MetricCard';
import { PageHeader } from '../components/PageHeader';
import { UPlotTimeSeriesChart } from '../components/UPlotTimeSeriesChart';

const HEALTH_META: Record<SloHealthState, { color: string; label: string }> = {
  HEALTHY: { color: 'success', label: 'Healthy' },
  BUDGET_AT_RISK: { color: 'warning', label: 'Budget at Risk' },
  BUDGET_EXHAUSTED: { color: 'error', label: 'Budget Exhausted' },
  INSUFFICIENT_DATA: { color: 'default', label: 'Insufficient Data' },
  DISABLED: { color: 'default', label: 'Disabled' },
};

const REG_COLOR: Record<string, string> = {
  REGRESSION_OBSERVED: 'error',
  POSSIBLE_DEPLOYMENT_CORRELATION: 'warning',
  IMPROVEMENT_OBSERVED: 'success',
  NO_SIGNIFICANT_CHANGE: 'default',
  INSUFFICIENT_DATA: 'default',
};

export const SlosPage: React.FC = () => {
  const qc = useQueryClient();
  const navigate = useNavigate();
  const [selectedSloId, setSelectedSloId] = useState<string | null>(null);
  const [modalOpen, setModalOpen] = useState(false);
  const [editingSlo, setEditingSlo] = useState<SloItem | null>(null);
  const [deployModalOpen, setDeployModalOpen] = useState(false);
  const [selectedDeploymentId, setSelectedDeploymentId] = useState<string | null>(null);
  const [form] = Form.useForm<SloCreatePayload>();
  const [deployForm] = Form.useForm();

  const { data: slos = [], isLoading: slosLoading } = useQuery({
    queryKey: ['slos'],
    queryFn: apiClient.listSlos,
  });

  const activeSloId = selectedSloId ?? slos[0]?.id ?? null;

  const { data: sloStatus, isLoading: statusLoading } = useQuery({
    queryKey: ['slo-status', activeSloId],
    queryFn: () => apiClient.getSloStatus(activeSloId!),
    enabled: Boolean(activeSloId),
  });

  const { data: sloHistory } = useQuery({
    queryKey: ['slo-history', activeSloId],
    queryFn: () => apiClient.getSloHistory(activeSloId!),
    enabled: Boolean(activeSloId),
  });

  const { data: deployments = [], isLoading: deploysLoading } = useQuery({
    queryKey: ['deployments'],
    queryFn: () => apiClient.listDeployments({ limit: 50 }),
  });

  const { data: regressionData, isLoading: regressionLoading } = useQuery({
    queryKey: ['deployment-regression', selectedDeploymentId],
    queryFn: () => apiClient.analyzeDeploymentRegression(selectedDeploymentId!, 30),
    enabled: Boolean(selectedDeploymentId),
  });

  const { data: deployProfileData, isLoading: deployProfileLoading } = useQuery({
    queryKey: [
      'deployment-profiling',
      regressionData?.deployment.serviceName,
      regressionData?.deployment.environment,
      regressionData?.deployment.deployedAt,
    ],
    queryFn: () =>
      apiClient.compareDeploymentProfile({
        serviceName: regressionData!.deployment.serviceName,
        environment: regressionData!.deployment.environment,
        deployedAt: regressionData!.deployment.deployedAt,
        windowMinutes: regressionData!.comparisonWindowMinutes,
      }),
    enabled: Boolean(regressionData?.deployment.serviceName && regressionData?.deployment.deployedAt),
  });

  const saveSloMutation = useMutation({
    mutationFn: (values: SloCreatePayload) =>
      editingSlo ? apiClient.updateSlo(editingSlo.id, values) : apiClient.createSlo(values),
    onSuccess: (saved) => {
      qc.invalidateQueries({ queryKey: ['slos'] });
      qc.invalidateQueries({ queryKey: ['slo-status', saved.id] });
      setSelectedSloId(saved.id);
      setModalOpen(false);
      setEditingSlo(null);
      form.resetFields();
    },
  });

  const deleteSloMutation = useMutation({
    mutationFn: apiClient.deleteSlo,
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['slos'] });
      setSelectedSloId(null);
    },
  });

  const evaluateMutation = useMutation({
    mutationFn: apiClient.evaluateSlo,
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['slo-status', activeSloId] });
      qc.invalidateQueries({ queryKey: ['alerts'] });
    },
  });

  const createDeployMutation = useMutation({
    mutationFn: apiClient.createDeployment,
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['deployments'] });
      setDeployModalOpen(false);
      deployForm.resetFields();
    },
  });

  const historyTimestamps = useMemo(
    () => (sloHistory?.points ?? []).map((p) => Math.floor(new Date(p.timestamp).getTime() / 1000)),
    [sloHistory],
  );
  const historySliSeries = useMemo(
    () => (sloHistory?.points ?? []).map((p) => p.sliPercent ?? 0),
    [sloHistory],
  );
  const historyBurnSeries = useMemo(
    () => (sloHistory?.points ?? []).map((p) => p.burnRate ?? 0),
    [sloHistory],
  );

  const serviceDeployments = useMemo(() => {
    if (!sloStatus) return deployments;
    return deployments.filter((d) => d.serviceName === sloStatus.slo.serviceName);
  }, [deployments, sloStatus]);

  const openCreateModal = () => {
    setEditingSlo(null);
    form.setFieldsValue({
      sliType: 'AVAILABILITY',
      evaluationWindowDays: 30,
      targetPercentage: 99.9,
      environment: 'prod',
      burnRatePolicy: 'MULTI_WINDOW_SRE',
      fastBurnThreshold: 14.4,
      slowBurnThreshold: 6.0,
      minSampleRequests: 20,
      severity: 'CRITICAL',
      enabled: true,
    });
    setModalOpen(true);
  };

  const openEditModal = (slo: SloItem) => {
    setEditingSlo(slo);
    form.setFieldsValue({
      name: slo.name,
      description: slo.description ?? undefined,
      serviceName: slo.serviceName,
      environment: slo.environment,
      sliType: slo.sliType,
      evaluationWindowDays: slo.evaluationWindowDays as 7 | 28 | 30,
      targetPercentage: slo.targetPercentage,
      latencyThresholdMs: slo.latencyThresholdMs ?? undefined,
      burnRatePolicy: slo.burnRatePolicy,
      fastBurnThreshold: slo.fastBurnThreshold,
      slowBurnThreshold: slo.slowBurnThreshold,
      minSampleRequests: slo.minSampleRequests,
      severity: slo.severity as 'INFO' | 'WARNING' | 'CRITICAL',
      enabled: slo.enabled,
    });
    setModalOpen(true);
  };

  const budgetPct = sloStatus?.errorBudget.budgetConsumptionRatioPercent;
  const gaugePercent = budgetPct !== null && budgetPct !== undefined ? Math.min(100, Math.max(0, Math.round(budgetPct))) : 0;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="SLOs, Error Budgets & Releases"
        subtitle="Track service-level reliability, multi-window SRE burn rates, and deployment regression correlation."
        actions={
          <Space wrap>
            <Button icon={<RocketOutlined />} onClick={() => setDeployModalOpen(true)}>
              Record Deployment
            </Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={openCreateModal}>
              New SLO
            </Button>
          </Space>
        }
      />

      <Tabs
        items={[
          {
            key: 'slos',
            label: 'Service Level Objectives',
            children: (
              <Row gutter={[16, 16]}>
                <Col xs={24} lg={9}>
                  <Card title="Configured SLOs" size="small" loading={slosLoading}>
                    {slos.length === 0 ? (
                      <Empty description="No SLOs configured yet." />
                    ) : (
                      <Table<SloItem>
                        rowKey="id"
                        size="small"
                        pagination={{ pageSize: 8 }}
                        dataSource={slos}
                        onRow={(record) => ({
                          onClick: () => setSelectedSloId(record.id),
                          style: {
                            cursor: 'pointer',
                            background: record.id === activeSloId ? 'rgba(99, 102, 241, 0.08)' : undefined,
                          },
                        })}
                        columns={[
                          {
                            title: 'SLO',
                            key: 'name',
                            render: (_, s) => (
                              <Space direction="vertical" size={0}>
                                <strong>{s.name}</strong>
                                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                  {s.serviceName} ({s.environment}) · {s.evaluationWindowDays}d
                                </Typography.Text>
                              </Space>
                            ),
                          },
                          {
                            title: 'Target',
                            dataIndex: 'targetPercentage',
                            render: (t: number) => <Tag color="blue">{t}%</Tag>,
                          },
                          {
                            title: 'Actions',
                            key: 'actions',
                            render: (_, s) => (
                              <Space size={4}>
                                <Button
                                  size="small"
                                  aria-label={`Edit ${s.name}`}
                                  icon={<EditOutlined />}
                                  onClick={(e) => {
                                    e.stopPropagation();
                                    openEditModal(s);
                                  }}
                                />
                                <Button
                                  size="small"
                                  danger
                                  aria-label={`Delete ${s.name}`}
                                  icon={<DeleteOutlined />}
                                  onClick={(e) => {
                                    e.stopPropagation();
                                    deleteSloMutation.mutate(s.id);
                                  }}
                                />
                              </Space>
                            ),
                          },
                        ]}
                      />
                    )}
                  </Card>
                </Col>

                <Col xs={24} lg={15}>
                  {!activeSloId ? (
                    <Card>
                      <Empty description="Select or create an SLO to view error budget and burn-rate status." />
                    </Card>
                  ) : statusLoading || !sloStatus ? (
                    <Card>
                      <Spin />
                    </Card>
                  ) : (
                    <Space direction="vertical" size={16} style={{ width: '100%' }}>
                      <Card
                        title={
                          <Space wrap>
                            <span>{sloStatus.slo.name}</span>
                            <Tag color={HEALTH_META[sloStatus.healthState].color}>
                              {HEALTH_META[sloStatus.healthState].label}
                            </Tag>
                            <Tag color={sloStatus.alertState === 'FIRING' ? 'error' : 'default'}>
                              Alert: {sloStatus.alertState}
                            </Tag>
                          </Space>
                        }
                        extra={
                          <Space>
                            <Button
                              size="small"
                              onClick={() =>
                                navigate(`/services?search=${encodeURIComponent(sloStatus.slo.serviceName)}`)
                              }
                            >
                              Service Drilldown
                            </Button>
                            <Button
                              size="small"
                              icon={<ReloadOutlined />}
                              loading={evaluateMutation.isPending}
                              onClick={() => evaluateMutation.mutate(sloStatus.slo.id)}
                            >
                              Evaluate Now
                            </Button>
                          </Space>
                        }
                      >
                        <Alert
                          type={
                            sloStatus.healthState === 'HEALTHY'
                              ? 'success'
                              : sloStatus.healthState === 'BUDGET_EXHAUSTED'
                                ? 'error'
                                : 'warning'
                          }
                          showIcon
                          message={sloStatus.explanation}
                          style={{ marginBottom: 16 }}
                        />

                        <Row gutter={[16, 16]} align="middle">
                          <Col xs={24} sm={8} style={{ textAlign: 'center' }}>
                            <Progress
                              type="dashboard"
                              percent={sloStatus.errorBudget.sufficientData ? gaugePercent : 0}
                              status={
                                sloStatus.healthState === 'BUDGET_EXHAUSTED'
                                  ? 'exception'
                                  : sloStatus.healthState === 'HEALTHY'
                                    ? 'normal'
                                    : 'active'
                              }
                              format={() =>
                                sloStatus.errorBudget.sufficientData
                                  ? `${budgetPct?.toFixed(1)}%`
                                  : 'N/A'
                              }
                            />
                            <div>
                              <Typography.Text type="secondary">Error Budget Consumed</Typography.Text>
                            </div>
                          </Col>
                          <Col xs={24} sm={16}>
                            <Row gutter={[12, 12]}>
                              <Col span={12}>
                                <MetricCard
                                  label="Current SLI"
                                  value={sloStatus.errorBudget.currentSliPercent}
                                  suffix="%"
                                  tone={sloStatus.healthState === 'HEALTHY' ? 'success' : 'warning'}
                                />
                              </Col>
                              <Col span={12}>
                                <MetricCard
                                  label="Remaining Budget"
                                  value={sloStatus.errorBudget.remainingBudgetPercent}
                                  suffix="%"
                                  tone={
                                    (sloStatus.errorBudget.remainingBudgetPercent ?? 1) <= 0 ? 'danger' : 'accent'
                                  }
                                />
                              </Col>
                              <Col span={12}>
                                <MetricCard
                                  label="Bad Samples"
                                  value={sloStatus.errorBudget.badSamples}
                                  suffix={` / ${sloStatus.errorBudget.totalSamples}`}
                                  tone="neutral"
                                />
                              </Col>
                              <Col span={12}>
                                <MetricCard
                                  label="1h Burn Rate"
                                  value={sloStatus.currentBurnRate}
                                  suffix="x"
                                  tone={(sloStatus.currentBurnRate ?? 0) >= 6 ? 'danger' : 'neutral'}
                                />
                              </Col>
                            </Row>
                          </Col>
                        </Row>
                      </Card>

                      <Card title="Multi-Window SRE Burn-Rate Policy" size="small">
                        <Table<BurnRateWindowPairItem>
                          rowKey="label"
                          size="small"
                          pagination={false}
                          dataSource={sloStatus.burnWindows}
                          columns={[
                            { title: 'Window Pair', dataIndex: 'label' },
                            {
                              title: 'Short Burn',
                              dataIndex: 'shortBurnRate',
                              render: (v: number | null) => (v !== null ? `${v}x` : 'No data'),
                            },
                            {
                              title: 'Long Burn',
                              dataIndex: 'longBurnRate',
                              render: (v: number | null) => (v !== null ? `${v}x` : 'No data'),
                            },
                            {
                              title: 'Threshold',
                              dataIndex: 'threshold',
                              render: (t: number) => `${t}x`,
                            },
                            {
                              title: 'Samples (S / L)',
                              key: 'samples',
                              render: (_, r) => `${r.shortSamples} / ${r.longSamples}`,
                            },
                            {
                              title: 'Status',
                              dataIndex: 'breaching',
                              render: (b: boolean) =>
                                b ? (
                                  <Tag icon={<WarningOutlined />} color="error">
                                    Breaching
                                  </Tag>
                                ) : (
                                  <Tag icon={<CheckCircleOutlined />} color="success">
                                    Normal
                                  </Tag>
                                ),
                            },
                          ]}
                        />
                      </Card>

                      <Card title="Compliance & Burn-Rate Timeline" size="small">
                        {historyTimestamps.length === 0 ? (
                          <Empty description="No historical rollup buckets recorded in this window." />
                        ) : (
                          <Row gutter={[16, 16]}>
                            <Col xs={24} md={12}>
                              <UPlotTimeSeriesChart
                                title="SLI Compliance (%)"
                                timestamps={historyTimestamps}
                                series={[{ label: 'SLI %', stroke: '#10b981', values: historySliSeries }]}
                                unit="%"
                              />
                            </Col>
                            <Col xs={24} md={12}>
                              <UPlotTimeSeriesChart
                                title="Burn Rate (x)"
                                timestamps={historyTimestamps}
                                series={[{ label: 'Burn Rate', stroke: '#ef4444', values: historyBurnSeries }]}
                                unit="x"
                              />
                            </Col>
                          </Row>
                        )}
                        {serviceDeployments.length > 0 && (
                          <div style={{ marginTop: 12 }}>
                            <Typography.Text strong>Recent Deployments for {sloStatus.slo.serviceName}: </Typography.Text>
                            <Space wrap style={{ marginTop: 4 }}>
                              {serviceDeployments.slice(0, 6).map((d) => (
                                <Tag
                                  key={d.id}
                                  color="blue"
                                  style={{ cursor: 'pointer' }}
                                  onClick={() => setSelectedDeploymentId(d.id)}
                                >
                                  <DeploymentUnitOutlined /> {d.version} ({d.status}) ·{' '}
                                  {new Date(d.deployedAt).toLocaleString()}
                                </Tag>
                              ))}
                            </Space>
                          </div>
                        )}
                      </Card>
                    </Space>
                  )}
                </Col>
              </Row>
            ),
          },
          {
            key: 'deployments',
            label: 'Deployment Markers & Regression Correlation',
            children: (
              <Card title="Deployment History" size="small" loading={deploysLoading}>
                {deployments.length === 0 ? (
                  <Empty description="No deployment markers recorded yet." />
                ) : (
                  <Table<DeploymentMarkerItem>
                    rowKey="id"
                    size="small"
                    dataSource={deployments}
                    columns={[
                      { title: 'Service', dataIndex: 'serviceName' },
                      { title: 'Env', dataIndex: 'environment', render: (e: string) => <Tag>{e}</Tag> },
                      { title: 'Version', dataIndex: 'version', render: (v: string) => <Tag color="blue">{v}</Tag> },
                      {
                        title: 'Status',
                        dataIndex: 'status',
                        render: (s: string) => (
                          <Tag color={s === 'FAILED' || s === 'ROLLED_BACK' ? 'error' : 'success'}>{s}</Tag>
                        ),
                      },
                      { title: 'Source', dataIndex: 'source' },
                      { title: 'Deployed At (UTC)', dataIndex: 'deployedAt' },
                      {
                        title: 'Analysis',
                        key: 'analyze',
                        render: (_, d) => (
                          <Button size="small" onClick={() => setSelectedDeploymentId(d.id)}>
                            Inspect Regression
                          </Button>
                        ),
                      },
                    ]}
                  />
                )}
              </Card>
            ),
          },
        ]}
      />

      <Modal
        title={editingSlo ? 'Edit SLO' : 'Create SLO'}
        open={modalOpen}
        onCancel={() => {
          setModalOpen(false);
          setEditingSlo(null);
        }}
        onOk={() => form.submit()}
        confirmLoading={saveSloMutation.isPending}
      >
        <Form form={form} layout="vertical" onFinish={(vals) => saveSloMutation.mutate(vals)}>
          <Form.Item name="name" label="SLO Name" rules={[{ required: true }]}>
            <Input placeholder="e.g. Checkout Availability" />
          </Form.Item>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="serviceName" label="Service Name" rules={[{ required: true }]}>
                <Input placeholder="checkout-service" />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="environment" label="Environment">
                <Input placeholder="prod" />
              </Form.Item>
            </Col>
          </Row>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="sliType" label="SLI Type" rules={[{ required: true }]}>
                <Select
                  options={[
                    { value: 'AVAILABILITY', label: 'Availability' },
                    { value: 'REQUEST_SUCCESS_RATIO', label: 'Request Success Ratio' },
                    { value: 'ERROR_RATIO', label: 'Error Ratio' },
                    { value: 'LATENCY_COMPLIANCE', label: 'Latency Compliance' },
                    { value: 'THROUGHPUT_COMPLIANCE', label: 'Throughput Compliance' },
                    { value: 'CUSTOM_METRIC', label: 'Custom Metric' },
                  ]}
                />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="evaluationWindowDays" label="Window (Days)" rules={[{ required: true }]}>
                <Select
                  options={[
                    { value: 7, label: '7 Days' },
                    { value: 28, label: '28 Days' },
                    { value: 30, label: '30 Days' },
                  ]}
                />
              </Form.Item>
            </Col>
          </Row>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="targetPercentage" label="Target (%)" rules={[{ required: true }]}>
                <InputNumber min={50} max={99.999} step={0.1} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="minSampleRequests" label="Min Sample Requests">
                <InputNumber min={1} max={100000} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="enabled" label="Enabled" valuePropName="checked">
            <Switch />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title="Record Deployment Marker"
        open={deployModalOpen}
        onCancel={() => setDeployModalOpen(false)}
        onOk={() => deployForm.submit()}
        confirmLoading={createDeployMutation.isPending}
      >
        <Form
          form={deployForm}
          layout="vertical"
          initialValues={{ environment: 'prod', status: 'COMPLETED', source: 'manual-ui' }}
          onFinish={(vals) => createDeployMutation.mutate(vals)}
        >
          <Form.Item name="serviceName" label="Service Name" rules={[{ required: true }]}>
            <Input placeholder="checkout-service" />
          </Form.Item>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="environment" label="Environment">
                <Input />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="version" label="Version" rules={[{ required: true }]}>
                <Input placeholder="v1.2.0" />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="status" label="Status" rules={[{ required: true }]}>
            <Select
              options={[
                { value: 'STARTED', label: 'STARTED' },
                { value: 'COMPLETED', label: 'COMPLETED' },
                { value: 'FAILED', label: 'FAILED' },
                { value: 'ROLLED_BACK', label: 'ROLLED_BACK' },
              ]}
            />
          </Form.Item>
          <Form.Item name="commitSha" label="Commit SHA">
            <Input placeholder="abc1234" />
          </Form.Item>
        </Form>
      </Modal>

      <Drawer
        title="Deployment Regression Analysis"
        open={Boolean(selectedDeploymentId)}
        onClose={() => setSelectedDeploymentId(null)}
        width={560}
      >
        {regressionLoading || !regressionData ? (
          <Spin />
        ) : (
          <Space direction="vertical" size={16} style={{ width: '100%' }}>
            <Alert
              type={
                regressionData.classification === 'REGRESSION_OBSERVED'
                  ? 'error'
                  : regressionData.classification === 'POSSIBLE_DEPLOYMENT_CORRELATION'
                    ? 'warning'
                    : 'info'
              }
              showIcon
              message={regressionData.classification}
              description={regressionData.summary}
            />
            <Descriptions bordered size="small" column={1}>
              <Descriptions.Item label="Service">
                {regressionData.deployment.serviceName} ({regressionData.deployment.environment})
              </Descriptions.Item>
              <Descriptions.Item label="Version">
                <Tag color="blue">{regressionData.deployment.version}</Tag>
              </Descriptions.Item>
              <Descriptions.Item label="Before (Requests / Error% / P95 / P99)">
                {regressionData.before.requestCount} reqs · {regressionData.before.errorRatePct}% err · P95{' '}
                {regressionData.before.p95Ms ?? '—'} ms · P99 {regressionData.before.p99Ms ?? '—'} ms
              </Descriptions.Item>
              <Descriptions.Item label="After (Requests / Error% / P95 / P99)">
                {regressionData.after.requestCount} reqs · {regressionData.after.errorRatePct}% err · P95{' '}
                {regressionData.after.p95Ms ?? '—'} ms · P99 {regressionData.after.p99Ms ?? '—'} ms
              </Descriptions.Item>
              <Descriptions.Item label="Deltas">
                Error {regressionData.errorRateDeltaPct ?? 0}% · P95 {regressionData.p95DeltaMs ?? '—'} ms · P99{' '}
                {regressionData.p99DeltaMs ?? '—'} ms
              </Descriptions.Item>
            </Descriptions>

            <Card size="small" title="Before vs After Deployment Profiling">
              {deployProfileLoading ? (
                <Spin size="small" />
              ) : !deployProfileData ? (
                <Typography.Text type="secondary">
                  Profiling comparison is unavailable for this deployment.
                </Typography.Text>
              ) : (
                <Space direction="vertical" size={8} style={{ width: '100%' }}>
                  <Space wrap>
                    <Tag color="blue">{deployProfileData.classification}</Tag>
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                      {deployProfileData.comparison.explanation}
                    </Typography.Text>
                  </Space>
                  <Typography.Text type="secondary" style={{ fontSize: 11 }}>
                    {deployProfileData.disclaimer}
                  </Typography.Text>
                  {deployProfileData.comparison.topMovers.slice(0, 5).map((m) => (
                    <div
                      key={m.functionName}
                      style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: 12, gap: 8 }}
                    >
                      <Typography.Text ellipsis style={{ maxWidth: 320 }}>
                        {m.functionName}
                      </Typography.Text>
                      <Tag color={m.direction === 'INCREASED' ? 'red' : m.direction === 'DECREASED' ? 'green' : 'default'}>
                        {m.deltaPctPoints > 0 ? '+' : ''}
                        {m.deltaPctPoints.toFixed(2)}%
                      </Tag>
                    </div>
                  ))}
                  <Button
                    size="small"
                    type="primary"
                    ghost
                    onClick={() => {
                      const c = deployProfileData.comparison;
                      const sp = new URLSearchParams({
                        tab: 'compare',
                        serviceName: c.serviceName,
                        baselineFrom: String(c.baselineFromMs),
                        baselineTo: String(c.baselineToMs),
                        comparisonFrom: String(c.comparisonFromMs),
                        comparisonTo: String(c.comparisonToMs),
                      });
                      window.location.assign(`/profiling?${sp.toString()}`);
                    }}
                  >
                    Compare in Profiling Explorer
                  </Button>
                </Space>
              )}
            </Card>
          </Space>
        )}
      </Drawer>
    </Space>
  );
};
