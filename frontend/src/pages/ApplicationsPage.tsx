import React, { useState } from 'react';
import {
  Card, Table, Button, Space, Tag, Select, Switch, Modal, Form, Input, Typography, message, Row, Col,
} from 'antd';
import { AppstoreOutlined, CheckCircleOutlined, EnvironmentOutlined, PlusOutlined } from '@ant-design/icons';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { apiClient, ApiErrorPayload, ApplicationItem } from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { MetricCard } from '../components/MetricCard';
import { StatusBadge, StatusKind } from '../components/StatusBadge';

export const ApplicationsPage: React.FC = () => {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [envFilter, setEnvFilter] = useState<string | undefined>();
  const [includeArchived, setIncludeArchived] = useState(false);
  const [appModalOpen, setAppModalOpen] = useState(false);
  const [envModalOpen, setEnvModalOpen] = useState(false);
  const [appForm] = Form.useForm();
  const [envForm] = Form.useForm();

  const { data: environments = [] } = useQuery({
    queryKey: ['environments'],
    queryFn: apiClient.listEnvironments,
  });

  const { data: applications = [], isLoading } = useQuery({
    queryKey: ['applications', envFilter, includeArchived],
    queryFn: () => apiClient.listApplications({ environment: envFilter, includeArchived }),
  });

  const registerMutation = useMutation({
    mutationFn: apiClient.registerApplication,
    onSuccess: () => {
      message.success('Application registered');
      queryClient.invalidateQueries({ queryKey: ['applications'] });
      setAppModalOpen(false);
      appForm.resetFields();
    },
    onError: (err: ApiErrorPayload) => message.error(err.message || 'Failed to register application'),
  });

  const createEnvMutation = useMutation({
    mutationFn: (name: string) => apiClient.createEnvironment(name),
    onSuccess: () => {
      message.success('Environment created');
      queryClient.invalidateQueries({ queryKey: ['environments'] });
      setEnvModalOpen(false);
      envForm.resetFields();
    },
    onError: (err: ApiErrorPayload) => message.error(err.message || 'Failed to create environment'),
  });

  const columns = [
    {
      title: 'Application Name',
      dataIndex: 'name',
      render: (name: string, record: ApplicationItem) => (
        <Button type="link" style={{ padding: 0 }} onClick={() => navigate(`/applications/${record.id}`)}>
          {name}
        </Button>
      ),
    },
    { title: 'Service Name', dataIndex: 'serviceName', render: (s: string) => <code>{s}</code> },
    { title: 'Language', dataIndex: 'language', render: (l: string) => <Tag>{l}</Tag> },
    {
      title: 'Environments',
      dataIndex: 'environments',
      render: (envs: string[]) => envs.map((e) => <Tag key={e} color="blue">{e}</Tag>),
    },
    {
      title: 'Status',
      dataIndex: 'status',
      render: (status: string) => <StatusBadge status={status as StatusKind} />,
    },
  ];

  const activeCount = applications.filter((a) => a.status === 'ACTIVE').length;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Applications"
        subtitle="Manage monitored applications, environments, API keys, and central agent configuration"
        actions={
          <>
            <Button onClick={() => setEnvModalOpen(true)}>New Environment</Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setAppModalOpen(true)}>
              Register Application
            </Button>
          </>
        }
        filters={
          <>
            <Select
              allowClear
              placeholder="Filter by environment"
              style={{ width: 200 }}
              value={envFilter}
              onChange={setEnvFilter}
              options={environments.map((e) => ({ label: e.name, value: e.name }))}
            />
            <Space size={6}>
              <Typography.Text type="secondary" style={{ fontSize: 13 }}>
                Include Archived
              </Typography.Text>
              <Switch checked={includeArchived} onChange={setIncludeArchived} />
            </Space>
          </>
        }
      />

      <Row gutter={[16, 16]}>
        <Col xs={24} sm={8}>
          <MetricCard
            label="Registered Applications"
            value={applications.length}
            tone="accent"
            prefix={<AppstoreOutlined />}
          />
        </Col>
        <Col xs={24} sm={8}>
          <MetricCard
            label="Active Applications"
            value={activeCount}
            tone="success"
            prefix={<CheckCircleOutlined />}
          />
        </Col>
        <Col xs={24} sm={8}>
          <MetricCard
            label="Environments"
            value={environments.length}
            tone="neutral"
            prefix={<EnvironmentOutlined />}
          />
        </Col>
      </Row>

      <Card>
        <Table
          rowKey="id"
          loading={isLoading}
          dataSource={applications}
          columns={columns}
          scroll={{ x: 'max-content' }}
          pagination={{ pageSize: 10 }}
        />

      <Modal
        title="Register Application"
        open={appModalOpen}
        onCancel={() => setAppModalOpen(false)}
        onOk={() => appForm.submit()}
        confirmLoading={registerMutation.isPending}
      >
        <Form form={appForm} layout="vertical" onFinish={(vals) => registerMutation.mutate(vals)}>
          <Form.Item name="name" label="Display Name" rules={[{ required: true }]}>
            <Input placeholder="Orders Service" />
          </Form.Item>
          <Form.Item name="serviceName" label="Service Name (OTel service.name)" rules={[{ required: true }]}>
            <Input placeholder="orders-service" />
          </Form.Item>
          <Form.Item name="language" label="Language" initialValue="java" rules={[{ required: true }]}>
            <Select
              options={[
                { label: 'Java', value: 'java' },
                { label: 'Go', value: 'go' },
                { label: 'Node.js', value: 'nodejs' },
                { label: 'Python', value: 'python' },
                { label: '.NET', value: 'dotnet' },
                { label: 'Browser (RUM)', value: 'browser' },
              ]}
            />
          </Form.Item>
          <Form.Item name="environment" label="Initial Environment" initialValue="default">
            <Select options={environments.map((e) => ({ label: e.name, value: e.name }))} />
          </Form.Item>
          <Form.Item name="description" label="Description">
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title="Create Environment"
        open={envModalOpen}
        onCancel={() => setEnvModalOpen(false)}
        onOk={() => envForm.submit()}
        confirmLoading={createEnvMutation.isPending}
      >
        <Form form={envForm} layout="vertical" onFinish={(v) => createEnvMutation.mutate(v.name)}>
          <Form.Item name="name" label="Environment Name" rules={[{ required: true }]}>
            <Input placeholder="production" />
          </Form.Item>
        </Form>
      </Modal>
      </Card>
    </Space>
  );
};
