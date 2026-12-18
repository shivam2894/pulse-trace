import React, { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Empty,
  Input,
  Select,
  Skeleton,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import type { ColumnsType, TablePaginationConfig } from 'antd/es/table';
import { ReloadOutlined, SafetyCertificateOutlined, SearchOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { apiClient, type AuditEventItem } from '../api/client';

const { Title, Text } = Typography;

const TIME_WINDOWS = [
  { label: 'Last 1h', value: '1h', hours: 1 },
  { label: 'Last 24h', value: '24h', hours: 24 },
  { label: 'Last 7d', value: '7d', hours: 168 },
  { label: 'Last 30d', value: '30d', hours: 720 },
];

const RESOURCE_TYPES = [
  'SESSION',
  'APPLICATION',
  'ENVIRONMENT',
  'API_KEY',
  'AGENT_CONFIG',
  'DASHBOARD',
  'DBM_TARGET',
  'SYNTHETIC_MONITOR',
  'ALERT_RULE',
  'ALERT_INSTANCE',
  'NOTIFICATION_CHANNEL',
];

export const AuditPage: React.FC = () => {
  const [search, setSearch] = useState('');
  const [resourceType, setResourceType] = useState<string | undefined>(undefined);
  const [outcome, setOutcome] = useState<string | undefined>(undefined);
  const [actor, setActor] = useState('');
  const [timeWindow, setTimeWindow] = useState('24h');
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(25);
  const [sortOrder, setSortOrder] = useState<'desc' | 'asc'>('desc');

  const windowRange = useMemo(() => {
    const found = TIME_WINDOWS.find((w) => w.value === timeWindow) ?? TIME_WINDOWS[1];
    const to = new Date();
    const from = new Date(to.getTime() - found.hours * 3600_000);
    return { from: from.toISOString(), to: to.toISOString() };
  }, [timeWindow]);

  const { data, isLoading, isError, error, refetch, isFetching } = useQuery({
    queryKey: ['audit', search, resourceType, outcome, actor, timeWindow, page, pageSize, sortOrder],
    queryFn: () =>
      apiClient.listAuditEvents({
        from: windowRange.from,
        to: windowRange.to,
        q: search.trim() || undefined,
        resourceType,
        outcome,
        actor: actor.trim() || undefined,
        page,
        size: pageSize,
        sort: sortOrder,
      }),
  });

  const columns: ColumnsType<AuditEventItem> = [
    {
      title: 'Timestamp',
      dataIndex: 'createdAt',
      key: 'createdAt',
      width: 210,
      render: (val: string) => (
        <Text style={{ fontFamily: 'var(--pt-font-mono)', fontSize: 12 }}>
          {new Date(val).toLocaleString()}
        </Text>
      ),
    },
    {
      title: 'Event Type',
      dataIndex: 'action',
      key: 'action',
      width: 240,
      render: (action: string) => <Tag color="blue">{action}</Tag>,
    },
    {
      title: 'Outcome',
      dataIndex: 'outcome',
      key: 'outcome',
      width: 110,
      render: (val: string) => (
        <Tag color={val === 'FAILURE' ? 'error' : 'success'}>{val || 'SUCCESS'}</Tag>
      ),
    },
    {
      title: 'Actor',
      dataIndex: 'actor',
      key: 'actor',
      width: 160,
      render: (val: string) => <Text strong>{val}</Text>,
    },
    {
      title: 'Resource',
      key: 'resource',
      render: (_, row) => (
        <Space size={6} wrap>
          <Tag>{row.resourceType}</Tag>
          {row.resourceId ? (
            <Text type="secondary" style={{ fontFamily: 'var(--pt-font-mono)', fontSize: 12 }}>
              {row.resourceId}
            </Text>
          ) : (
            <Text type="secondary">—</Text>
          )}
        </Space>
      ),
    },
  ];

  const handleTableChange = (pagination: TablePaginationConfig) => {
    setPage(Math.max(0, (pagination.current ?? 1) - 1));
    setPageSize(pagination.pageSize ?? 25);
  };

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Card>
        <Space
          align="center"
          style={{ width: '100%', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12 }}
        >
          <Space align="center" size={10}>
            <SafetyCertificateOutlined style={{ fontSize: 22, color: 'var(--pt-accent)' }} />
            <div>
              <Title level={4} style={{ margin: 0 }}>
                Audit Log
              </Title>
              <Text type="secondary">
                Append-only control-plane security, configuration, and lifecycle audit trail
              </Text>
            </div>
          </Space>
          <Space wrap>
            <Select
              aria-label="Time range"
              value={timeWindow}
              style={{ width: 130 }}
              options={TIME_WINDOWS.map((w) => ({ label: w.label, value: w.value }))}
              onChange={(val) => {
                setTimeWindow(val);
                setPage(0);
              }}
            />
            <Select
              aria-label="Sort order"
              value={sortOrder}
              style={{ width: 140 }}
              options={[
                { label: 'Newest first', value: 'desc' },
                { label: 'Oldest first', value: 'asc' },
              ]}
              onChange={(val) => {
                setSortOrder(val);
                setPage(0);
              }}
            />
            <Button
              icon={<ReloadOutlined />}
              loading={isFetching}
              onClick={() => refetch()}
            >
              Refresh
            </Button>
          </Space>
        </Space>
      </Card>

      <Card>
        <Space wrap size={12} style={{ marginBottom: 16, width: '100%' }}>
          <Input
            aria-label="Search audit events"
            placeholder="Search event, actor, or resource..."
            prefix={<SearchOutlined />}
            allowClear
            style={{ width: 260 }}
            value={search}
            onChange={(e) => {
              setSearch(e.target.value);
              setPage(0);
            }}
          />
          <Input
            aria-label="Filter by actor"
            placeholder="Actor"
            allowClear
            style={{ width: 160 }}
            value={actor}
            onChange={(e) => {
              setActor(e.target.value);
              setPage(0);
            }}
          />
          <Select
            aria-label="Filter by resource type"
            placeholder="Resource type"
            allowClear
            style={{ width: 200 }}
            value={resourceType}
            options={RESOURCE_TYPES.map((r) => ({ label: r, value: r }))}
            onChange={(val) => {
              setResourceType(val);
              setPage(0);
            }}
          />
          <Select
            aria-label="Filter by outcome"
            placeholder="Outcome"
            allowClear
            style={{ width: 140 }}
            value={outcome}
            options={[
              { label: 'SUCCESS', value: 'SUCCESS' },
              { label: 'FAILURE', value: 'FAILURE' },
            ]}
            onChange={(val) => {
              setOutcome(val);
              setPage(0);
            }}
          />
        </Space>

        {isError ? (
          <Alert
            type="error"
            showIcon
            message="Failed to load audit events"
            description={error instanceof Error ? error.message : 'Unexpected error'}
          />
        ) : isLoading ? (
          <Skeleton active paragraph={{ rows: 6 }} />
        ) : !data || data.items.length === 0 ? (
          <Empty description="No audit events match the selected filters" />
        ) : (
          <Table<AuditEventItem>
            rowKey="id"
            columns={columns}
            dataSource={data.items}
            scroll={{ x: 860 }}
            onChange={handleTableChange}
            pagination={{
              current: data.page + 1,
              pageSize: data.size,
              total: data.totalElements,
              showSizeChanger: true,
              pageSizeOptions: ['10', '25', '50', '100'],
              showTotal: (total) => `${total} audit events`,
            }}
            expandable={{
              expandRowByClick: true,
              expandedRowRender: (record) => (
                <div style={{ padding: '4px 8px' }}>
                  <Space direction="vertical" size={6} style={{ width: '100%' }}>
                    <Text type="secondary" style={{ fontSize: 12 }}>
                      Event ID: <code>{record.id}</code>
                      {record.correlationId ? (
                        <>
                          {' · '}Correlation ID: <code>{record.correlationId}</code>
                        </>
                      ) : null}
                    </Text>
                    <pre
                      style={{
                        margin: 0,
                        padding: 10,
                        borderRadius: 6,
                        background: 'var(--pt-surface-elevated, rgba(127,127,127,0.08))',
                        fontSize: 12,
                        overflowX: 'auto',
                      }}
                    >
                      {JSON.stringify(record.details ?? {}, null, 2)}
                    </pre>
                  </Space>
                </div>
              ),
            }}
          />
        )}
      </Card>
    </Space>
  );
};
