import React from 'react';
import { Button, Descriptions, Drawer, message, Space, Tag, Typography } from 'antd';
import {
  ApartmentOutlined,
  BugOutlined,
  CopyOutlined,
  NodeIndexOutlined,
} from '@ant-design/icons';
import { Link, useNavigate } from 'react-router-dom';
import type { LogRecordItem } from '../../api/client';
import {
  extractErrorFingerprint,
  formatLogTimestamp,
  sanitizeLogAttributes,
  severityTagColor,
} from '../../utils/logUtils';

interface LogDetailInspectorProps {
  log: LogRecordItem | null;
  onClose: () => void;
}

export const LogDetailInspector: React.FC<LogDetailInspectorProps> = ({ log, onClose }) => {
  const navigate = useNavigate();

  const copyText = async (label: string, value: string) => {
    try {
      await navigator.clipboard.writeText(value);
      message.success(`${label} copied`);
    } catch {
      message.warning('Clipboard copy unavailable');
    }
  };

  const errorFingerprint = log ? extractErrorFingerprint(log) : null;
  const maskedLogAttrs = log ? sanitizeLogAttributes(log.logAttributes) : {};
  const maskedResAttrs = log ? sanitizeLogAttributes(log.resourceAttributes) : {};

  return (
    <Drawer
      title="Log Record Details"
      width={660}
      open={Boolean(log)}
      onClose={onClose}
    >
      {log && (
        <Space direction="vertical" size={16} style={{ width: '100%' }}>
          <Space wrap size={8}>
            {log.traceId && (
              <Button
                type="primary"
                size="small"
                icon={<NodeIndexOutlined />}
                onClick={() => navigate(`/traces?traceId=${encodeURIComponent(log.traceId)}`)}
              >
                View Trace
              </Button>
            )}
            {errorFingerprint && (
              <Button
                size="small"
                icon={<BugOutlined />}
                onClick={() => navigate(`/errors?fingerprint=${encodeURIComponent(errorFingerprint)}`)}
              >
                View Error Group
              </Button>
            )}
            {log.serviceName && (
              <>
                <Button
                  size="small"
                  onClick={() => navigate(`/services/${encodeURIComponent(log.serviceName)}`)}
                >
                  Service Detail
                </Button>
                <Button
                  size="small"
                  icon={<ApartmentOutlined />}
                  onClick={() => navigate(`/topology?focusService=${encodeURIComponent(log.serviceName)}`)}
                >
                  Topology
                </Button>
              </>
            )}
          </Space>

          <Descriptions column={1} bordered size="small">
            <Descriptions.Item label="Timestamp">
              <span className="pt-mono">{formatLogTimestamp(log.timestamp)}</span>
            </Descriptions.Item>
            <Descriptions.Item label="Severity">
              <Tag color={severityTagColor(log.severityText)}>{log.severityText || 'INFO'}</Tag>
            </Descriptions.Item>
            <Descriptions.Item label="Service">
              {log.serviceName ? (
                <Link to={`/services/${encodeURIComponent(log.serviceName)}`}>{log.serviceName}</Link>
              ) : (
                '—'
              )}
            </Descriptions.Item>
            <Descriptions.Item label="Environment">{log.environment || '—'}</Descriptions.Item>
            <Descriptions.Item label="Host / Container">
              <span className="pt-mono" style={{ fontSize: 12 }}>
                {log.hostName || '—'} / {log.containerName || '—'}
              </span>
            </Descriptions.Item>
            <Descriptions.Item label="Trace ID">
              {log.traceId ? (
                <Space size={8}>
                  <Typography.Text className="pt-mono" style={{ fontSize: 12 }}>
                    {log.traceId}
                  </Typography.Text>
                  <Button
                    size="small"
                    icon={<CopyOutlined />}
                    aria-label="Copy Trace ID"
                    onClick={() => void copyText('Trace ID', log.traceId)}
                  />
                </Space>
              ) : (
                '—'
              )}
            </Descriptions.Item>
            <Descriptions.Item label="Span ID">
              {log.spanId ? (
                <Space size={8}>
                  <Typography.Text className="pt-mono" style={{ fontSize: 12 }}>
                    {log.spanId}
                  </Typography.Text>
                  <Button
                    size="small"
                    icon={<CopyOutlined />}
                    aria-label="Copy Span ID"
                    onClick={() => void copyText('Span ID', log.spanId)}
                  />
                </Space>
              ) : (
                '—'
              )}
            </Descriptions.Item>
            <Descriptions.Item label="Message">
              <pre
                className="pt-mono"
                style={{
                  margin: 0,
                  whiteSpace: 'pre-wrap',
                  wordBreak: 'break-word',
                  fontSize: 12,
                }}
              >
                {log.body}
              </pre>
            </Descriptions.Item>
          </Descriptions>

          <div>
            <Space style={{ justifyContent: 'space-between', width: '100%', marginBottom: 6 }}>
              <Typography.Text strong>Log Attributes</Typography.Text>
              <Button
                size="small"
                icon={<CopyOutlined />}
                onClick={() => void copyText('Log Attributes', JSON.stringify(maskedLogAttrs, null, 2))}
              >
                Copy JSON
              </Button>
            </Space>
            <pre
              className="pt-mono"
              style={{
                background: 'var(--pt-bg-code)',
                border: '1px solid var(--pt-border)',
                color: 'var(--pt-text-primary)',
                padding: 10,
                borderRadius: 6,
                fontSize: 12,
                overflowX: 'auto',
              }}
            >
              {JSON.stringify(maskedLogAttrs, null, 2)}
            </pre>
          </div>

          <div>
            <Typography.Text strong style={{ display: 'block', marginBottom: 6 }}>
              Resource Attributes
            </Typography.Text>
            <pre
              className="pt-mono"
              style={{
                background: 'var(--pt-bg-code)',
                border: '1px solid var(--pt-border)',
                color: 'var(--pt-text-primary)',
                padding: 10,
                borderRadius: 6,
                fontSize: 12,
                overflowX: 'auto',
              }}
            >
              {JSON.stringify(maskedResAttrs, null, 2)}
            </pre>
          </div>
        </Space>
      )}
    </Drawer>
  );
};
