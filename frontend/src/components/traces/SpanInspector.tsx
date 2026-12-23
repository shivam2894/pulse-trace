import React from 'react';
import { Alert, Card, Collapse, Descriptions, Empty, Space, Tag, Typography } from 'antd';
import { Link } from 'react-router-dom';
import type { SpanItem } from '../../api/client';
import { StatusBadge } from '../StatusBadge';
import {
  filterAttributeKeys,
  formatDurationMs,
  isErrorSpan,
  sanitizeAttributeValue,
} from '../../utils/traceUtils';

interface SpanInspectorProps {
  span: SpanItem | null;
}

function renderAttrTable(entries: Array<[string, string]>) {
  if (entries.length === 0) {
    return <Typography.Text type="secondary">None</Typography.Text>;
  }
  return (
    <Descriptions size="small" column={1} bordered>
      {entries.map(([k, v]) => (
        <Descriptions.Item key={k} label={<span className="pt-mono" style={{ fontSize: 11 }}>{k}</span>}>
          <Typography.Text code style={{ fontSize: 11, wordBreak: 'break-all' }}>
            {sanitizeAttributeValue(k, v)}
          </Typography.Text>
        </Descriptions.Item>
      ))}
    </Descriptions>
  );
}

export const SpanInspector: React.FC<SpanInspectorProps> = ({ span }) => {
  if (!span) {
    return (
      <Card size="small" title="Span Details">
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="Select a span in the waterfall or tree." />
      </Card>
    );
  }

  const err = isErrorSpan(span);
  const httpAttrs = filterAttributeKeys(span.spanAttributes, ['http.', 'url.', 'server.', 'client.']);
  const dbAttrs = filterAttributeKeys(span.spanAttributes, ['db.']);
  const identityAttrs = filterAttributeKeys(span.resourceAttributes, ['pulsetrace.']);
  const allSpanAttrs = Object.entries(span.spanAttributes ?? {}).sort(([a], [b]) => a.localeCompare(b));
  const allResourceAttrs = Object.entries(span.resourceAttributes ?? {}).sort(([a], [b]) => a.localeCompare(b));

  return (
    <Card
      size="small"
      title="Span Details"
      extra={<StatusBadge status={err ? 'ERROR' : 'HEALTHY'} label={span.statusCode || 'OK'} />}
    >
      <Space direction="vertical" size={12} style={{ width: '100%' }}>
        {err && span.statusMessage && (
          <Alert type="error" showIcon message="Span Error" description={span.statusMessage} />
        )}

        <Descriptions size="small" column={1} bordered>
          <Descriptions.Item label="Span Name">
            <Typography.Text strong>{span.spanName}</Typography.Text>
          </Descriptions.Item>
          <Descriptions.Item label="Service">
            <Link to={`/services/${encodeURIComponent(span.serviceName)}`}>
              <Tag color="blue">{span.serviceName}</Tag>
            </Link>
          </Descriptions.Item>
          <Descriptions.Item label="Span ID">
            <Typography.Text className="pt-mono" style={{ fontSize: 12 }}>{span.spanId}</Typography.Text>
          </Descriptions.Item>
          <Descriptions.Item label="Parent Span ID">
            <Typography.Text className="pt-mono" style={{ fontSize: 12 }}>
              {span.parentSpanId || 'Root span'}
            </Typography.Text>
          </Descriptions.Item>
          <Descriptions.Item label="Kind">{span.spanKind || 'INTERNAL'}</Descriptions.Item>
          <Descriptions.Item label="Offset / Duration">
            <span className="pt-num">
              +{formatDurationMs(span.offsetMs)} / {formatDurationMs(span.durationMs)}
            </span>
          </Descriptions.Item>
          <Descriptions.Item label="Start Time">
            <span className="pt-num">{new Date(span.startTime).toLocaleString()}</span>
          </Descriptions.Item>
        </Descriptions>

        <Collapse
          size="small"
          defaultActiveKey={['http', 'db', 'events']}
          items={[
            {
              key: 'http',
              label: 'HTTP Attributes',
              children: renderAttrTable(httpAttrs),
            },
            {
              key: 'db',
              label: 'Database / SQL Attributes',
              children: renderAttrTable(dbAttrs),
            },
            {
              key: 'identity',
              label: `PulseTrace Identity (${identityAttrs.length})`,
              children: renderAttrTable(identityAttrs),
            },
            {
              key: 'all-span',
              label: `All Span Attributes (${allSpanAttrs.length})`,
              children: renderAttrTable(allSpanAttrs),
            },
            {
              key: 'all-resource',
              label: `Resource Attributes (${allResourceAttrs.length})`,
              children: renderAttrTable(allResourceAttrs),
            },
            {
              key: 'events',
              label: `Events (${span.events?.length ?? 0})`,
              children:
                !span.events || span.events.length === 0 ? (
                  <Typography.Text type="secondary">No span events</Typography.Text>
                ) : (
                  <Space direction="vertical" size={8} style={{ width: '100%' }}>
                    {span.events.map((ev, idx) => (
                      <Card key={idx} size="small">
                        <Typography.Text strong style={{ fontSize: 12 }}>{ev.name}</Typography.Text>
                        <div style={{ fontSize: 11, color: 'var(--pt-text-muted)', marginBottom: 4 }}>
                          {new Date(ev.timestamp).toLocaleTimeString()}
                        </div>
                        {renderAttrTable(Object.entries(ev.attributes ?? {}))}
                      </Card>
                    ))}
                  </Space>
                ),
            },
          ]}
        />
      </Space>
    </Card>
  );
};
