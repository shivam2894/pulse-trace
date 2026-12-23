import React from 'react';
import { Alert, Button, Empty, Space, Table, Tag, Typography } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { Link } from 'react-router-dom';
import type { ApiErrorPayload, LogRecordItem } from '../../api/client';
import { TelemetrySkeleton } from '../TelemetrySkeleton';

interface TraceLogsPanelProps {
  traceId: string;
  logs: LogRecordItem[];
  isLoading: boolean;
  error: unknown;
  onRetry: () => void;
}

export const TraceLogsPanel: React.FC<TraceLogsPanelProps> = ({
  traceId,
  logs,
  isLoading,
  error,
  onRetry,
}) => {
  const apiError = error as ApiErrorPayload | null;

  if (isLoading) {
    return <TelemetrySkeleton variant="table" count={4} label="Loading correlated trace logs" />;
  }

  if (apiError) {
    return (
      <Alert
        type="error"
        showIcon
        message="Failed to load correlated logs"
        description={apiError.message || 'Unable to query /api/v1/logs/by-trace.'}
        action={
          <Button size="small" icon={<ReloadOutlined />} onClick={onRetry}>
            Retry
          </Button>
        }
      />
    );
  }

  return (
    <Space direction="vertical" size={10} style={{ width: '100%' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 8 }}>
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          Point-in-time query via <code className="pt-mono">/logs/by-trace/{traceId}</code> (live streaming unavailable)
        </Typography.Text>
        <Space size={8}>
          <Button size="small" icon={<ReloadOutlined />} onClick={onRetry}>
            Refresh
          </Button>
          <Link to={`/logs?traceId=${encodeURIComponent(traceId)}`} style={{ fontSize: 12 }}>
            Open in Log Explorer
          </Link>
        </Space>
      </div>

      {logs.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No correlated logs found for this trace." />
      ) : (
        <Table<LogRecordItem>
          size="small"
          rowKey={(r, idx) => `${r.timestamp}:${r.spanId}:${idx}`}
          dataSource={logs}
          pagination={{ pageSize: 20, showSizeChanger: false }}
          scroll={{ x: 'max-content' }}
          columns={[
            {
              title: 'Timestamp',
              dataIndex: 'timestamp',
              width: 170,
              render: (ts: string) => (
                <span className="pt-mono" style={{ fontSize: 11 }}>
                  {new Date(ts).toLocaleTimeString()}
                </span>
              ),
            },
            {
              title: 'Severity',
              dataIndex: 'severityText',
              width: 96,
              render: (sev: string) => (
                <Tag color={sev === 'ERROR' || sev === 'FATAL' ? 'error' : sev === 'WARN' ? 'warning' : 'blue'}>
                  {sev || 'INFO'}
                </Tag>
              ),
            },
            {
              title: 'Service',
              dataIndex: 'serviceName',
              width: 140,
              render: (svc: string) => <Tag>{svc}</Tag>,
            },
            {
              title: 'Message',
              dataIndex: 'body',
              render: (body: string) => (
                <Typography.Text className="pt-mono" style={{ fontSize: 12 }}>
                  {body}
                </Typography.Text>
              ),
            },
          ]}
        />
      )}
    </Space>
  );
};
