import React, { useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Descriptions,
  Drawer,
  Empty,
  Row,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import {
  ApartmentOutlined,
  ArrowLeftOutlined,
  BugOutlined,
  FileTextOutlined,
  NodeIndexOutlined,
} from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { Link, useNavigate } from 'react-router-dom';
import {
  apiClient,
  ApiErrorPayload,
  ErrorGroupDetail,
  ErrorOccurrenceItem,
} from '../../api/client';
import { PageHeader } from '../PageHeader';
import { MetricCard } from '../MetricCard';
import { StatusBadge } from '../StatusBadge';
import { TelemetrySkeleton } from '../TelemetrySkeleton';
import { StackTraceViewer } from './StackTraceViewer';
import { TraceLogsPanel } from '../traces/TraceLogsPanel';
import { formatErrorTimestamp } from '../../utils/errorUtils';

interface ErrorGroupDetailViewProps {
  fingerprint: string;
  errorDetail: ErrorGroupDetail | undefined;
  isLoading: boolean;
  error: unknown;
  onRetry: () => void;
  onBack: () => void;
}

export const ErrorGroupDetailView: React.FC<ErrorGroupDetailViewProps> = ({
  fingerprint,
  errorDetail,
  isLoading,
  error,
  onRetry,
  onBack,
}) => {
  const navigate = useNavigate();
  const [logsTraceId, setLogsTraceId] = useState<string | null>(null);

  const deploymentsQuery = useQuery({
    queryKey: ['error-detail', 'deployments', errorDetail?.serviceName, errorDetail?.environment],
    queryFn: () =>
      apiClient.listDeployments({
        serviceName: errorDetail!.serviceName,
        environment: errorDetail!.environment,
        limit: 5,
      }),
    enabled: Boolean(errorDetail?.serviceName),
  });

  const traceLogsQuery = useQuery({
    queryKey: ['logs', 'byTrace', logsTraceId],
    queryFn: () => apiClient.getLogsByTrace(logsTraceId!, 100),
    enabled: Boolean(logsTraceId),
  });

  const apiError = error as ApiErrorPayload | null;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title={errorDetail?.exceptionType ?? 'Error Group'}
        subtitle="Exception fingerprint, culprit frame analysis, occurrences, and trace/log correlation"
        breadcrumbs={[
          { label: 'Investigate', to: '/errors' },
          { label: 'Errors', to: '/errors' },
          { label: fingerprint.slice(0, 14) },
        ]}
        badge={
          errorDetail ? (
            <Space wrap size={6}>
              <StatusBadge status={errorDetail.culpritStatus} />
              <Tag color="blue">{errorDetail.serviceName}</Tag>
              <Tag>{errorDetail.environment}</Tag>
            </Space>
          ) : undefined
        }
        actions={
          <Space wrap size={8}>
            <Button icon={<ArrowLeftOutlined />} onClick={onBack}>
              Back to Error Groups
            </Button>
            {errorDetail && (
              <>
                <Button
                  onClick={() =>
                    navigate(`/services/${encodeURIComponent(errorDetail.serviceName)}`)
                  }
                >
                  Service Detail
                </Button>
                <Button
                  icon={<ApartmentOutlined />}
                  onClick={() =>
                    navigate(`/topology?focusService=${encodeURIComponent(errorDetail.serviceName)}`)
                  }
                >
                  Topology
                </Button>
              </>
            )}
          </Space>
        }
      />

      {apiError && (
        <Alert
          type="error"
          showIcon
          message="Failed to load error group details"
          description={apiError.message || 'Unable to fetch error group.'}
          action={
            <Button size="small" onClick={onRetry}>
              Retry
            </Button>
          }
        />
      )}

      {isLoading ? (
        <TelemetrySkeleton variant="table" count={5} label="Loading error group details" />
      ) : !errorDetail ? (
        <Card>
          <Empty description="Error group not found in the selected time range." />
        </Card>
      ) : (
        <>
          <Row gutter={[14, 14]}>
            <Col xs={24} sm={12} xl={6}>
              <MetricCard
                label="Occurrences"
                value={errorDetail.occurrenceCount}
                tone="danger"
                prefix={<BugOutlined />}
              />
            </Col>
            <Col xs={24} sm={12} xl={6}>
              <MetricCard
                label="Affected Traces"
                value={errorDetail.affectedTracesCount}
                tone="accent"
                prefix={<NodeIndexOutlined />}
              />
            </Col>
            <Col xs={24} sm={12} xl={6}>
              <Card size="small" style={{ height: '100%' }}>
                <Typography.Text type="secondary" style={{ fontSize: 11, display: 'block' }}>
                  FIRST SEEN
                </Typography.Text>
                <Typography.Text strong className="pt-num" style={{ fontSize: 14 }}>
                  {formatErrorTimestamp(errorDetail.firstSeen)}
                </Typography.Text>
              </Card>
            </Col>
            <Col xs={24} sm={12} xl={6}>
              <Card size="small" style={{ height: '100%' }}>
                <Typography.Text type="secondary" style={{ fontSize: 11, display: 'block' }}>
                  LAST SEEN
                </Typography.Text>
                <Typography.Text strong className="pt-num" style={{ fontSize: 14 }}>
                  {formatErrorTimestamp(errorDetail.lastSeen)}
                </Typography.Text>
              </Card>
            </Col>
          </Row>

          <Card size="small">
            <Descriptions size="small" column={{ xs: 1, md: 2 }} bordered>
              <Descriptions.Item label="Fingerprint">
                <Typography.Text code className="pt-mono">{fingerprint}</Typography.Text>
              </Descriptions.Item>
              <Descriptions.Item label="Lifecycle Status">
                <StatusBadge status="UNAVAILABLE" label="Lifecycle API Not Configured" />
              </Descriptions.Item>
              <Descriptions.Item label="Sample Message">{errorDetail.sampleMessage || '—'}</Descriptions.Item>
              <Descriptions.Item label="Normalized Pattern">
                <code className="pt-mono">{errorDetail.normalizedMessage || '—'}</code>
              </Descriptions.Item>
              <Descriptions.Item label="Culprit" span={2}>
                <Space wrap>
                  <StatusBadge status={errorDetail.culpritStatus} />
                  {errorDetail.culprit ? (
                    <Typography.Text code strong className="pt-mono">
                      {errorDetail.culprit}
                    </Typography.Text>
                  ) : (
                    <Typography.Text type="secondary">
                      No stack trace frames captured in telemetry
                    </Typography.Text>
                  )}
                </Space>
              </Descriptions.Item>
            </Descriptions>
          </Card>

          <StackTraceViewer
            frames={errorDetail.stackFrames ?? []}
            rawStacktrace={errorDetail.rawStacktrace}
          />

          <Row gutter={[14, 14]}>
            <Col xs={24} lg={16}>
              <Card size="small" title={`Recent Occurrences (${errorDetail.occurrences.length})`}>
                <Table<ErrorOccurrenceItem>
                  size="small"
                  rowKey={(o, idx) => `${o.traceId}-${o.spanId}-${idx}`}
                  dataSource={errorDetail.occurrences}
                  pagination={{ pageSize: 10, showSizeChanger: false }}
                  scroll={{ x: 'max-content' }}
                  columns={[
                    {
                      title: 'Trace ID',
                      dataIndex: 'traceId',
                      render: (traceId: string) => (
                        <Button
                          type="link"
                          size="small"
                          style={{ padding: 0, fontFamily: 'var(--pt-font-mono)' }}
                          onClick={() => navigate(`/traces?traceId=${encodeURIComponent(traceId)}`)}
                        >
                          {traceId.slice(0, 16)}…
                        </Button>
                      ),
                    },
                    { title: 'Span', dataIndex: 'spanName' },
                    {
                      title: 'HTTP',
                      key: 'http',
                      render: (_, r) =>
                        r.httpMethod || r.httpStatusCode ? (
                          <Space size={4}>
                            {r.httpMethod && <Tag>{r.httpMethod}</Tag>}
                            {r.httpRoute && <code>{r.httpRoute}</code>}
                            {r.httpStatusCode && <Tag color="red">{r.httpStatusCode}</Tag>}
                          </Space>
                        ) : (
                          '—'
                        ),
                    },
                    { title: 'Message', dataIndex: 'message' },
                    {
                      title: 'Logs',
                      key: 'logs',
                      render: (_, r) => (
                        <Button
                          size="small"
                          icon={<FileTextOutlined />}
                          onClick={() => setLogsTraceId(r.traceId)}
                        >
                          Logs
                        </Button>
                      ),
                    },
                  ]}
                />
              </Card>
            </Col>

            <Col xs={24} lg={8}>
              <Card
                size="small"
                title="Service Deployments"
                extra={<Link to="/slos" style={{ fontSize: 12 }}>All Releases</Link>}
              >
                {deploymentsQuery.isLoading ? (
                  <TelemetrySkeleton variant="panel" height={80} label="Loading deployments" />
                ) : (deploymentsQuery.data?.length ?? 0) === 0 ? (
                  <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No recent deployments recorded." />
                ) : (
                  <Space direction="vertical" size={8} style={{ width: '100%' }}>
                    {(deploymentsQuery.data ?? []).map((d) => (
                      <div key={d.id} style={{ display: 'flex', justifyContent: 'space-between', gap: 8 }}>
                        <Typography.Text className="pt-mono" style={{ fontSize: 12 }}>
                          {d.version}
                        </Typography.Text>
                        <Tag color="blue">{d.status}</Tag>
                      </div>
                    ))}
                  </Space>
                )}
              </Card>
            </Col>
          </Row>
        </>
      )}

      <Drawer
        title={`Correlated Logs for Trace ${logsTraceId ?? ''}`}
        width={760}
        open={Boolean(logsTraceId)}
        onClose={() => setLogsTraceId(null)}
      >
        {logsTraceId && (
          <TraceLogsPanel
            traceId={logsTraceId}
            logs={traceLogsQuery.data ?? []}
            isLoading={traceLogsQuery.isLoading}
            error={traceLogsQuery.error}
            onRetry={() => void traceLogsQuery.refetch()}
          />
        )}
      </Drawer>
    </Space>
  );
};
