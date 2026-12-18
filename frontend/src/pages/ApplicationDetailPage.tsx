import React, { useEffect, useState } from 'react';
import {
  Card, Tabs, Table, Button, Space, Tag, Modal, Form, Input, Select, Switch, InputNumber,
  Alert, Typography, Popconfirm, message,
} from 'antd';
import { ArrowLeftOutlined, KeyOutlined, PlusOutlined } from '@ant-design/icons';
import { useParams, useNavigate } from 'react-router-dom';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { apiClient, ApiErrorPayload, ApiKeySummary, CreateApiKeyResponse } from '../api/client';
import { StatusBadge, StatusKind } from '../components/StatusBadge';
import { PolyglotOnboardingPanel } from '../components/PolyglotOnboardingPanel';

export const ApplicationDetailPage: React.FC = () => {
  const { applicationId = '' } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  const [keyModalOpen, setKeyModalOpen] = useState(false);
  const [createdKey, setCreatedKey] = useState<CreateApiKeyResponse | null>(null);
  const [selectedEnv, setSelectedEnv] = useState('default');
  const [keyForm] = Form.useForm();
  const [cfgForm] = Form.useForm();

  const { data: app, isLoading } = useQuery({
    queryKey: ['application', applicationId],
    queryFn: () => apiClient.getApplication(applicationId),
    enabled: Boolean(applicationId),
  });

  const { data: environments = [] } = useQuery({
    queryKey: ['environments'],
    queryFn: apiClient.listEnvironments,
  });

  const { data: apiKeys = [] } = useQuery({
    queryKey: ['apiKeys', applicationId],
    queryFn: () => apiClient.listApiKeys(applicationId),
    enabled: Boolean(applicationId),
  });

  const { data: agents = [] } = useQuery({
    queryKey: ['agents', applicationId],
    queryFn: () => apiClient.listAgents(applicationId),
    enabled: Boolean(applicationId),
  });

  const { data: config } = useQuery({
    queryKey: ['agentConfig', applicationId, selectedEnv],
    queryFn: () => apiClient.getAgentConfig(applicationId, selectedEnv),
    enabled: Boolean(applicationId && selectedEnv),
  });

  useEffect(() => {
    if (config) {
      cfgForm.setFieldsValue({
        samplingRate: config.samplingRate,
        slowRequestThresholdMs: config.slowRequestThresholdMs,
        captureSqlParameters: config.captureSqlParameters,
        urlNormalizationRules: config.urlNormalizationRules.join('\n'),
      });
    }
  }, [config, cfgForm]);

  const associateEnvMutation = useMutation({
    mutationFn: (envName: string) => apiClient.associateEnvironment(applicationId, envName),
    onSuccess: () => {
      message.success('Environment associated');
      queryClient.invalidateQueries({ queryKey: ['application', applicationId] });
    },
    onError: (err: ApiErrorPayload) => message.error(err.message),
  });

  const archiveMutation = useMutation({
    mutationFn: () => apiClient.archiveApplication(applicationId),
    onSuccess: () => {
      message.success('Application archived');
      queryClient.invalidateQueries({ queryKey: ['applications'] });
      navigate('/applications');
    },
  });

  const createKeyMutation = useMutation({
    mutationFn: (vals: { label: string; environmentName?: string }) => apiClient.createApiKey(applicationId, vals),
    onSuccess: (res) => {
      setCreatedKey(res);
      setKeyModalOpen(false);
      keyForm.resetFields();
      queryClient.invalidateQueries({ queryKey: ['apiKeys', applicationId] });
    },
    onError: (err: ApiErrorPayload) => message.error(err.message),
  });

  const revokeKeyMutation = useMutation({
    mutationFn: (keyId: string) => apiClient.revokeApiKey(keyId),
    onSuccess: () => {
      message.success('API key revoked');
      queryClient.invalidateQueries({ queryKey: ['apiKeys', applicationId] });
    },
  });

  const updateConfigMutation = useMutation({
    mutationFn: (vals: {
      samplingRate: number;
      slowRequestThresholdMs: number;
      captureSqlParameters: boolean;
      urlNormalizationRules: string;
    }) =>
      apiClient.updateAgentConfig(applicationId, selectedEnv, {
        samplingRate: vals.samplingRate,
        slowRequestThresholdMs: vals.slowRequestThresholdMs,
        captureSqlParameters: vals.captureSqlParameters,
        urlNormalizationRules: vals.urlNormalizationRules
          ? vals.urlNormalizationRules.split('\n').map((s) => s.trim()).filter(Boolean)
          : [],
      }),
    onSuccess: () => {
      message.success('Agent configuration updated & ETag rotated');
      queryClient.invalidateQueries({ queryKey: ['agentConfig', applicationId, selectedEnv] });
    },
    onError: (err: ApiErrorPayload) => message.error(err.message),
  });

  if (isLoading || !app) {
    return <Card loading={isLoading}>Loading application...</Card>;
  }

  return (
    <Space direction="vertical" size="large" style={{ width: '100%' }}>
      <Card>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <Space>
            <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/applications')}>
              Back
            </Button>
            <div>
              <Space size={10} align="center">
                <Typography.Title level={3} style={{ margin: 0 }}>
                  {app.name}
                </Typography.Title>
                <StatusBadge status={app.status as StatusKind} />
              </Space>
              <Typography.Text type="secondary">
                Service: <code>{app.serviceName}</code> · Language: {app.language}
              </Typography.Text>
            </div>
          </Space>
          <Space>
            <Select
              placeholder="Associate environment"
              style={{ width: 180 }}
              onSelect={(val: string) => associateEnvMutation.mutate(val)}
              options={environments.map((e) => ({ label: e.name, value: e.name }))}
            />
            {app.status === 'ACTIVE' && (
              <Popconfirm title="Archive this application?" onConfirm={() => archiveMutation.mutate()}>
                <Button danger>Archive</Button>
              </Popconfirm>
            )}
          </Space>
        </div>
        <div style={{ marginTop: 12 }}>
          <Typography.Text strong>Environments: </Typography.Text>
          {app.environments.map((e) => (
            <Tag key={e} color="blue">{e}</Tag>
          ))}
        </div>
      </Card>

      {createdKey && (
        <Alert
          type="warning"
          showIcon
          closable
          onClose={() => setCreatedKey(null)}
          message="Copy your API Key now — it will never be displayed again"
          description={
            <Typography.Paragraph copyable code style={{ margin: 0 }}>
              {createdKey.rawKey}
            </Typography.Paragraph>
          }
        />
      )}

      <Card>
        <Tabs
          items={[
            {
              key: 'keys',
              label: 'API Keys',
              children: (
                <>
                  <div style={{ marginBottom: 16, display: 'flex', justifyContent: 'flex-end' }}>
                    <Button type="primary" icon={<KeyOutlined />} onClick={() => setKeyModalOpen(true)}>
                      Generate API Key
                    </Button>
                  </div>
                  <Table
                    rowKey="id"
                    dataSource={apiKeys}
                    pagination={false}
                    columns={[
                      { title: 'Label', dataIndex: 'label' },
                      { title: 'Prefix', dataIndex: 'keyPrefix', render: (p: string) => <code>{p}...</code> },
                      { title: 'Environment', dataIndex: 'environmentName', render: (e?: string) => e || 'ALL' },
                      {
                        title: 'Status',
                        dataIndex: 'status',
                        render: (s: string) => <Tag color={s === 'ACTIVE' ? 'green' : 'red'}>{s}</Tag>,
                      },
                      {
                        title: 'Action',
                        render: (_: unknown, r: ApiKeySummary) =>
                          r.status === 'ACTIVE' ? (
                            <Popconfirm title="Revoke API key?" onConfirm={() => revokeKeyMutation.mutate(r.id)}>
                              <Button size="small" danger>Revoke</Button>
                            </Popconfirm>
                          ) : null,
                      },
                    ]}
                  />
                </>
              ),
            },
            {
              key: 'agents',
              label: `Agent Instances (${agents.length})`,
              children: (
                <Table
                  rowKey="id"
                  dataSource={agents}
                  pagination={false}
                  columns={[
                    { title: 'Instance ID', dataIndex: 'instanceId', render: (v: string) => <code>{v}</code> },
                    { title: 'Environment', dataIndex: 'environmentName', render: (e: string) => <Tag>{e}</Tag> },
                    { title: 'Host', dataIndex: 'hostName' },
                    { title: 'Agent Version', dataIndex: 'agentVersion' },
                    { title: 'Runtime', dataIndex: 'runtimeVersion' },
                    {
                      title: 'Status',
                      dataIndex: 'status',
                      render: (s: string) => {
                        const color = s === 'ONLINE' ? 'green' : s === 'STALE' ? 'orange' : 'red';
                        return <Tag color={color}>{s}</Tag>;
                      },
                    },
                    { title: 'Last Heartbeat', dataIndex: 'lastHeartbeatAt' },
                  ]}
                />
              ),
            },
            {
              key: 'config',
              label: 'Central Configuration',
              children: (
                <Space direction="vertical" style={{ width: '100%', maxWidth: 560 }}>
                  <Space>
                    <Typography.Text strong>Environment:</Typography.Text>
                    <Select
                      value={selectedEnv}
                      onChange={setSelectedEnv}
                      style={{ width: 180 }}
                      options={(app.environments.length ? app.environments : ['default']).map((e) => ({
                        label: e,
                        value: e,
                      }))}
                    />
                    {config && <Tag color="purple">ETag: {config.versionEtag}</Tag>}
                  </Space>
                  <Form form={cfgForm} layout="vertical" onFinish={(v) => updateConfigMutation.mutate(v)}>
                    <Form.Item name="samplingRate" label="Sampling Rate (0.0 – 1.0)" rules={[{ required: true }]}>
                      <InputNumber min={0} max={1} step={0.05} style={{ width: '100%' }} />
                    </Form.Item>
                    <Form.Item name="slowRequestThresholdMs" label="Slow Request Threshold (ms)" rules={[{ required: true }]}>
                      <InputNumber min={1} style={{ width: '100%' }} />
                    </Form.Item>
                    <Form.Item name="captureSqlParameters" label="Capture SQL Parameters" valuePropName="checked">
                      <Switch />
                    </Form.Item>
                    <Form.Item name="urlNormalizationRules" label="URL Normalization Rules (one per line)">
                      <Input.TextArea rows={3} placeholder="/api/orders/*" />
                    </Form.Item>
                    <Button type="primary" htmlType="submit" icon={<PlusOutlined />} loading={updateConfigMutation.isPending}>
                      Save Configuration
                    </Button>
                  </Form>
                </Space>
              ),
            },
            {
              key: 'onboarding',
              label: 'OTel Onboarding',
              children: (
                <PolyglotOnboardingPanel
                  serviceName={app.serviceName}
                  defaultLanguage={app.language}
                  environment={selectedEnv}
                />
              ),
            },
          ]}
        />
      </Card>

      <Modal
        title="Generate API Key"
        open={keyModalOpen}
        onCancel={() => setKeyModalOpen(false)}
        onOk={() => keyForm.submit()}
        confirmLoading={createKeyMutation.isPending}
      >
        <Form form={keyForm} layout="vertical" onFinish={(v) => createKeyMutation.mutate(v)}>
          <Form.Item name="label" label="Key Label" rules={[{ required: true }]}>
            <Input placeholder="prod-tomcat-nodes" />
          </Form.Item>
          <Form.Item name="environmentName" label="Scope to Environment (Optional)">
            <Select
              allowClear
              placeholder="All environments"
              options={environments.map((e) => ({ label: e.name, value: e.name }))}
            />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  );
};
