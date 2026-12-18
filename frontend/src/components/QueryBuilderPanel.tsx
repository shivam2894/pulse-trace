import React, { useMemo } from 'react';
import {
  Alert,
  Button,
  Card,
  Empty,
  Progress,
  Space,
  Spin,
  Table,
  Tag,
  Typography,
} from 'antd';
import { DeleteOutlined, EditOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import {
  apiClient,
  ApiErrorPayload,
  DashboardPanelConfig,
  QueryExecutionResponse,
} from '../api/client';
import { UPlotTimeSeriesChart } from './UPlotTimeSeriesChart';

const SERIES_COLORS = ['#6366f1', '#06b6d4', '#10b981', '#f59e0b', '#ef4444'];

export const PanelVisualization: React.FC<{
  type: DashboardPanelConfig['type'];
  title: string;
  result: QueryExecutionResponse;
}> = ({ type, title, result }) => {
  const { timestamps, series } = useMemo(() => {
    if (!result.series || result.series.length === 0 || !result.series[0]?.timestamps) {
      return { timestamps: [] as number[], series: [] };
    }
    const baseTs = result.series[0].timestamps.map((t) => Math.floor(new Date(t).getTime() / 1000));
    return {
      timestamps: baseTs,
      series: result.series.map((s, idx) => ({
        label: s.name,
        stroke: SERIES_COLORS[idx % SERIES_COLORS.length],
        fill: type === 'AREA' ? 'rgba(99, 102, 241, 0.16)' : undefined,
        values: s.values,
      })),
    };
  }, [result.series, type]);

  if (type === 'KPI') {
    const val = result.scalarValue;
    return (
      <div style={{ padding: '12px 4px' }}>
        <div className="pt-num" style={{ fontSize: 32, fontWeight: 700, color: 'var(--pt-accent)' }}>
          {val !== null && val !== undefined ? val.toLocaleString() : '—'}
        </div>
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {result.explanation}
        </Typography.Text>
      </div>
    );
  }

  if (type === 'LINE' || type === 'AREA') {
    return (
      <UPlotTimeSeriesChart
        title={title}
        timestamps={timestamps}
        series={series}
        height={170}
      />
    );
  }

  const rows = result.rows ?? [];
  if (rows.length === 0) {
    return <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No matching data" />;
  }

  if (type === 'BAR' || type === 'TOP_N') {
    const maxVal = Math.max(...rows.map((r) => Number(r.value ?? 0)), 1);
    return (
      <Space direction="vertical" size={8} style={{ width: '100%' }}>
        {rows.slice(0, 8).map((r, idx) => {
          const val = Number(r.value ?? 0);
          const labelParts = Object.entries(r)
            .filter(([k]) => k !== 'value')
            .map(([, v]) => String(v));
          const label = labelParts.join(' · ') || `Item ${idx + 1}`;
          return (
            <div key={label}>
              <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12 }}>
                <Typography.Text ellipsis style={{ maxWidth: '72%' }}>{label}</Typography.Text>
                <Typography.Text strong className="pt-num">{val.toLocaleString()}</Typography.Text>
              </div>
              <Progress
                percent={Math.round((val / maxVal) * 100)}
                showInfo={false}
                size="small"
                strokeColor={SERIES_COLORS[idx % SERIES_COLORS.length]}
              />
            </div>
          );
        })}
      </Space>
    );
  }

  const keys = Object.keys(rows[0] ?? {});
  return (
    <Table
      size="small"
      rowKey={(_, idx) => String(idx)}
      dataSource={rows}
      pagination={{ pageSize: 5, showSizeChanger: false }}
      scroll={{ x: 'max-content' }}
      columns={keys.map((k) => ({
        title: k,
        dataIndex: k,
        key: k,
        render: (v: unknown) => (typeof v === 'number' ? <span className="pt-num">{v.toLocaleString()}</span> : String(v ?? '')),
      }))}
    />
  );
};

export const DashboardPanelCard: React.FC<{
  panel: DashboardPanelConfig;
  from: string;
  to: string;
  environment?: string;
  onEdit: () => void;
  onDelete: () => void;
}> = ({ panel, from, to, environment, onEdit, onDelete }) => {
  const effectiveQuery = useMemo(() => {
    const baseFilters = panel.query.filters ?? [];
    const withEnv =
      environment && !baseFilters.some((f) => f.field === 'environment')
        ? [...baseFilters, { field: 'environment', operator: 'EQ' as const, value: environment }]
        : baseFilters;
    return { ...panel.query, filters: withEnv, from, to };
  }, [panel.query, from, to, environment]);

  const { data, isLoading, error } = useQuery({
    queryKey: ['qb', 'panel', panel.id, effectiveQuery],
    queryFn: () => apiClient.executeQueryBuilder(effectiveQuery),
  });

  return (
    <Card
      size="small"
      style={{ height: '100%', display: 'flex', flexDirection: 'column', overflow: 'hidden' }}
      styles={{ body: { flex: 1, overflow: 'auto', padding: '10px 14px' } }}
      title={
        <Space size={6} className="pt-drag-handle" style={{ cursor: 'grab' }}>
          <span>{panel.title}</span>
          <Tag color="geekblue" style={{ fontSize: 10 }}>{panel.type}</Tag>
          {data?.resolutionUsed && <Tag style={{ fontSize: 10 }}>{data.resolutionUsed}</Tag>}
        </Space>
      }
      extra={
        <Space size={4}>
          <Button size="small" type="text" aria-label={`Edit ${panel.title}`} icon={<EditOutlined />} onClick={onEdit} />
          <Button size="small" type="text" danger aria-label={`Delete ${panel.title}`} icon={<DeleteOutlined />} onClick={onDelete} />
        </Space>
      }
    >
      {isLoading ? (
        <div style={{ textAlign: 'center', padding: 28 }}>
          <Spin />
        </div>
      ) : error ? (
        <Alert
          type="error"
          showIcon
          message={(error as unknown as ApiErrorPayload).message || 'Query failed'}
        />
      ) : data ? (
        <PanelVisualization type={panel.type} title={panel.title} result={data} />
      ) : null}
    </Card>
  );
};
