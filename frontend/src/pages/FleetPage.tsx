import React, { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Descriptions,
  Drawer,
  Input,
  InputNumber,
  Modal,
  Progress,
  Row,
  Select,
  Space,
  Statistic,
  Switch,
  Table,
  Tabs,
  Tag,
  Typography,
  message,
} from 'antd';
import {
  CheckCircleOutlined,
  CloseCircleOutlined,
  PauseCircleOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
  RollbackOutlined,
  SearchOutlined,
  SettingOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { apiClient, FleetRolloutSummary, UnifiedFleetAgentItem } from '../api/client';

const CONNECTION_COLORS: Record<string, string> = {
  ONLINE: 'green',
  CONNECTED: 'green',
  STALE: 'orange',
  OFFLINE: 'red',
};

const CONFIG_STATUS_COLORS: Record<string, string> = {
  APPLIED: 'green',
  APPLYING: 'processing',
  FAILED: 'red',
  UNSET: 'default',
};

const ROLLOUT_STATUS_COLORS: Record<string, string> = {
  READY: 'blue',
  RUNNING: 'processing',
  PAUSED: 'orange',
  SUCCEEDED: 'green',
  FAILED: 'red',
  ROLLING_BACK: 'warning',
  ROLLED_BACK: 'volcano',
  CANCELLED: 'default',
};

export const FleetPage: React.FC<{ permissions?: string[] }> = ({ permissions }) => {
  const qc = useQueryClient();
  const [search, setSearch] = useState('');
  const [agentType, setAgentType] = useState('ALL');
  const [statusFilter, setStatusFilter] = useState('ALL');
  const [selectedAgentId, setSelectedAgentId] = useState<string | null>(null);
  const [configDraft, setConfigDraft] = useState('');
  const [activeTab, setActiveTab] = useState('inventory');
  const [rolloutModalOpen, setRolloutModalOpen] = useState(false);
  const [selectedRolloutId, setSelectedRolloutId] = useState<string | null>(null);
  const [rolloutName, setRolloutName] = useState('');
  const [rolloutAgentType, setRolloutAgentType] = useState<string>('OTEL_COLLECTOR');
  const [rolloutYaml, setRolloutYaml] = useState('');
  const [rolloutAutoRollback, setRolloutAutoRollback] = useState(true);
  const [rolloutObservationSec, setRolloutObservationSec] = useState(30);
  const [rolloutStartNow, setRolloutStartNow] = useState(true);

  const canManageConfig = !permissions || permissions.includes('AGENT_CONFIG_MANAGE');

  const { data, isLoading, isError, error, refetch } = useQuery({
    queryKey: ['fleet', 'agents', search, agentType, statusFilter],
    queryFn: () => apiClient.listFleetAgents({ search, agentType, status: statusFilter }),
    refetchInterval: 15000,
  });

  const { data: detail, isLoading: detailLoading } = useQuery({
    queryKey: ['fleet', 'agent', selectedAgentId],
    queryFn: () => apiClient.getFleetAgent(selectedAgentId!),
    enabled: !!selectedAgentId,
  });

  useEffect(() => {
    if (detail) {
      setConfigDraft(detail.desiredConfigYaml || detail.effectiveConfigYaml || '');
    }
  }, [detail]);

  const updateConfigMutation = useMutation({
    mutationFn: ({ id, yaml }: { id: string; yaml: string }) =>
      apiClient.updateFleetAgentConfig(id, yaml),
    onSuccess: () => {
      message.success('Desired configuration queued for delivery');
      qc.invalidateQueries({ queryKey: ['fleet'] });
    },
    onError: (err: Error) => {
      message.error(err.message || 'Failed to update configuration');
    },
  });

  const { data: rollouts = [], isLoading: rolloutsLoading } = useQuery({
    queryKey: ['fleet', 'rollouts'],
    queryFn: () => apiClient.listFleetRollouts(),
    refetchInterval: 5000,
  });

  const { data: rolloutDetail } = useQuery({
    queryKey: ['fleet', 'rollout', selectedRolloutId],
    queryFn: () => apiClient.getFleetRollout(selectedRolloutId!),
    enabled: !!selectedRolloutId,
    refetchInterval: 5000,
  });

  const createRolloutMutation = useMutation({
    mutationFn: () =>
      apiClient.createFleetRollout({
        name: rolloutName.trim(),
        agentType: rolloutAgentType === 'ALL' ? undefined : rolloutAgentType,
        configYaml: rolloutYaml,
        autoRollback: rolloutAutoRollback,
        observationSeconds: rolloutObservationSec,
        startImmediately: rolloutStartNow,
      }),
    onSuccess: (created) => {
      message.success(`Canary rollout "${created.name}" (${created.status})`);
      setRolloutModalOpen(false);
      setRolloutName('');
      setRolloutYaml('');
      setSelectedRolloutId(created.id);
      qc.invalidateQueries({ queryKey: ['fleet'] });
    },
    onError: (err: Error) => message.error(err.message || 'Failed to create rollout'),
  });

  const rolloutActionMutation = useMutation({
    mutationFn: ({ id, action }: { id: string; action: 'start' | 'pause' | 'resume' | 'cancel' | 'rollback' }) => {
      switch (action) {
        case 'start':
          return apiClient.startFleetRollout(id);
        case 'pause':
          return apiClient.pauseFleetRollout(id);
        case 'resume':
          return apiClient.resumeFleetRollout(id);
        case 'cancel':
          return apiClient.cancelFleetRollout(id);
        case 'rollback':
          return apiClient.rollbackFleetRollout(id, 'Manual rollback from Fleet UI');
      }
    },
    onSuccess: (res) => {
      message.success(`Rollout updated: ${res.status}`);
      qc.invalidateQueries({ queryKey: ['fleet'] });
    },
    onError: (err: Error) => message.error(err.message || 'Rollout action failed'),
  });

  const overview = data?.overview;
  const agents = data?.agents || [];

  const columns = [
    {
      title: 'Agent Name',
      dataIndex: 'agentName',
      key: 'agentName',
      render: (_: unknown, record: UnifiedFleetAgentItem) => (
        <Space direction="vertical" size={0}>
          <Typography.Text strong>{record.agentName}</Typography.Text>
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            {record.instanceUid}
          </Typography.Text>
        </Space>
      ),
    },
    {
      title: 'Type / Protocol',
      key: 'type',
      render: (_: unknown, record: UnifiedFleetAgentItem) => (
        <Space size={4} wrap>
          <Tag color={record.protocol === 'OPAMP' ? 'blue' : 'purple'}>{record.agentType}</Tag>
          <Tag>{record.protocol}</Tag>
        </Space>
      ),
    },
    {
      title: 'Application / Service',
      key: 'service',
      render: (_: unknown, record: UnifiedFleetAgentItem) => (
        <span>{record.applicationName || record.serviceIdentity || '—'}</span>
      ),
    },
    {
      title: 'Environment',
      dataIndex: 'environmentName',
      key: 'environmentName',
      render: (v: string | null | undefined) => v || 'default',
    },
    {
      title: 'Version',
      dataIndex: 'agentVersion',
      key: 'agentVersion',
      render: (v: string | null | undefined) => v || 'unknown',
    },
    {
      title: 'Connection',
      dataIndex: 'connectionStatus',
      key: 'connectionStatus',
      render: (status: string) => (
        <Tag color={CONNECTION_COLORS[status] || 'default'}>{status}</Tag>
      ),
    },
    {
      title: 'Config Status',
      dataIndex: 'configStatus',
      key: 'configStatus',
      render: (status: string) => (
        <Tag color={CONFIG_STATUS_COLORS[status] || 'default'}>{status}</Tag>
      ),
    },
    {
      title: 'Last Seen',
      dataIndex: 'lastSeenAt',
      key: 'lastSeenAt',
      render: (ts: string) => (ts ? new Date(ts).toLocaleString() : '—'),
    },
  ];

  const capabilityTags = detail?.capabilities
    ? Object.entries(detail.capabilities)
        .filter(([k, v]) => k !== 'rawBitmask' && v === true)
        .map(([k]) => k)
    : [];

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Row gutter={[16, 16]}>
        <Col xs={24} sm={12} md={6}>
          <Card size="small">
            <Statistic title="Total Agents" value={overview?.totalAgents ?? 0} />
          </Card>
        </Col>
        <Col xs={24} sm={12} md={6}>
          <Card size="small">
            <Statistic
              title="Online / Connected"
              value={overview?.onlineAgents ?? 0}
              prefix={<CheckCircleOutlined style={{ color: '#52c41a' }} />}
            />
          </Card>
        </Col>
        <Col xs={24} sm={12} md={6}>
          <Card size="small">
            <Statistic
              title="Stale / Offline"
              value={(overview?.staleAgents ?? 0) + (overview?.offlineAgents ?? 0)}
              prefix={<WarningOutlined style={{ color: '#faad14' }} />}
            />
          </Card>
        </Col>
        <Col xs={24} sm={12} md={6}>
          <Card size="small">
            <Statistic
              title="Config Failures"
              value={overview?.configFailures ?? 0}
              prefix={<CloseCircleOutlined style={{ color: '#ff4d4f' }} />}
            />
          </Card>
        </Col>
      </Row>

      {overview && Object.keys(overview.byType || {}).length > 0 && (
        <Card size="small">
          <Space wrap size={8}>
            <Typography.Text type="secondary">Distribution:</Typography.Text>
            {Object.entries(overview.byType).map(([type, count]) => (
              <Tag key={type} color="geekblue">
                {type}: {count}
              </Tag>
            ))}
          </Space>
        </Card>
      )}

      {isError && (
        <Alert
          type="error"
          showIcon
          message="Failed to load fleet inventory"
          description={(error as Error)?.message || 'Unknown error'}
        />
      )}

      <Tabs
        activeKey={activeTab}
        onChange={setActiveTab}
        items={[
          {
            key: 'inventory',
            label: `Agent Inventory (${agents.length})`,
            children: (
              <Card
                title="Unified Agent Fleet Inventory"
                extra={
                  <Space wrap>
                    <Input
                      allowClear
                      placeholder="Search name, UID, host, service..."
                      prefix={<SearchOutlined />}
                      value={search}
                      onChange={(e) => setSearch(e.target.value)}
                      style={{ width: 240 }}
                    />
                    <Select
                      value={agentType}
                      onChange={setAgentType}
                      style={{ width: 170 }}
                      options={[
                        { label: 'All Agent Types', value: 'ALL' },
                        { label: 'Java Agent', value: 'JAVA_AGENT' },
                        { label: 'OTel Supervisor', value: 'OTEL_SUPERVISOR' },
                        { label: 'OTel Collector', value: 'OTEL_COLLECTOR' },
                        { label: 'OBI Sidecar', value: 'OBI_SIDECAR' },
                      ]}
                    />
                    <Select
                      value={statusFilter}
                      onChange={setStatusFilter}
                      style={{ width: 150 }}
                      options={[
                        { label: 'All Statuses', value: 'ALL' },
                        { label: 'Connected', value: 'CONNECTED' },
                        { label: 'Online', value: 'ONLINE' },
                        { label: 'Stale', value: 'STALE' },
                        { label: 'Offline', value: 'OFFLINE' },
                      ]}
                    />
                    <Button icon={<ReloadOutlined />} onClick={() => refetch()}>
                      Refresh
                    </Button>
                  </Space>
                }
              >
                <Table
                  rowKey="id"
                  loading={isLoading}
                  dataSource={agents}
                  columns={columns}
                  pagination={{ pageSize: 15 }}
                  onRow={(record) => ({
                    onClick: () => setSelectedAgentId(record.id),
                    style: { cursor: 'pointer' },
                  })}
                />
              </Card>
            ),
          },
          {
            key: 'rollouts',
            label: `Canary Rollouts (${rollouts.length})`,
            children: (
              <Card
                title="OpAMP Staged Canary Rollouts (10% → 50% → 100%)"
                extra={
                  canManageConfig ? (
                    <Button
                      type="primary"
                      icon={<PlusOutlined />}
                      onClick={() => setRolloutModalOpen(true)}
                    >
                      New Canary Rollout
                    </Button>
                  ) : null
                }
              >
                <Table<FleetRolloutSummary>
                  rowKey="id"
                  loading={rolloutsLoading}
                  dataSource={rollouts}
                  pagination={{ pageSize: 10 }}
                  onRow={(record) => ({
                    onClick: () => setSelectedRolloutId(record.id),
                    style: { cursor: 'pointer' },
                  })}
                  columns={[
                    { title: 'Rollout Name', dataIndex: 'name', key: 'name' },
                    {
                      title: 'Status',
                      dataIndex: 'status',
                      key: 'status',
                      render: (val: string) => (
                        <Tag color={ROLLOUT_STATUS_COLORS[val] || 'default'}>{val}</Tag>
                      ),
                    },
                    {
                      title: 'Wave',
                      key: 'wave',
                      render: (_: unknown, r: FleetRolloutSummary) =>
                        `Wave ${r.currentWave}/${r.wavePercentages?.length || 3} (${r.wavePercentages?.join(' → ')}%)`,
                    },
                    {
                      title: 'Progress',
                      key: 'progress',
                      render: (_: unknown, r: FleetRolloutSummary) => {
                        const pct = r.totalTargets > 0 ? Math.round((r.healthyTargets / r.totalTargets) * 100) : 0;
                        return (
                          <Space>
                            <Progress percent={pct} size="small" style={{ width: 110 }} />
                            <Typography.Text type="secondary">
                              {r.healthyTargets}/{r.totalTargets} healthy
                            </Typography.Text>
                          </Space>
                        );
                      },
                    },
                    {
                      title: 'Actions',
                      key: 'actions',
                      render: (_: unknown, r: FleetRolloutSummary) =>
                        canManageConfig ? (
                          <Space size={4} onClick={(e) => e.stopPropagation()}>
                            {r.status === 'READY' && (
                              <Button
                                size="small"
                                type="primary"
                                icon={<PlayCircleOutlined />}
                                onClick={() => rolloutActionMutation.mutate({ id: r.id, action: 'start' })}
                              >
                                Start
                              </Button>
                            )}
                            {r.status === 'RUNNING' && (
                              <Button
                                size="small"
                                icon={<PauseCircleOutlined />}
                                onClick={() => rolloutActionMutation.mutate({ id: r.id, action: 'pause' })}
                              >
                                Pause
                              </Button>
                            )}
                            {r.status === 'PAUSED' && (
                              <Button
                                size="small"
                                type="primary"
                                icon={<PlayCircleOutlined />}
                                onClick={() => rolloutActionMutation.mutate({ id: r.id, action: 'resume' })}
                              >
                                Resume
                              </Button>
                            )}
                            {(r.status === 'RUNNING' || r.status === 'PAUSED' || r.status === 'SUCCEEDED') && (
                              <Button
                                size="small"
                                danger
                                icon={<RollbackOutlined />}
                                onClick={() => rolloutActionMutation.mutate({ id: r.id, action: 'rollback' })}
                              >
                                Rollback
                              </Button>
                            )}
                          </Space>
                        ) : null,
                    },
                  ]}
                />
              </Card>
            ),
          },
        ]}
      />

      <Modal
        title="Create OpAMP Canary Rollout (10% → 50% → 100%)"
        open={rolloutModalOpen}
        onCancel={() => setRolloutModalOpen(false)}
        onOk={() => createRolloutMutation.mutate()}
        confirmLoading={createRolloutMutation.isPending}
        okButtonProps={{ disabled: !rolloutName.trim() || !rolloutYaml.trim() }}
        width={680}
      >
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <Input
            placeholder="Rollout name (e.g. Enable tail sampling processor)"
            value={rolloutName}
            onChange={(e) => setRolloutName(e.target.value)}
          />
          <Space wrap>
            <Select
              value={rolloutAgentType}
              onChange={setRolloutAgentType}
              style={{ width: 200 }}
              options={[
                { label: 'OTel Collector', value: 'OTEL_COLLECTOR' },
                { label: 'OTel Supervisor', value: 'OTEL_SUPERVISOR' },
                { label: 'OBI Sidecar', value: 'OBI_SIDECAR' },
                { label: 'All OpAMP Agents', value: 'ALL' },
              ]}
            />
            <Space>
              <Typography.Text>Observation (sec):</Typography.Text>
              <InputNumber min={5} max={3600} value={rolloutObservationSec} onChange={(v) => setRolloutObservationSec(v || 30)} />
            </Space>
            <Space>
              <Typography.Text>Auto-Rollback:</Typography.Text>
              <Switch checked={rolloutAutoRollback} onChange={setRolloutAutoRollback} />
            </Space>
            <Space>
              <Typography.Text>Start Immediately:</Typography.Text>
              <Switch checked={rolloutStartNow} onChange={setRolloutStartNow} />
            </Space>
          </Space>
          <Input.TextArea
            rows={10}
            value={rolloutYaml}
            onChange={(e) => setRolloutYaml(e.target.value)}
            placeholder="Paste OpenTelemetry Collector YAML configuration..."
            style={{ fontFamily: 'monospace', fontSize: 12 }}
          />
        </Space>
      </Modal>

      <Drawer
        title={rolloutDetail ? `Rollout — ${rolloutDetail.name}` : 'Rollout Details'}
        open={!!selectedRolloutId}
        onClose={() => setSelectedRolloutId(null)}
        width={720}
      >
        {rolloutDetail && (
          <Space direction="vertical" size={16} style={{ width: '100%' }}>
            {(rolloutDetail.failureReason || rolloutDetail.validationError) && (
              <Alert
                type="error"
                showIcon
                message="Rollout Failure / Rollback Reason"
                description={rolloutDetail.failureReason || rolloutDetail.validationError}
              />
            )}
            <Descriptions bordered size="small" column={2}>
              <Descriptions.Item label="Status">
                <Tag color={ROLLOUT_STATUS_COLORS[rolloutDetail.status] || 'default'}>
                  {rolloutDetail.status}
                </Tag>
              </Descriptions.Item>
              <Descriptions.Item label="Current Wave">
                {rolloutDetail.currentWave} / {rolloutDetail.wavePercentages.length}
              </Descriptions.Item>
              <Descriptions.Item label="Healthy / Failed / Rolled Back">
                {rolloutDetail.healthyTargets} / {rolloutDetail.failedTargets} / {rolloutDetail.rolledBackTargets}
              </Descriptions.Item>
              <Descriptions.Item label="Auto-Rollback">
                {rolloutDetail.autoRollback ? 'Enabled' : 'Disabled'}
              </Descriptions.Item>
            </Descriptions>
            <Table
              rowKey="id"
              size="small"
              pagination={false}
              dataSource={rolloutDetail.targets}
              columns={[
                { title: 'Wave', dataIndex: 'waveNumber', key: 'waveNumber', width: 70 },
                { title: 'Instance UID', dataIndex: 'instanceUid', key: 'instanceUid' },
                {
                  title: 'Status',
                  dataIndex: 'targetStatus',
                  key: 'targetStatus',
                  render: (s: string) => <Tag color={ROLLOUT_STATUS_COLORS[s] || CONFIG_STATUS_COLORS[s] || 'default'}>{s}</Tag>,
                },
                { title: 'Error', dataIndex: 'lastError', key: 'lastError', render: (e?: string | null) => e || '—' },
              ]}
            />
          </Space>
        )}
      </Drawer>

      <Drawer
        title={detail ? `Agent Details — ${detail.agentName}` : 'Agent Details'}
        open={!!selectedAgentId}
        onClose={() => setSelectedAgentId(null)}
        width={680}
        loading={detailLoading}
      >
        {detail && (
          <Space direction="vertical" size={16} style={{ width: '100%' }}>
            {detail.configStatus === 'FAILED' && detail.lastConfigError && (
              <Alert
                type="error"
                showIcon
                message="Configuration Application Failed"
                description={detail.lastConfigError}
              />
            )}

            <Descriptions bordered size="small" column={2}>
              <Descriptions.Item label="Instance UID" span={2}>
                <Typography.Text code>{detail.instanceUid}</Typography.Text>
              </Descriptions.Item>
              <Descriptions.Item label="Agent Type">{detail.agentType}</Descriptions.Item>
              <Descriptions.Item label="Protocol">{detail.protocol}</Descriptions.Item>
              <Descriptions.Item label="Connection">
                <Tag color={CONNECTION_COLORS[detail.connectionStatus] || 'default'}>
                  {detail.connectionStatus}
                </Tag>
              </Descriptions.Item>
              <Descriptions.Item label="Health">{detail.healthStatus}</Descriptions.Item>
              <Descriptions.Item label="Service">{detail.serviceIdentity || '—'}</Descriptions.Item>
              <Descriptions.Item label="Environment">{detail.environmentName || 'default'}</Descriptions.Item>
              <Descriptions.Item label="Host">{detail.hostName || '—'}</Descriptions.Item>
              <Descriptions.Item label="Version">{detail.agentVersion || 'unknown'}</Descriptions.Item>
              <Descriptions.Item label="Platform" span={2}>
                {detail.runtimePlatform || '—'}
              </Descriptions.Item>
              <Descriptions.Item label="Config Status">
                <Tag color={CONFIG_STATUS_COLORS[detail.configStatus] || 'default'}>
                  {detail.configStatus}
                </Tag>
              </Descriptions.Item>
              <Descriptions.Item label="Last Seen">
                {detail.lastSeenAt ? new Date(detail.lastSeenAt).toLocaleString() : '—'}
              </Descriptions.Item>
              <Descriptions.Item label="Desired Hash" span={2}>
                <Typography.Text code>{detail.desiredConfigHash || '—'}</Typography.Text>
              </Descriptions.Item>
              <Descriptions.Item label="Effective Hash" span={2}>
                <Typography.Text code>{detail.effectiveConfigHash || '—'}</Typography.Text>
              </Descriptions.Item>
            </Descriptions>

            <Card size="small" title="Reported Capabilities">
              <Space wrap>
                {capabilityTags.length > 0 ? (
                  capabilityTags.map((cap) => (
                    <Tag key={cap} color="cyan">
                      {cap}
                    </Tag>
                  ))
                ) : (
                  <Typography.Text type="secondary">No capabilities reported</Typography.Text>
                )}
              </Space>
            </Card>

            {detail.protocol === 'OPAMP' ? (
              <Card
                size="small"
                title={
                  <Space>
                    <SettingOutlined />
                    <span>Remote Configuration (YAML)</span>
                  </Space>
                }
                extra={
                  canManageConfig ? (
                    <Button
                      type="primary"
                      size="small"
                      loading={updateConfigMutation.isPending}
                      disabled={!configDraft.trim()}
                      onClick={() => updateConfigMutation.mutate({ id: detail.id, yaml: configDraft })}
                    >
                      Push Desired Config
                    </Button>
                  ) : (
                    <Tag>Read-Only</Tag>
                  )
                }
              >
                <Input.TextArea
                  rows={12}
                  value={configDraft}
                  onChange={(e) => setConfigDraft(e.target.value)}
                  disabled={!canManageConfig}
                  placeholder="Enter OpenTelemetry Collector YAML configuration..."
                  style={{ fontFamily: 'monospace', fontSize: 12 }}
                />
              </Card>
            ) : (
              <Alert
                type="info"
                showIcon
                message="Java Agent HTTP/ETag Polling"
                description="This Java Agent uses HTTP heartbeat and ETag polling. Manage its sampling and SQL thresholds from the Applications detail view."
              />
            )}
          </Space>
        )}
      </Drawer>
    </Space>
  );
};
