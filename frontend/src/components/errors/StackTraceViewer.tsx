import React, { useState } from 'react';
import { Button, Card, Empty, message, Space, Switch, Tag, Typography } from 'antd';
import { CopyOutlined } from '@ant-design/icons';
import type { StackFrameItem } from '../../api/client';

interface StackTraceViewerProps {
  frames: StackFrameItem[];
  rawStacktrace?: string | null;
}

export const StackTraceViewer: React.FC<StackTraceViewerProps> = ({
  frames,
  rawStacktrace,
}) => {
  const [showLibraryFrames, setShowLibraryFrames] = useState(false);
  const [showRawStack, setShowRawStack] = useState(false);

  const libraryCount = frames.filter((f) => f.libraryFrame).length;
  const visibleFrames = showLibraryFrames ? frames : frames.filter((f) => !f.libraryFrame);

  const handleCopy = async () => {
    const text = rawStacktrace || frames.map((f) => f.raw).join('\n');
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
      message.success('Stack trace copied to clipboard');
    } catch {
      message.warning('Clipboard copy unavailable');
    }
  };

  return (
    <Card
      size="small"
      title="Stack Trace & Culprit Analysis"
      extra={
        <Space wrap size={8}>
          {libraryCount > 0 && (
            <Space size={6}>
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                Show library frames ({libraryCount} collapsed)
              </Typography.Text>
              <Switch
                aria-label="Show library frames"
                checked={showLibraryFrames}
                onChange={setShowLibraryFrames}
              />
            </Space>
          )}
          {rawStacktrace && (
            <Button size="small" onClick={() => setShowRawStack((v) => !v)}>
              {showRawStack ? 'Parsed Frames' : 'Raw Stack Trace'}
            </Button>
          )}
          {(rawStacktrace || frames.length > 0) && (
            <Button size="small" icon={<CopyOutlined />} onClick={() => void handleCopy()}>
              Copy
            </Button>
          )}
        </Space>
      }
    >
      {showRawStack && rawStacktrace ? (
        <pre
          className="pt-mono"
          style={{
            background: 'var(--pt-bg-code)',
            border: '1px solid var(--pt-border)',
            color: 'var(--pt-text-primary)',
            padding: 12,
            borderRadius: 6,
            overflowX: 'auto',
            fontSize: 12,
            margin: 0,
          }}
        >
          {rawStacktrace}
        </pre>
      ) : visibleFrames.length === 0 ? (
        <Empty
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          description={
            frames.length > 0
              ? 'Only framework/library frames present. Toggle "Show library frames" to inspect them.'
              : 'No stack trace was emitted with this error.'
          }
        />
      ) : (
        <Space direction="vertical" size={6} style={{ width: '100%' }}>
          {visibleFrames.map((f, idx) => (
            <div
              key={`${f.className}-${f.methodName}-${idx}`}
              data-testid={f.culprit ? 'culprit-frame' : f.libraryFrame ? 'library-frame' : 'app-frame'}
              style={{
                padding: '8px 12px',
                borderRadius: 6,
                background: f.culprit
                  ? 'var(--pt-culprit-bg)'
                  : f.libraryFrame
                    ? 'var(--pt-bg-subtle)'
                    : 'var(--pt-app-frame-bg)',
                border: f.culprit
                  ? '1px solid var(--pt-culprit-border)'
                  : '1px solid var(--pt-border)',
                borderLeft: f.culprit ? '4px solid var(--pt-warning)' : undefined,
              }}
            >
              <Space wrap>
                {f.culprit && <Tag color="gold">Culprit</Tag>}
                {f.libraryFrame && <Tag>Library</Tag>}
                {!f.libraryFrame && !f.culprit && <Tag color="green">App</Tag>}
                <Typography.Text
                  code
                  className="pt-mono"
                  type={f.libraryFrame ? 'secondary' : undefined}
                  strong={f.culprit}
                  style={{ fontSize: 12 }}
                >
                  {f.raw}
                </Typography.Text>
              </Space>
            </div>
          ))}
        </Space>
      )}
    </Card>
  );
};
