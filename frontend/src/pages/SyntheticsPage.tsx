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
  Tag,
  Typography,
  message,
} from 'antd';
import {
  CompassOutlined,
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
  type CreateSyntheticMonitorPayload,
  type SyntheticMonitorItem,
  type SyntheticRunItem,
} from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';

export const SyntheticsPage: React.FC = () => {
  const navigate = useNavigate();
  const qc = useQueryClient();
  const [modalOpen, setModalOpen] = useState(false);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [form] = Form.useForm<CreateSyntheticMonitorPayload & { expectedStatus?: number; expectedText?: string }>();

  const monitorsQuery = useQuery({
    queryKey: ['synthetics', 'monitors'],
    queryFn: apiClient.listSyntheticMonitors,
  });

  const monitors = monitorsQuery.data ?? [];
  const activeMonitor: SyntheticMonitorItem | null = useMemo(
    () => monitors.find((m) => m.id === selectedId) ?? monitors[0] ?? null,
    [monitors, selectedId],
  );

  const runsQuery = useQuery({
    queryKey: ['synthetics', 'runs', activeMonitor?.id],
    queryFn: () => apiClient.getSyntheticMonitorRuns(activeMonitor!.id, { limit: 30 }),
    enabled: Boolean(activeMonitor),
  });

  const createMutation = useMutation({
    mutationFn: apiClient.createSyntheticMonitor,
    onSuccess: (created) => {
      message.success(`Monitor "${created.name}" created`);
      setModalOpen(false);
      form.resetFields();
      setSelectedId(created.id);
      void qc.invalidateQueries({ queryKey: ['synthetics', 'monitors'] });
    },
    onError: (err: ApiErrorPayload) => message.error(err.message),
  });

  const toggleMutation = useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) =>
      apiClient.updateSyntheticMonitor(id, { enabled }),
    onSuccess: () => void qc.invalidateQueries({ queryKey: ['synthetics', 'monitors'] }),
  });

  const deleteMutation = useMutation({
    mutationFn: apiClient.deleteSyntheticMonitor,
    onSuccess: () => {
      message.success('Synthetic monitor deleted');
      setSelectedId(null);
      void qc.invalidateQueries({ queryKey: ['synthetics', 'monitors'] });
    },
  });

  const runMutation = useMutation({
    mutationFn: apiClient.runSyntheticMonitorNow,
    onSuccess: (res) => {
      message.info(`Run completed: ${res.lastStatus}`);
      void qc.invalidateQueries({ queryKey: ['synthetics'] });
    },
    onError: (err: ApiErrorPayload) => message.error(err.message),
  });

  const stats = runsQuery.data;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Synthetic Monitoring"
        subtitle="Proactive HTTP/API and isolated Playwright browser checks with SSRF protection and Phase 7 alerting integration."
        badge={<Tag color="geekblue">Phase 9 M3</Tag>}
        actions={
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => void qc.invalidateQueries({ queryKey: ['synthetics'] })}>
              Refresh
            </Button>
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={() => {
                form.setFieldsValue({
                  monitorType: 'HTTP',
                  httpMethod: 'GET',
                  scheduleIntervalSec: 60,
                  timeoutMs: 10000,
                  expectedStatus: 200,
                  enabled: true,
                });
                setModalOpen(true);
              }}
            >
              New Monitor
            </Button>
          </Space>
        }
      />

      {monitorsQuery.error && (
        <Alert
          type="error"
          showIcon
          message="Failed to load synthetic monitors"
          description={(monitorsQuery.error as unknown as ApiErrorPayload)?.message || 'Unable to fetch monitors.'}
        />
      )}

      <Card title={`Synthetic Monitors (${monitors.length})`}>
        {monitorsQuery.isLoading ? (
          <div style={{ textAlign: 'center', padding: 32 }}>
            <Spin />
          </div>
        ) : monitors.length === 0 ? (
          <Empty description="No synthetic monitors configured yet." />
        ) : (
          <Table<SyntheticMonitorItem>
            rowKey="id"
            dataSource={monitors}
            pagination={false}
            onRow={(r) => ({
              onClick: () => setSelectedId(r.id),
              style: {
                cursor: 'pointer',
                background: activeMonitor?.id === r.id ? 'rgba(99, 102, 241, 0.08)' : undefined,
              },
            })}
            columns={[
              {
                title: 'Monitor',
                render: (_, r) => (
                  <Space>
                    <CompassOutlined />
                    <Typography.Text strong>{r.name}</Typography.Text>
                    <Tag color={r.monitorType === 'BROWSER' ? 'purple' : 'blue'}>{r.monitorType}</Tag>
                  </Space>
                ),
              },
              { title: 'Target URL', dataIndex: 'targetUrl', ellipsis: true },
              {
                title: 'Last Status',
                render: (_, r) => (
                  <Space direction="vertical" size={2}>
                    <Tag color={r.lastStatus === 'PASS' ? 'green' : r.lastStatus === 'FAIL' ? 'red' : 'default'}>
                      {r.lastStatus}
                    </Tag>
                    {r.lastError && (
                      <Typography.Text type="danger" style={{ fontSize: 11 }}>
                        {r.lastError}
                      </Typography.Text>
                    )}
                  </Space>
                ),
              },
              {
                title: 'Latency',
                dataIndex: 'lastLatencyMs',
                render: (v: number | null | undefined) => (v !== null && v !== undefined ? `${v.toFixed(1)} ms` : '—'),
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
                    <Button
                      size="small"
                      icon={<PlayCircleOutlined />}
                      loading={runMutation.isPending}
                      onClick={() => runMutation.mutate(r.id)}
                    >
                      Run Now
                    </Button>
                    <Popconfirm title="Delete synthetic monitor?" onConfirm={() => deleteMutation.mutate(r.id)}>
                      <Button size="small" danger icon={<DeleteOutlined />} />
                    </Popconfirm>
                  </Space>
                ),
              },
            ]}
          />
        )}
      </Card>

      {activeMonitor && (
        <>
          <Row gutter={[16, 16]}>
            <Col xs={12} md={6}>
              <MetricCard
                label="Uptime"
                value={stats?.uptimePct ?? null}
                decimals={1}
                suffix="%"
                tone={stats?.uptimePct != null && stats.uptimePct < 99 ? 'danger' : 'success'}
              />
            </Col>
            <Col xs={12} md={6}>
              <MetricCard
                label="P95 Latency"
                value={stats?.p95LatencyMs ?? null}
                decimals={1}
                suffix="ms"
                tone="accent"
              />
            </Col>
            <Col xs={12} md={6}>
              <MetricCard label="Total Runs" value={stats?.totalRuns ?? 0} />
            </Col>
            <Col xs={12} md={6}>
              <MetricCard
                label="Failed Runs"
                value={stats?.failedRuns ?? 0}
                tone={(stats?.failedRuns ?? 0) > 0 ? 'danger' : 'neutral'}
              />
            </Col>
          </Row>

          <Card title={`Execution History: ${activeMonitor.name}`}>
            <Table<SyntheticRunItem>
              rowKey="runId"
              loading={runsQuery.isLoading}
              dataSource={stats?.recentRuns ?? []}
              pagination={{ pageSize: 10 }}
              columns={[
                { title: 'Timestamp', dataIndex: 'timestamp', width: 185 },
                {
                  title: 'Status',
                  dataIndex: 'status',
                  width: 90,
                  render: (s: string) => <Tag color={s === 'PASS' ? 'green' : 'red'}>{s}</Tag>,
                },
                { title: 'Failure Category', dataIndex: 'failureCategory', width: 170 },
                { title: 'HTTP', dataIndex: 'httpStatus', width: 80 },
                { title: 'Latency (ms)', dataIndex: 'latencyMs', width: 115, render: (v: number) => v.toFixed(1) },
                { title: 'Step Diagnostics', dataIndex: 'stepDiagnostics', ellipsis: true },
                {
                  title: 'Trace',
                  dataIndex: 'traceId',
                  width: 100,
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
          </Card>
        </>
      )}

      <Modal
        title="New Synthetic Monitor"
        open={modalOpen}
        onCancel={() => setModalOpen(false)}
        onOk={() => form.submit()}
        confirmLoading={createMutation.isPending}
      >
        <Form
          form={form}
          layout="vertical"
          onFinish={(vals) => {
            const assertions: Record<string, unknown> = {};
            if (vals.expectedStatus) assertions.expectedStatus = vals.expectedStatus;
            if (vals.expectedText) assertions.expectedText = vals.expectedText;
            createMutation.mutate({
              name: vals.name,
              monitorType: vals.monitorType,
              targetUrl: vals.targetUrl,
              httpMethod: vals.httpMethod,
              scheduleIntervalSec: vals.scheduleIntervalSec,
              timeoutMs: vals.timeoutMs,
              assertions,
              enabled: vals.enabled,
            });
          }}
        >
          <Form.Item name="name" label="Monitor Name" rules={[{ required: true }]}>
            <Input placeholder="checkout-health-check" />
          </Form.Item>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="monitorType" label="Type" rules={[{ required: true }]}>
                <Select
                  options={[
                    { label: 'HTTP / API', value: 'HTTP' },
                    { label: 'Browser (Playwright)', value: 'BROWSER' },
                  ]}
                />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="httpMethod" label="HTTP Method">
                <Select options={[{ label: 'GET', value: 'GET' }, { label: 'POST', value: 'POST' }]} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="targetUrl" label="Target URL" rules={[{ required: true }]}>
            <Input placeholder="https://example.com/health" />
          </Form.Item>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="expectedStatus" label="Expected HTTP Status">
                <InputNumber min={100} max={599} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="scheduleIntervalSec" label="Interval (sec)">
                <InputNumber min={15} max={86400} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="expectedText" label="Expected Body Text (Browser)">
            <Input placeholder="Example Domain" />
          </Form.Item>
          <Form.Item name="timeoutMs" label="Timeout (ms)">
            <InputNumber min={1000} max={30000} style={{ width: '100%' }} />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  );
};
