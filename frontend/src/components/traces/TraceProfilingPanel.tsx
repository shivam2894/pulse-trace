import React from 'react';
import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import { Link } from 'react-router-dom';
import type { ApiErrorPayload, TraceProfileCorrelationItem } from '../../api/client';
import { TelemetrySkeleton } from '../TelemetrySkeleton';

interface TraceProfilingPanelProps {
  profile: TraceProfileCorrelationItem | undefined;
  isLoading: boolean;
  error: unknown;
  serviceName?: string;
  onRetry: () => void;
}

export const TraceProfilingPanel: React.FC<TraceProfilingPanelProps> = ({
  profile,
  isLoading,
  error,
  serviceName,
  onRetry,
}) => {
  const apiError = error as ApiErrorPayload | null;

  return (
    <Card
      size="small"
      title="Profiling Correlation"
      extra={
        serviceName ? (
          <Link to={`/profiling?service=${encodeURIComponent(serviceName)}`} style={{ fontSize: 12 }}>
            Open Continuous Profiling
          </Link>
        ) : undefined
      }
    >
      {isLoading ? (
        <TelemetrySkeleton variant="panel" height={96} label="Loading profiling correlation" />
      ) : apiError ? (
        <Alert
          type="error"
          showIcon
          message="Profiling correlation unavailable"
          description={apiError.message || 'Unable to query /api/v1/profiling/trace-correlation.'}
          action={
            <Button size="small" onClick={onRetry}>
              Retry
            </Button>
          }
        />
      ) : !profile ? (
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          No profiling correlation available for the selected span.
        </Typography.Text>
      ) : (
        <Space direction="vertical" size={8} style={{ width: '100%' }}>
          <Space wrap>
            <Tag
              color={
                profile.correlationMode === 'EXACT_SPAN'
                  ? 'green'
                  : profile.correlationMode === 'TEMPORAL_WINDOW'
                    ? 'gold'
                    : 'default'
              }
            >
              {profile.correlationLabel}
            </Tag>
            <Typography.Text className="pt-num" style={{ fontSize: 12 }}>
              {profile.totalSamples.toLocaleString()} samples
            </Typography.Text>
          </Space>
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            {profile.explanation}
          </Typography.Text>
          {profile.topHotspots.length > 0 && (
            <Space direction="vertical" size={4} style={{ width: '100%' }}>
              {profile.topHotspots.slice(0, 4).map((h, idx) => (
                <div key={idx} style={{ display: 'flex', justifyContent: 'space-between', gap: 8 }}>
                  <Typography.Text className="pt-mono" style={{ fontSize: 11 }} ellipsis>
                    {h.functionName}
                  </Typography.Text>
                  <Tag className="pt-num" style={{ margin: 0 }}>
                    {h.pctOfTotal.toFixed(1)}%
                  </Tag>
                </div>
              ))}
            </Space>
          )}
        </Space>
      )}
    </Card>
  );
};
