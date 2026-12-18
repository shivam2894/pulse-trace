import React, { useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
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
  CopyOutlined,
  DeleteOutlined,
  KeyOutlined,
  PlusOutlined,
  ReloadOutlined,
  SafetyCertificateOutlined,
  SyncOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  apiClient,
  type CreatedScimTokenResponse,
  type SamlIdpItem,
  type ScimTokenItem,
} from '../api/client';

const { Text } = Typography;

export const IdentityPage: React.FC = () => {
  const qc = useQueryClient();
  const [samlModalOpen, setSamlModalOpen] = useState(false);
  const [editingIdp, setEditingIdp] = useState<SamlIdpItem | null>(null);
  const [rotateCertTarget, setRotateCertTarget] = useState<SamlIdpItem | null>(null);
  const [scimModalOpen, setScimModalOpen] = useState(false);
  const [revealedToken, setRevealedToken] = useState<CreatedScimTokenResponse | null>(null);

  const [samlForm] = Form.useForm();
  const [certForm] = Form.useForm();
  const [scimForm] = Form.useForm();

  const samlQuery = useQuery({
    queryKey: ['identity', 'saml'],
    queryFn: apiClient.listSamlProviders,
  });

  const scimQuery = useQuery({
    queryKey: ['identity', 'scim', 'tokens'],
    queryFn: apiClient.listScimTokens,
  });

  const saveSamlMutation = useMutation({
    mutationFn: (vals: Record<string, unknown>) => {
      let roleMappings: Record<string, string> = {};
      if (typeof vals.roleMappingsJson === 'string' && vals.roleMappingsJson.trim()) {
        roleMappings = JSON.parse(vals.roleMappingsJson);
      }
      const payload = {
        displayName: String(vals.displayName || ''),
        idpEntityId: String(vals.idpEntityId || ''),
        idpSsoUrl: String(vals.idpSsoUrl || ''),
        idpMetadataUrl: vals.idpMetadataUrl ? String(vals.idpMetadataUrl) : undefined,
        idpSigningCertPem: String(vals.idpSigningCertPem || ''),
        spEntityId: vals.spEntityId ? String(vals.spEntityId) : undefined,
        roleMappings,
        defaultRole: String(vals.defaultRole || 'VIEWER'),
        jitProvisioning: Boolean(vals.jitProvisioning),
        allowIdpInitiated: Boolean(vals.allowIdpInitiated),
        enabled: vals.enabled === undefined ? true : Boolean(vals.enabled),
      };
      return editingIdp
        ? apiClient.updateSamlProvider(editingIdp.id, payload)
        : apiClient.createSamlProvider(payload);
    },
    onSuccess: () => {
      message.success(editingIdp ? 'SAML IdP updated' : 'SAML IdP created');
      setSamlModalOpen(false);
      setEditingIdp(null);
      samlForm.resetFields();
      qc.invalidateQueries({ queryKey: ['identity', 'saml'] });
    },
    onError: (err: Error) => message.error(err.message || 'Failed to save SAML IdP'),
  });

  const toggleSamlMutation = useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) =>
      apiClient.updateSamlProvider(id, { enabled }),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['identity', 'saml'] });
    },
  });

  const rotateCertMutation = useMutation({
    mutationFn: (vals: { newSigningCertPem: string; keepPreviousAsSecondary: boolean }) =>
      apiClient.rotateSamlCertificate(
        rotateCertTarget!.id,
        vals.newSigningCertPem,
        Boolean(vals.keepPreviousAsSecondary),
      ),
    onSuccess: () => {
      message.success('SAML signing certificate rotated');
      setRotateCertTarget(null);
      certForm.resetFields();
      qc.invalidateQueries({ queryKey: ['identity', 'saml'] });
    },
    onError: (err: Error) => message.error(err.message || 'Certificate rotation failed'),
  });

  const deleteSamlMutation = useMutation({
    mutationFn: apiClient.deleteSamlProvider,
    onSuccess: () => {
      message.success('SAML IdP deleted');
      qc.invalidateQueries({ queryKey: ['identity', 'saml'] });
    },
  });

  const createScimTokenMutation = useMutation({
    mutationFn: apiClient.createScimToken,
    onSuccess: (res) => {
      setScimModalOpen(false);
      scimForm.resetFields();
      setRevealedToken(res);
      qc.invalidateQueries({ queryKey: ['identity', 'scim', 'tokens'] });
    },
    onError: (err: Error) => message.error(err.message || 'Failed to create SCIM token'),
  });

  const rotateScimTokenMutation = useMutation({
    mutationFn: apiClient.rotateScimToken,
    onSuccess: (res) => {
      setRevealedToken(res);
      qc.invalidateQueries({ queryKey: ['identity', 'scim', 'tokens'] });
    },
  });

  const revokeScimTokenMutation = useMutation({
    mutationFn: apiClient.revokeScimToken,
    onSuccess: () => {
      message.success('SCIM token revoked');
      qc.invalidateQueries({ queryKey: ['identity', 'scim', 'tokens'] });
    },
  });

  const scimBaseUrl = `${window.location.origin}/scim/v2`;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Tabs
        items={[
          {
            key: 'saml',
            label: (
              <Space>
                <SafetyCertificateOutlined />
                <span>SAML 2.0 SSO</span>
              </Space>
            ),
            children: (
              <Card
                title="SAML 2.0 Identity Providers"
                extra={
                  <Space>
                    <Button icon={<ReloadOutlined />} onClick={() => samlQuery.refetch()} />
                    <Button
                      type="primary"
                      icon={<PlusOutlined />}
                      onClick={() => {
                        setEditingIdp(null);
                        samlForm.resetFields();
                        setSamlModalOpen(true);
                      }}
                    >
                      Add SAML IdP
                    </Button>
                  </Space>
                }
              >
                {samlQuery.isError && (
                  <Alert type="error" showIcon message="Failed to load SAML Identity Providers" style={{ marginBottom: 12 }} />
                )}
                <Table
                  rowKey="id"
                  loading={samlQuery.isLoading}
                  dataSource={samlQuery.data ?? []}
                  pagination={false}
                  columns={[
                    {
                      title: 'Provider',
                      render: (_, r: SamlIdpItem) => (
                        <Space direction="vertical" size={0}>
                          <Text strong>{r.displayName}</Text>
                          <Text type="secondary" style={{ fontSize: 12 }}>{r.idpEntityId}</Text>
                          <Text code style={{ fontSize: 11 }}>ACS: {r.spAcsUrl}</Text>
                        </Space>
                      ),
                    },
                    {
                      title: 'JIT & Role Policy',
                      render: (_, r: SamlIdpItem) => (
                        <Space direction="vertical" size={2}>
                          <Tag color={r.jitProvisioning ? 'blue' : 'default'}>
                            JIT: {r.jitProvisioning ? 'Enabled' : 'Disabled'}
                          </Tag>
                          <Text type="secondary" style={{ fontSize: 12 }}>
                            Default: {r.defaultRole} ({Object.keys(r.roleMappings || {}).length} mappings)
                          </Text>
                        </Space>
                      ),
                    },
                    {
                      title: 'Certificate',
                      render: (_, r: SamlIdpItem) => (
                        <Space direction="vertical" size={2}>
                          <Text style={{ fontSize: 12 }}>
                            Expires: {r.certNotAfter ? new Date(r.certNotAfter).toLocaleDateString() : '—'}
                          </Text>
                          {r.hasSecondaryCert && <Tag color="gold">Dual-Cert Rotation Active</Tag>}
                        </Space>
                      ),
                    },
                    {
                      title: 'Status',
                      render: (_, r: SamlIdpItem) => (
                        <Space direction="vertical" size={2}>
                          <Switch
                            checked={r.enabled}
                            onChange={(checked) => toggleSamlMutation.mutate({ id: r.id, enabled: checked })}
                          />
                          {r.lastAuthError && <Tag color="red">{r.lastAuthError}</Tag>}
                        </Space>
                      ),
                    },
                    {
                      title: 'Actions',
                      render: (_, r: SamlIdpItem) => (
                        <Space>
                          <Button
                            size="small"
                            onClick={() => {
                              setEditingIdp(r);
                              samlForm.setFieldsValue({
                                ...r,
                                idpSigningCertPem: '',
                                roleMappingsJson: JSON.stringify(r.roleMappings || {}, null, 2),
                              });
                              setSamlModalOpen(true);
                            }}
                          >
                            Edit
                          </Button>
                          <Button size="small" icon={<SyncOutlined />} onClick={() => setRotateCertTarget(r)}>
                            Rotate Cert
                          </Button>
                          <Popconfirm title="Delete SAML IdP?" onConfirm={() => deleteSamlMutation.mutate(r.id)}>
                            <Button size="small" danger icon={<DeleteOutlined />} />
                          </Popconfirm>
                        </Space>
                      ),
                    },
                  ]}
                />
              </Card>
            ),
          },
          {
            key: 'scim',
            label: (
              <Space>
                <KeyOutlined />
                <span>SCIM 2.0 Provisioning</span>
              </Space>
            ),
            children: (
              <Space direction="vertical" size={16} style={{ width: '100%' }}>
                <Alert
                  type="info"
                  showIcon
                  message="SCIM 2.0 Endpoint"
                  description={
                    <Space wrap>
                      <Text code>{scimBaseUrl}</Text>
                      <Button
                        size="small"
                        icon={<CopyOutlined />}
                        onClick={() => {
                          navigator.clipboard?.writeText(scimBaseUrl);
                          message.success('SCIM base URL copied');
                        }}
                      >
                        Copy URL
                      </Button>
                      <Text type="secondary">
                        Supports RFC 7643/7644 Users, Groups, ServiceProviderConfig, Schemas, PATCH, and active=false session invalidation.
                      </Text>
                    </Space>
                  }
                />

                {revealedToken && (
                  <Alert
                    type="warning"
                    showIcon
                    closable
                    onClose={() => setRevealedToken(null)}
                    message="Copy SCIM Bearer Token Now (Shown Once)"
                    description={
                      <Space>
                        <Text code>{revealedToken.rawToken}</Text>
                        <Button
                          size="small"
                          icon={<CopyOutlined />}
                          onClick={() => {
                            navigator.clipboard?.writeText(revealedToken.rawToken);
                            message.success('SCIM token copied');
                          }}
                        >
                          Copy Token
                        </Button>
                      </Space>
                    }
                  />
                )}

                <Card
                  title="SCIM Bearer Tokens"
                  extra={
                    <Button type="primary" icon={<PlusOutlined />} onClick={() => setScimModalOpen(true)}>
                      Create SCIM Token
                    </Button>
                  }
                >
                  <Table
                    rowKey="id"
                    loading={scimQuery.isLoading}
                    dataSource={scimQuery.data ?? []}
                    pagination={false}
                    columns={[
                      { title: 'Name', dataIndex: 'name' },
                      { title: 'Prefix', dataIndex: 'tokenPrefix', render: (v: string) => <Text code>{v}...</Text> },
                      {
                        title: 'Status',
                        dataIndex: 'status',
                        render: (s: string) => <Tag color={s === 'ACTIVE' ? 'green' : 'red'}>{s}</Tag>,
                      },
                      {
                        title: 'Last Used',
                        dataIndex: 'lastUsedAt',
                        render: (v: string | null | undefined) => (v ? new Date(v).toLocaleString() : 'Never'),
                      },
                      {
                        title: 'Expires',
                        dataIndex: 'expiresAt',
                        render: (v: string | null | undefined) => (v ? new Date(v).toLocaleDateString() : 'Never'),
                      },
                      {
                        title: 'Actions',
                        render: (_, r: ScimTokenItem) => (
                          <Space>
                            <Button
                              size="small"
                              icon={<SyncOutlined />}
                              onClick={() => rotateScimTokenMutation.mutate(r.id)}
                            >
                              Rotate
                            </Button>
                            {r.status === 'ACTIVE' && (
                              <Popconfirm title="Revoke SCIM token?" onConfirm={() => revokeScimTokenMutation.mutate(r.id)}>
                                <Button size="small" danger>Revoke</Button>
                              </Popconfirm>
                            )}
                          </Space>
                        ),
                      },
                    ]}
                  />
                </Card>
              </Space>
            ),
          },
        ]}
      />

      <Modal
        title={editingIdp ? 'Edit SAML Identity Provider' : 'Add SAML Identity Provider'}
        open={samlModalOpen}
        onCancel={() => setSamlModalOpen(false)}
        onOk={() => samlForm.submit()}
        confirmLoading={saveSamlMutation.isPending}
        width={680}
      >
        <Form form={samlForm} layout="vertical" onFinish={(v) => saveSamlMutation.mutate(v)}>
          <Row gutter={12}>
            <Col span={12}>
              <Form.Item name="displayName" label="Display Name" rules={[{ required: true }]}>
                <Input placeholder="Okta / Keycloak Corporate" />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="defaultRole" label="Default Unmapped Role" initialValue="VIEWER">
                <Select
                  options={[
                    { label: 'VIEWER', value: 'VIEWER' },
                    { label: 'DEVELOPER', value: 'DEVELOPER' },
                    { label: 'OPERATOR', value: 'OPERATOR' },
                  ]}
                />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="idpEntityId" label="IdP Entity ID" rules={[{ required: true }]}>
            <Input placeholder="https://idp.example.com/realms/pulsetrace" />
          </Form.Item>
          <Form.Item name="idpSsoUrl" label="IdP SSO URL" rules={[{ required: true }]}>
            <Input placeholder="https://idp.example.com/realms/pulsetrace/protocol/saml" />
          </Form.Item>
          <Form.Item
            name="idpSigningCertPem"
            label={editingIdp ? 'IdP Signing Certificate PEM (leave blank to keep existing)' : 'IdP Signing Certificate PEM'}
            rules={editingIdp ? [] : [{ required: true }]}
          >
            <Input.TextArea rows={4} placeholder="-----BEGIN CERTIFICATE-----..." />
          </Form.Item>
          <Form.Item name="roleMappingsJson" label="Group-to-Role Mappings (JSON)" initialValue='{"apm-admins":"ORG_ADMIN","apm-devs":"DEVELOPER"}'>
            <Input.TextArea rows={2} style={{ fontFamily: 'monospace', fontSize: 12 }} />
          </Form.Item>
          <Row gutter={16}>
            <Col span={8}>
              <Form.Item name="jitProvisioning" label="JIT Provisioning" valuePropName="checked">
                <Switch />
              </Form.Item>
            </Col>
            <Col span={8}>
              <Form.Item name="allowIdpInitiated" label="Allow IdP-Initiated" valuePropName="checked">
                <Switch />
              </Form.Item>
            </Col>
            <Col span={8}>
              <Form.Item name="enabled" label="Enabled" valuePropName="checked" initialValue={true}>
                <Switch />
              </Form.Item>
            </Col>
          </Row>
        </Form>
      </Modal>

      <Modal
        title="Rotate SAML Signing Certificate"
        open={!!rotateCertTarget}
        onCancel={() => setRotateCertTarget(null)}
        onOk={() => certForm.submit()}
        confirmLoading={rotateCertMutation.isPending}
      >
        <Form form={certForm} layout="vertical" onFinish={(v) => rotateCertMutation.mutate(v)}>
          <Form.Item name="newSigningCertPem" label="New X.509 Certificate PEM" rules={[{ required: true }]}>
            <Input.TextArea rows={5} placeholder="-----BEGIN CERTIFICATE-----..." />
          </Form.Item>
          <Form.Item name="keepPreviousAsSecondary" label="Keep previous cert active during overlap" valuePropName="checked" initialValue={true}>
            <Switch />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title="Create SCIM 2.0 Bearer Token"
        open={scimModalOpen}
        onCancel={() => setScimModalOpen(false)}
        onOk={() => scimForm.submit()}
        confirmLoading={createScimTokenMutation.isPending}
      >
        <Form form={scimForm} layout="vertical" onFinish={(v) => createScimTokenMutation.mutate(v)}>
          <Form.Item name="name" label="Token Name" rules={[{ required: true }]}>
            <Input placeholder="okta-scim-sync" />
          </Form.Item>
          <Form.Item name="expiresInDays" label="Expires in Days (optional)">
            <InputNumber min={1} max={3650} style={{ width: '100%' }} />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  );
};
