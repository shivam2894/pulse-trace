import React, { useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Form,
  Input,
  Modal,
  Select,
  Skeleton,
  Space,
  Table,
  Tag,
  Typography,
  message,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { PlusOutlined, ReloadOutlined, TeamOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { apiClient, type ApiErrorPayload, type UserSummaryItem } from '../api/client';

const { Title, Text } = Typography;

const ROLE_OPTIONS = [
  { label: 'ORG_ADMIN', value: 'ORG_ADMIN' },
  { label: 'OPERATOR', value: 'OPERATOR' },
  { label: 'DEVELOPER', value: 'DEVELOPER' },
  { label: 'VIEWER', value: 'VIEWER' },
];

export const UsersPage: React.FC = () => {
  const qc = useQueryClient();
  const [createOpen, setCreateOpen] = useState(false);
  const [editingRolesUser, setEditingRolesUser] = useState<UserSummaryItem | null>(null);
  const [selectedRoles, setSelectedRoles] = useState<string[]>([]);
  const [form] = Form.useForm();

  const { data: users, isLoading, isError, error, refetch, isFetching } = useQuery({
    queryKey: ['users'],
    queryFn: apiClient.listUsers,
  });

  const createMutation = useMutation({
    mutationFn: apiClient.createUser,
    onSuccess: () => {
      message.success('User created');
      setCreateOpen(false);
      form.resetFields();
      qc.invalidateQueries({ queryKey: ['users'] });
    },
    onError: (err: ApiErrorPayload) => message.error(err.message || 'Failed to create user'),
  });

  const roleMutation = useMutation({
    mutationFn: ({ userId, roles }: { userId: string; roles: string[] }) =>
      apiClient.updateUserRoles(userId, roles),
    onSuccess: () => {
      message.success('Roles updated');
      setEditingRolesUser(null);
      qc.invalidateQueries({ queryKey: ['users'] });
    },
    onError: (err: ApiErrorPayload) => message.error(err.message || 'Failed to update roles'),
  });

  const toggleStatusMutation = useMutation({
    mutationFn: ({ userId, active }: { userId: string; active: boolean }) =>
      active ? apiClient.disableUser(userId) : apiClient.enableUser(userId),
    onSuccess: () => {
      message.success('User status updated');
      qc.invalidateQueries({ queryKey: ['users'] });
    },
    onError: (err: ApiErrorPayload) => message.error(err.message || 'Failed to update status'),
  });

  const columns: ColumnsType<UserSummaryItem> = [
    {
      title: 'Username',
      dataIndex: 'username',
      key: 'username',
      render: (val: string, row) => (
        <Space direction="vertical" size={0}>
          <Text strong>{val}</Text>
          <Text type="secondary" style={{ fontSize: 12 }}>
            {row.displayName} {row.email ? `(${row.email})` : ''}
          </Text>
        </Space>
      ),
    },
    {
      title: 'Provider',
      dataIndex: 'authProvider',
      key: 'authProvider',
      width: 110,
      render: (val: string) => <Tag>{val}</Tag>,
    },
    {
      title: 'Roles',
      dataIndex: 'roles',
      key: 'roles',
      render: (roles: string[]) => (
        <Space size={4} wrap>
          {roles.map((r) => (
            <Tag key={r} color={r === 'ORG_ADMIN' ? 'purple' : r === 'OPERATOR' ? 'blue' : 'default'}>
              {r}
            </Tag>
          ))}
        </Space>
      ),
    },
    {
      title: 'Status',
      dataIndex: 'status',
      key: 'status',
      width: 110,
      render: (val: string) => <Tag color={val === 'ACTIVE' ? 'success' : 'error'}>{val}</Tag>,
    },
    {
      title: 'Actions',
      key: 'actions',
      width: 220,
      render: (_, row) => (
        <Space size={8}>
          <Button
            size="small"
            onClick={() => {
              setEditingRolesUser(row);
              setSelectedRoles(row.roles);
            }}
          >
            Edit Roles
          </Button>
          <Button
            size="small"
            danger={row.status === 'ACTIVE'}
            loading={toggleStatusMutation.isPending}
            onClick={() =>
              toggleStatusMutation.mutate({ userId: row.id, active: row.status === 'ACTIVE' })
            }
          >
            {row.status === 'ACTIVE' ? 'Disable' : 'Enable'}
          </Button>
        </Space>
      ),
    },
  ];

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Card>
        <Space style={{ width: '100%', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12 }}>
          <Space align="center" size={10}>
            <TeamOutlined style={{ fontSize: 22, color: 'var(--pt-accent)' }} />
            <div>
              <Title level={4} style={{ margin: 0 }}>
                Users &amp; RBAC
              </Title>
              <Text type="secondary">
                Manage organization members, standard RBAC roles, and account status
              </Text>
            </div>
          </Space>
          <Space>
            <Button icon={<ReloadOutlined />} loading={isFetching} onClick={() => refetch()}>
              Refresh
            </Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreateOpen(true)}>
              Create User
            </Button>
          </Space>
        </Space>
      </Card>

      <Card>
        {isError ? (
          <Alert
            type="error"
            showIcon
            message="Unable to load users"
            description={error instanceof Error ? error.message : 'Access denied or service error'}
          />
        ) : isLoading ? (
          <Skeleton active paragraph={{ rows: 5 }} />
        ) : (
          <Table<UserSummaryItem>
            rowKey="id"
            columns={columns}
            dataSource={users ?? []}
            pagination={{ pageSize: 15 }}
          />
        )}
      </Card>

      <Modal
        title="Create User"
        open={createOpen}
        onCancel={() => setCreateOpen(false)}
        onOk={() => form.submit()}
        confirmLoading={createMutation.isPending}
      >
        <Form
          form={form}
          layout="vertical"
          initialValues={{ authProvider: 'LOCAL', roles: ['VIEWER'] }}
          onFinish={(vals) => createMutation.mutate(vals)}
        >
          <Form.Item name="username" label="Username" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="displayName" label="Display Name">
            <Input />
          </Form.Item>
          <Form.Item name="email" label="Email">
            <Input type="email" />
          </Form.Item>
          <Form.Item name="authProvider" label="Auth Provider">
            <Select options={[{ label: 'LOCAL', value: 'LOCAL' }, { label: 'OIDC', value: 'OIDC' }]} />
          </Form.Item>
          <Form.Item name="password" label="Password (Local users, min 8 chars)">
            <Input.Password />
          </Form.Item>
          <Form.Item name="roles" label="Roles" rules={[{ required: true }]}>
            <Select mode="multiple" options={ROLE_OPTIONS} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title={editingRolesUser ? `Edit Roles — ${editingRolesUser.username}` : 'Edit Roles'}
        open={Boolean(editingRolesUser)}
        onCancel={() => setEditingRolesUser(null)}
        onOk={() => {
          if (editingRolesUser) {
            roleMutation.mutate({ userId: editingRolesUser.id, roles: selectedRoles });
          }
        }}
        confirmLoading={roleMutation.isPending}
      >
        <Select
          mode="multiple"
          style={{ width: '100%' }}
          value={selectedRoles}
          onChange={setSelectedRoles}
          options={ROLE_OPTIONS}
        />
      </Modal>
    </Space>
  );
};
