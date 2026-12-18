import React, { useEffect, useMemo, useState } from 'react';
import { ResponsiveGridLayout, useContainerWidth, Layout } from 'react-grid-layout';
import 'react-grid-layout/css/styles.css';
import {
  Alert,
  Button,
  Card,
  Empty,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Segmented,
  Select,
  Space,
  Spin,
  Table,
  Tag,
  Typography,
  message,
} from 'antd';
import {
  ArrowLeftOutlined,
  CopyOutlined,
  DeleteOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
  SaveOutlined,
} from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import {
  apiClient,
  ApiErrorPayload,
  DashboardPanelConfig,
  DashboardPanelType,
  DashboardSummaryItem,
  QueryExecutionResponse,
  QueryFilterItem,
  QuerySpec,
} from '../api/client';
import { PageHeader } from '../components/PageHeader';
import { DashboardPanelCard, PanelVisualization } from '../components/QueryBuilderPanel';

type TimeRangeKey = '15m' | '1h' | '6h' | '24h' | '7d';

const RANGE_MS: Record<TimeRangeKey, number> = {
  '15m': 15 * 60 * 1000,
  '1h': 60 * 60 * 1000,
  '6h': 6 * 60 * 60 * 1000,
  '24h': 24 * 60 * 60 * 1000,
  '7d': 7 * 24 * 60 * 60 * 1000,
};

const DEFAULT_QUERY: QuerySpec = {
  dataSource: 'SERVICE_RED',
  metric: 'request_count',
  aggregation: 'SUM',
  groupBy: ['service_name', 'time'],
  filters: [],
  resolution: 'AUTO',
  limit: 20,
};

