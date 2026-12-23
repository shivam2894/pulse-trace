import React, { useMemo, useState } from 'react';
import { Button, Card, Segmented, Space, Tag, Tooltip, Typography } from 'antd';
import {
  CaretDownOutlined,
  CaretRightOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import type { SpanItem } from '../../api/client';
import {
  computeRelativeTimeline,
  formatDurationMs,
  isErrorSpan,
  PositionedSpan,
  serviceColor,
} from '../../utils/traceUtils';

interface TraceWaterfallProps {
  positionedSpans: PositionedSpan[];
  totalDurationMs: number;
  selectedSpanId: string | null;
  onSelectSpan: (spanId: string) => void;
}

type ViewMode = 'split' | 'waterfall' | 'tree';

export const TraceWaterfall: React.FC<TraceWaterfallProps> = ({
  positionedSpans,
  totalDurationMs,
  selectedSpanId,
  onSelectSpan,
}) => {
  const [viewMode, setViewMode] = useState<ViewMode>('split');
  const [zoom, setZoom] = useState<1 | 2 | 4>(1);
  const [collapsedIds, setCollapsedIds] = useState<Set<string>>(() => new Set());

  const maxDepth = useMemo(
    () => positionedSpans.reduce((max, p) => Math.max(max, p.depth), 0),
    [positionedSpans],
  );

  const errorSpans = useMemo(
    () => positionedSpans.filter((p) => isErrorSpan(p.span)),
    [positionedSpans],
  );

  const visibleSpans = useMemo(() => {
    if (collapsedIds.size === 0) return positionedSpans;
    const result: PositionedSpan[] = [];
    let skipUntilDepth: number | null = null;
    for (const item of positionedSpans) {
      if (skipUntilDepth !== null) {
        if (item.depth > skipUntilDepth) {
          continue;
        }
        skipUntilDepth = null;
      }
      result.push(item);
      if (item.hasChildren && collapsedIds.has(item.span.spanId)) {
        skipUntilDepth = item.depth;
      }
    }
    return result;
  }, [positionedSpans, collapsedIds]);

  const toggleCollapse = (spanId: string) => {
    setCollapsedIds((prev) => {
      const next = new Set(prev);
      if (next.has(spanId)) next.delete(spanId);
      else next.add(spanId);
      return next;
    });
  };

  const jumpToError = (direction: 1 | -1) => {
    if (errorSpans.length === 0) return;
    const idx = errorSpans.findIndex((e) => e.span.spanId === selectedSpanId);
    const nextIdx =
      idx === -1
        ? 0
        : (idx + direction + errorSpans.length) % errorSpans.length;
    onSelectSpan(errorSpans[nextIdx].span.spanId);
  };

  const slowThresholdMs = Math.max(10, totalDurationMs * 0.4);

  return (
    <Space direction="vertical" size={14} style={{ width: '100%' }}>
      {/* Controls Bar */}
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 8 }}>
        <Space size={8} wrap>
          <Segmented<ViewMode>
            size="small"
            aria-label="Trace view mode"
            value={viewMode}
            onChange={setViewMode}
            options={[
              { label: 'Split', value: 'split' },
              { label: 'Waterfall', value: 'waterfall' },
              { label: 'Span Tree', value: 'tree' },
            ]}
          />
          <Segmented<1 | 2 | 4>
            size="small"
            aria-label="Timeline zoom"
            value={zoom}
            onChange={setZoom}
            options={[
              { label: '1x', value: 1 },
              { label: '2x', value: 2 },
              { label: '4x', value: 4 },
            ]}
          />
          <Button size="small" onClick={() => setCollapsedIds(new Set())}>
            Expand All
          </Button>
          <Button
            size="small"
            onClick={() =>
              setCollapsedIds(
                new Set(positionedSpans.filter((p) => p.hasChildren && p.depth === 0).map((p) => p.span.spanId)),
              )
            }
          >
            Collapse Roots
          </Button>
        </Space>

        {errorSpans.length > 0 && (
          <Space size={6}>
            <Tag color="error" icon={<WarningOutlined />}>
              {errorSpans.length} failed {errorSpans.length === 1 ? 'span' : 'spans'}
            </Tag>
            <Button size="small" onClick={() => jumpToError(1)}>
              Next Error Span
            </Button>
          </Space>
        )}
      </div>

      {/* Synchronized Flame Graph */}
      {viewMode !== 'tree' && (
        <Card size="small" title="Flame Graph (Synchronized)">
          <div style={{ overflowX: 'auto' }}>
            <div style={{ minWidth: `${zoom * 100}%` }}>
              {Array.from({ length: maxDepth + 1 }).map((_, depth) => {
                const rowSpans = positionedSpans.filter((p) => p.depth === depth);
                return (
                  <div
                    key={depth}
                    style={{
                      position: 'relative',
                      height: 26,
                      marginBottom: 3,
                      background: 'var(--pt-bg-subtle)',
                      borderRadius: 4,
                    }}
                  >
                    {rowSpans.map(({ span }) => {
                      const err = isErrorSpan(span);
                      const { leftPct, widthPct } = computeRelativeTimeline(
                        span.offsetMs,
                        span.durationMs,
                        totalDurationMs,
                      );
                      const selected = span.spanId === selectedSpanId;
                      return (
                        <Tooltip
                          key={span.spanId}
                          title={`${span.serviceName} · ${span.spanName} (${formatDurationMs(span.durationMs)})`}
                        >
                          <button
                            type="button"
                            data-testid={`flame-span-${span.spanId}`}
                            onClick={() => onSelectSpan(span.spanId)}
                            aria-label={`Flame span ${span.serviceName} ${span.spanName}`}
                            style={{
                              position: 'absolute',
                              left: `${leftPct}%`,
                              width: `${widthPct}%`,
                              top: 2,
                              bottom: 2,
                              border: selected ? '2px solid #ffffff' : '1px solid rgba(0,0,0,0.2)',
                              borderRadius: 4,
                              background: serviceColor(span.serviceName, err),
                              color: '#ffffff',
                              fontSize: 11,
                              padding: '0 4px',
                              overflow: 'hidden',
                              textOverflow: 'ellipsis',
                              whiteSpace: 'nowrap',
                              cursor: 'pointer',
                              textAlign: 'left',
                            }}
                          >
                            {span.spanName}
                          </button>
                        </Tooltip>
                      );
                    })}
                  </div>
                );
              })}
            </div>
          </div>
        </Card>
      )}

      {/* Synchronized Waterfall & Span Tree */}
      <Card
        size="small"
        title={viewMode === 'tree' ? 'Span Tree' : 'Span Timeline Waterfall'}
        extra={<Tag>{visibleSpans.length} spans</Tag>}
      >
        <div style={{ overflowX: 'auto' }}>
          <div style={{ minWidth: viewMode === 'tree' ? 420 : Math.max(560, zoom * 560) }}>
            {visibleSpans.map(({ span, depth, hasChildren, isOrphan }) => {
              const err = isErrorSpan(span);
              const slow = !err && span.durationMs >= slowThresholdMs;
              const selected = span.spanId === selectedSpanId;
              const isCollapsed = collapsedIds.has(span.spanId);
              const { leftPct, widthPct } = computeRelativeTimeline(
                span.offsetMs,
                span.durationMs,
                totalDurationMs,
              );

              return (
                <div
                  key={span.spanId}
                  role="button"
                  tabIndex={0}
                  aria-selected={selected}
                  onClick={() => onSelectSpan(span.spanId)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter' || e.key === ' ') {
                      e.preventDefault();
                      onSelectSpan(span.spanId);
                    }
                  }}
                  style={{
                    display: 'grid',
                    gridTemplateColumns: viewMode === 'tree' ? '1fr 90px' : '270px 1fr 90px',
                    alignItems: 'center',
                    gap: 8,
                    padding: '6px 8px',
                    borderRadius: 6,
                    cursor: 'pointer',
                    background: selected ? 'var(--pt-selected-row)' : 'transparent',
                    borderBottom: '1px solid var(--pt-border)',
                  }}
                >
                  <div
                    style={{
                      paddingLeft: depth * 14,
                      display: 'flex',
                      alignItems: 'center',
                      gap: 4,
                      minWidth: 0,
                    }}
                  >
                    {hasChildren ? (
                      <button
                        type="button"
                        aria-label={isCollapsed ? `Expand ${span.spanName}` : `Collapse ${span.spanName}`}
                        aria-expanded={!isCollapsed}
                        onClick={(e) => {
                          e.stopPropagation();
                          toggleCollapse(span.spanId);
                        }}
                        style={{
                          background: 'transparent',
                          border: 'none',
                          color: 'var(--pt-text-secondary)',
                          cursor: 'pointer',
                          padding: 2,
                          display: 'inline-flex',
                          alignItems: 'center',
                        }}
                      >
                        {isCollapsed ? <CaretRightOutlined /> : <CaretDownOutlined />}
                      </button>
                    ) : (
                      <span style={{ width: 16, display: 'inline-block', flexShrink: 0 }} />
                    )}
                    <Tag
                      color={err ? 'error' : slow ? 'warning' : 'blue'}
                      style={{ margin: 0, fontSize: 10, flexShrink: 0 }}
                    >
                      {span.serviceName}
                    </Tag>
                    <Typography.Text ellipsis style={{ fontSize: 12 }}>
                      {span.spanName}
                    </Typography.Text>
                    {isOrphan && (
                      <Tag color="default" style={{ margin: 0, fontSize: 10 }}>
                        orphan
                      </Tag>
                    )}
                  </div>

                  {viewMode !== 'tree' && (
                    <div
                      style={{
                        position: 'relative',
                        height: 16,
                        background: 'var(--pt-bg-subtle)',
                        borderRadius: 4,
                      }}
                    >
                      <div
                        style={{
                          position: 'absolute',
                          left: `${leftPct}%`,
                          width: `${widthPct}%`,
                          top: 2,
                          bottom: 2,
                          borderRadius: 3,
                          background: serviceColor(span.serviceName, err),
                        }}
                      />
                    </div>
                  )}

                  <Typography.Text
                    className="pt-num"
                    style={{
                      textAlign: 'right',
                      fontSize: 12,
                      color: err ? 'var(--pt-danger)' : slow ? 'var(--pt-warning)' : 'var(--pt-text-secondary)',
                    }}
                  >
                    {formatDurationMs(span.durationMs)}
                  </Typography.Text>
                </div>
              );
            })}
          </div>
        </div>
      </Card>
    </Space>
  );
};