export const DashboardsPage: React.FC = () => {
  const { dashboardId } = useParams();
  const navigate = useNavigate();
  const qc = useQueryClient();

  const [createOpen, setCreateOpen] = useState(false);
  const [createForm] = Form.useForm();

  const [range, setRange] = useState<TimeRangeKey>('24h');
  const [environment, setEnvironment] = useState<string | undefined>();
  const [refreshTick, setRefreshTick] = useState(0);
  const [panels, setPanels] = useState<DashboardPanelConfig[]>([]);
  const [dirty, setDirty] = useState(false);

  const [panelModalOpen, setPanelModalOpen] = useState(false);
  const [editingPanelId, setEditingPanelId] = useState<string | null>(null);
  const [panelTitle, setPanelTitle] = useState('Service Requests');
  const [panelType, setPanelType] = useState<DashboardPanelType>('LINE');
  const [querySpec, setQuerySpec] = useState<QuerySpec>(DEFAULT_QUERY);
  const [previewResult, setPreviewResult] = useState<QueryExecutionResponse | null>(null);
  const [previewError, setPreviewError] = useState<string | null>(null);
  const [previewLoading, setPreviewLoading] = useState(false);

  const { width, containerRef, mounted } = useContainerWidth({ initialWidth: 1200 });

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

  const { data: metadata } = useQuery({
    queryKey: ['query-builder', 'metadata'],
    queryFn: apiClient.fetchQueryBuilderMetadata,
  });

  const { data: dashboards = [], isLoading: listLoading } = useQuery({
    queryKey: ['dashboards'],
    queryFn: apiClient.listDashboards,
    enabled: !dashboardId,
  });

  const { data: detail, isLoading: detailLoading } = useQuery({
    queryKey: ['dashboard', dashboardId],
    queryFn: () => apiClient.getDashboard(dashboardId!),
    enabled: Boolean(dashboardId),
  });

  useEffect(() => {
    if (detail) {
      setPanels(detail.config?.panels ?? []);
      setDirty(false);
    }
  }, [detail]);

  const createMutation = useMutation({
    mutationFn: apiClient.createDashboard,
    onSuccess: (created) => {
      message.success('Dashboard created');
      qc.invalidateQueries({ queryKey: ['dashboards'] });
      setCreateOpen(false);
      createForm.resetFields();
      navigate(`/dashboards/${created.id}`);
    },
    onError: (e: ApiErrorPayload) => message.error(e.message || 'Failed to create dashboard'),
  });

  const saveMutation = useMutation({
    mutationFn: () =>
      apiClient.updateDashboard(dashboardId!, {
        name: detail!.name,
        description: detail!.description ?? undefined,
        visibility: detail!.visibility,
        config: { defaultTimeRange: range, panels },
      }),
    onSuccess: () => {
      message.success('Dashboard saved');
      setDirty(false);
      qc.invalidateQueries({ queryKey: ['dashboard', dashboardId] });
      qc.invalidateQueries({ queryKey: ['dashboards'] });
    },
    onError: (e: ApiErrorPayload) => message.error(e.message || 'Failed to save dashboard'),
  });

  const deleteMutation = useMutation({
    mutationFn: apiClient.deleteDashboard,
    onSuccess: () => {
      message.success('Dashboard deleted');
      qc.invalidateQueries({ queryKey: ['dashboards'] });
    },
  });

  const duplicateMutation = useMutation({
    mutationFn: apiClient.duplicateDashboard,
    onSuccess: (copy) => {
      message.success('Dashboard duplicated');
      qc.invalidateQueries({ queryKey: ['dashboards'] });
      navigate(`/dashboards/${copy.id}`);
    },
  });

  const activeDsMeta = useMemo(
    () => metadata?.dataSources.find((d) => d.id === querySpec.dataSource) ?? metadata?.dataSources[0],
    [metadata, querySpec.dataSource]
  );

  const openAddPanel = () => {
    setEditingPanelId(null);
    setPanelTitle('New Telemetry Panel');
    setPanelType('LINE');
    setQuerySpec(DEFAULT_QUERY);
    setPreviewResult(null);
    setPreviewError(null);
    setPanelModalOpen(true);
  };

  const openEditPanel = (p: DashboardPanelConfig) => {
    setEditingPanelId(p.id);
    setPanelTitle(p.title);
    setPanelType(p.type);
    setQuerySpec(p.query);
    setPreviewResult(null);
    setPreviewError(null);
    setPanelModalOpen(true);
  };

  const runPreview = async () => {
    setPreviewLoading(true);
    setPreviewError(null);
    try {
      const res = await apiClient.executeQueryBuilder({
        ...querySpec,
        from: timeWindow.from,
        to: timeWindow.to,
      });
      setPreviewResult(res);
    } catch (err) {
      setPreviewError((err as ApiErrorPayload).message || 'Preview query failed');
    } finally {
      setPreviewLoading(false);
    }
  };

  const savePanelModal = () => {
    if (!panelTitle.trim()) {
      message.warning('Panel title is required');
      return;
    }
    if (editingPanelId) {
      setPanels((prev) =>
        prev.map((p) =>
          p.id === editingPanelId ? { ...p, title: panelTitle.trim(), type: panelType, query: querySpec } : p
        )
      );
    } else {
      const nextY = panels.reduce((max, p) => Math.max(max, p.y + p.h), 0);
      const newPanel: DashboardPanelConfig = {
        id: `panel-${Date.now()}`,
        title: panelTitle.trim(),
        type: panelType,
        x: 0,
        y: nextY,
        w: panelType === 'KPI' ? 4 : 6,
        h: panelType === 'KPI' ? 3 : 4,
        query: querySpec,
      };
      setPanels((prev) => [...prev, newPanel]);
    }
    setDirty(true);
    setPanelModalOpen(false);
  };

  if (dashboardId) {
    const layoutItems: Layout = panels.map((p) => ({
      i: p.id,
      x: p.x,
      y: p.y,
      w: p.w,
      h: p.h,
      minW: 3,
      minH: 2,
    }));

    return (
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <PageHeader
          title={detail?.name ?? 'Dashboard'}
          subtitle={detail?.description || 'Custom observability dashboard backed by ClickHouse rollups'}
          badge={
            detail ? (
              <Space size={6}>
                <Tag color={detail.visibility === 'PRIVATE' ? 'orange' : 'blue'}>{detail.visibility}</Tag>
                {dirty && <Tag color="gold">Unsaved changes</Tag>}
              </Space>
            ) : undefined
          }
          actions={
            <>
              <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/dashboards')}>
                All Dashboards
              </Button>
              <Segmented<TimeRangeKey> options={['15m', '1h', '6h', '24h', '7d']} value={range} onChange={setRange} />
              <Select
                allowClear
                placeholder="All environments"
                style={{ width: 150 }}
                value={environment}
                onChange={setEnvironment}
                options={environments.map((e) => ({ label: e.name, value: e.name }))}
              />
              <Button icon={<ReloadOutlined />} onClick={() => setRefreshTick((t) => t + 1)}>
                Refresh
              </Button>
              <Button icon={<PlusOutlined />} onClick={openAddPanel}>
                Add Panel
              </Button>
              <Button
                type="primary"
                icon={<SaveOutlined />}
                disabled={!dirty}
                loading={saveMutation.isPending}
                onClick={() => saveMutation.mutate()}
              >
                Save Dashboard
              </Button>
            </>
          }
        />

        {detailLoading ? (
          <Card>
            <div style={{ textAlign: 'center', padding: 48 }}><Spin size="large" /></div>
          </Card>
        ) : panels.length === 0 ? (
          <Card>
            <Empty description="This dashboard has no panels yet.">
              <Button type="primary" icon={<PlusOutlined />} onClick={openAddPanel}>
                Add Your First Panel
              </Button>
            </Empty>
          </Card>
        ) : (
          <div ref={containerRef as React.RefObject<HTMLDivElement>} style={{ width: '100%' }}>
            {mounted && (
              <ResponsiveGridLayout
                width={width}
                layouts={{ lg: layoutItems, md: layoutItems, sm: layoutItems }}
                breakpoints={{ lg: 1024, md: 768, sm: 480, xs: 0 }}
                cols={{ lg: 12, md: 12, sm: 6, xs: 4 }}
                rowHeight={72}
                dragConfig={{ enabled: true, handle: '.pt-drag-handle' }}
                resizeConfig={{ enabled: true }}
                onLayoutChange={(currentLayout: Layout) => {
                  let changed = false;
                  const updated = panels.map((p) => {
                    const item = currentLayout.find((l) => l.i === p.id);
                    if (item && (item.x !== p.x || item.y !== p.y || item.w !== p.w || item.h !== p.h)) {
                      changed = true;
                      return { ...p, x: item.x, y: item.y, w: item.w, h: item.h };
                    }
                    return p;
                  });
                  if (changed) {
                    setPanels(updated);
                    setDirty(true);
                  }
                }}
              >
                {panels.map((p) => (
                  <div key={p.id}>
                    <DashboardPanelCard
                      panel={p}
                      from={timeWindow.from}
                      to={timeWindow.to}
                      environment={environment}
                      onEdit={() => openEditPanel(p)}
                      onDelete={() => {
                        setPanels((prev) => prev.filter((item) => item.id !== p.id));
                        setDirty(true);
                      }}
                    />
                  </div>
                ))}
              </ResponsiveGridLayout>
            )}
          </div>
        )}

        <Modal
          title={editingPanelId ? 'Edit Panel & Query Builder' : 'Add Panel & Query Builder'}
          open={panelModalOpen}
          width={760}
          onCancel={() => setPanelModalOpen(false)}
          onOk={savePanelModal}
          okText="Save Panel"
        >
          <Space direction="vertical" size={14} style={{ width: '100%' }}>
            <Space wrap style={{ width: '100%' }}>
              <Input
                placeholder="Panel title"
                style={{ width: 280 }}
                value={panelTitle}
                onChange={(e) => setPanelTitle(e.target.value)}
              />
              <Select<DashboardPanelType>
                style={{ width: 170 }}
                value={panelType}
                onChange={setPanelType}
                options={[
                  { label: 'Line Chart (uPlot)', value: 'LINE' },
                  { label: 'Area Chart (uPlot)', value: 'AREA' },
                  { label: 'Single KPI', value: 'KPI' },
                  { label: 'Bar Chart', value: 'BAR' },
                  { label: 'Top-N Ranking', value: 'TOP_N' },
                  { label: 'Table', value: 'TABLE' },
                ]}
              />
            </Space>

            <Card size="small" title="Safe Structured Query Builder">
              <Space direction="vertical" size={10} style={{ width: '100%' }}>
                <Space wrap>
                  <Select
                    style={{ width: 190 }}
                    value={querySpec.dataSource}
                    onChange={(ds) => {
                      const dsMeta = metadata?.dataSources.find((d) => d.id === ds);
                      const firstMetric = dsMeta?.metrics[0];
                      setQuerySpec((q) => ({
                        ...q,
                        dataSource: ds,
                        metric: firstMetric?.id ?? 'request_count',
                        aggregation: firstMetric?.allowedAggregations[0] ?? 'SUM',
                        groupBy: [],
                        filters: [],
                      }));
                    }}
                    options={(metadata?.dataSources ?? []).map((d) => ({ label: d.label, value: d.id }))}
                  />
                  <Select
                    style={{ width: 190 }}
                    value={querySpec.metric}
                    onChange={(m) => {
                      const mMeta = activeDsMeta?.metrics.find((x) => x.id === m);
                      setQuerySpec((q) => ({
                        ...q,
                        metric: m,
                        aggregation: mMeta?.allowedAggregations[0] ?? 'SUM',
                      }));
                    }}
                    options={(activeDsMeta?.metrics ?? []).map((m) => ({ label: m.label, value: m.id }))}
                  />
                  <Select
                    style={{ width: 110 }}
                    value={querySpec.aggregation}
                    onChange={(a) => setQuerySpec((q) => ({ ...q, aggregation: a }))}
                    options={(activeDsMeta?.metrics.find((m) => m.id === querySpec.metric)?.allowedAggregations ?? ['SUM']).map((a) => ({
                      label: a,
                      value: a,
                    }))}
                  />
                  <Select
                    mode="multiple"
                    placeholder="Group by"
                    style={{ minWidth: 200 }}
                    value={querySpec.groupBy}
                    onChange={(gb) => setQuerySpec((q) => ({ ...q, groupBy: gb }))}
                    options={(activeDsMeta?.dimensions ?? []).map((d) => ({ label: d, value: d }))}
                  />
                </Space>

                <Space wrap>
                  <Select
                    style={{ width: 110 }}
                    value={querySpec.resolution ?? 'AUTO'}
                    onChange={(r) => setQuerySpec((q) => ({ ...q, resolution: r }))}
                    options={['AUTO', '1m', '10m', '1h'].map((r) => ({ label: `Res: ${r}`, value: r }))}
                  />
                  <InputNumber
                    min={1}
                    max={100}
                    value={querySpec.limit ?? 20}
                    onChange={(v) => setQuerySpec((q) => ({ ...q, limit: v ?? 20 }))}
                    addonBefore="Limit"
                  />
                  <Button
                    size="small"
                    onClick={() =>
                      setQuerySpec((q) => ({
                        ...q,
                        filters: [...q.filters, { field: 'service_name', operator: 'EQ', value: '' }],
                      }))
                    }
                  >
                    + Filter
                  </Button>
                  <Button
                    type="primary"
                    icon={<PlayCircleOutlined />}
                    loading={previewLoading}
                    onClick={runPreview}
                  >
                    Run Preview
                  </Button>
                </Space>

                {querySpec.filters.map((f, idx) => (
                  <Space key={idx} wrap>
                    <Select
                      style={{ width: 150 }}
                      value={f.field}
                      onChange={(val) =>
                        setQuerySpec((q) => ({
                          ...q,
                          filters: q.filters.map((x, i) => (i === idx ? { ...x, field: val } : x)),
                        }))
                      }
                      options={(activeDsMeta?.dimensions ?? [])
                        .filter((d) => d !== 'time')
                        .map((d) => ({ label: d, value: d }))}
                    />
                    <Select<QueryFilterItem['operator']>
                      style={{ width: 120 }}
                      value={f.operator}
                      onChange={(val) =>
                        setQuerySpec((q) => ({
                          ...q,
                          filters: q.filters.map((x, i) => (i === idx ? { ...x, operator: val } : x)),
                        }))
                      }
                      options={['EQ', 'NEQ', 'CONTAINS'].map((op) => ({ label: op, value: op as QueryFilterItem['operator'] }))}
                    />
                    <Input
                      placeholder="Value"
                      style={{ width: 180 }}
                      value={f.value}
                      onChange={(e) =>
                        setQuerySpec((q) => ({
                          ...q,
                          filters: q.filters.map((x, i) => (i === idx ? { ...x, value: e.target.value } : x)),
                        }))
                      }
                    />
                    <Button
                      size="small"
                      danger
                      onClick={() =>
                        setQuerySpec((q) => ({
                          ...q,
                          filters: q.filters.filter((_, i) => i !== idx),
                        }))
                      }
                    >
                      Remove
                    </Button>
                  </Space>
                ))}
              </Space>
            </Card>

            {previewError && <Alert type="error" showIcon message={previewError} />}
            {previewResult && (
              <Card
                size="small"
                title={`Preview (${previewResult.executionMs} ms · ${previewResult.resolutionUsed})`}
              >
                <Typography.Text type="secondary" style={{ display: 'block', marginBottom: 8, fontSize: 12 }}>
                  {previewResult.explanation}
                </Typography.Text>
                <PanelVisualization type={panelType} title={panelTitle} result={previewResult} />
              </Card>
            )}
          </Space>
        </Modal>
      </Space>
    );
  }

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title="Custom Dashboards"
        subtitle="Build, save, and share ClickHouse-backed observability dashboards"
        actions={
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreateOpen(true)}>
            New Dashboard
          </Button>
        }
      />

      <Card>
        <Table<DashboardSummaryItem>
          rowKey="id"
          loading={listLoading}
          dataSource={dashboards}
          scroll={{ x: 'max-content' }}
          locale={{
            emptyText: (
              <Empty description="No dashboards created yet.">
                <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreateOpen(true)}>
                  Create Dashboard
                </Button>
              </Empty>
            ),
          }}
          columns={[
            {
              title: 'Name',
              dataIndex: 'name',
              render: (name: string, r: DashboardSummaryItem) => (
                <Button type="link" style={{ padding: 0, fontWeight: 600 }} onClick={() => navigate(`/dashboards/${r.id}`)}>
                  {name}
                </Button>
              ),
            },
            { title: 'Description', dataIndex: 'description', render: (d?: string | null) => d || '—' },
            {
              title: 'Visibility',
              dataIndex: 'visibility',
              render: (v: string) => <Tag color={v === 'PRIVATE' ? 'orange' : 'blue'}>{v}</Tag>,
            },
            { title: 'Owner', dataIndex: 'ownerUsername' },
            { title: 'Panels', dataIndex: 'panelCount' },
            { title: 'Updated', dataIndex: 'updatedAt' },
            {
              title: 'Actions',
              key: 'actions',
              render: (_: unknown, r: DashboardSummaryItem) => (
                <Space size={6}>
                  <Button size="small" onClick={() => navigate(`/dashboards/${r.id}`)}>Open</Button>
                  <Button
                    size="small"
                    icon={<CopyOutlined />}
                    onClick={() => duplicateMutation.mutate(r.id)}
                  >
                    Duplicate
                  </Button>
                  <Popconfirm title="Delete this dashboard?" onConfirm={() => deleteMutation.mutate(r.id)}>
                    <Button size="small" danger icon={<DeleteOutlined />} />
                  </Popconfirm>
                </Space>
              ),
            },
          ]}
        />
      </Card>

      <Modal
        title="Create Dashboard"
        open={createOpen}
        onCancel={() => setCreateOpen(false)}
        onOk={() => createForm.submit()}
        confirmLoading={createMutation.isPending}
      >
        <Form
          form={createForm}
          layout="vertical"
          onFinish={(vals) =>
            createMutation.mutate({
              name: vals.name,
              description: vals.description,
              visibility: vals.visibility ?? 'TENANT',
              config: { defaultTimeRange: '24h', panels: [] },
            })
          }
        >
          <Form.Item name="name" label="Dashboard Name" rules={[{ required: true }]}>
            <Input placeholder="Production Service Overview" />
          </Form.Item>
          <Form.Item name="description" label="Description">
            <Input.TextArea rows={2} placeholder="Latency, throughput, and error trends" />
          </Form.Item>
          <Form.Item name="visibility" label="Visibility" initialValue="TENANT">
            <Select
              options={[
                { label: 'Tenant (Shared)', value: 'TENANT' },
                { label: 'Private (Owner Only)', value: 'PRIVATE' },
              ]}
            />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  );
};
