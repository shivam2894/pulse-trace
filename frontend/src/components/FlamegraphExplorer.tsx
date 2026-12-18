import React, { useMemo, useState } from 'react';
import { Button, Empty, Input, Space, Tag, Tooltip, Typography } from 'antd';
import { CompressOutlined, SearchOutlined } from '@ant-design/icons';
import { PyroscopeFlamegraphResponse } from '../api/client';

interface FlamegraphExplorerProps {
  data?: PyroscopeFlamegraphResponse | null;
  profileType?: string;
}

interface FrameNode {
  key: string;
  level: number;
  x: number;
  width: number;
  total: number;
  self: number;
  name: string;
}

function formatUnitValue(value: number, profileType?: string): string {
  const t = (profileType || '').toLowerCase();
  if (t.includes('bytes') || t.includes('space')) {
    if (value >= 1024 * 1024) return `${(value / (1024 * 1024)).toFixed(2)} MiB`;
    if (value >= 1024) return `${(value / 1024).toFixed(1)} KiB`;
    return `${value} B`;
  }
  if (t.includes('cpu') || t.includes('nanoseconds') || t.includes('wall') || t.includes('delay')) {
    if (value >= 1_000_000_000) return `${(value / 1_000_000_000).toFixed(2)} s`;
    if (value >= 1_000_000) return `${(value / 1_000_000).toFixed(2)} ms`;
    if (value >= 1_000) return `${(value / 1_000).toFixed(1)} us`;
    return `${value} ns`;
  }
  return value.toLocaleString();
}

function frameColor(name: string, highlighted: boolean): string {
  if (highlighted) return '#6366f1';
  let hash = 0;
  for (let i = 0; i < name.length; i++) {
    hash = (hash * 31 + name.charCodeAt(i)) | 0;
  }
  const hue = 18 + (Math.abs(hash) % 34); // warm amber/coral palette
  const sat = 72 + (Math.abs(hash >> 3) % 16);
  const light = 48 + (Math.abs(hash >> 6) % 14);
  return `hsl(${hue}, ${sat}%, ${light}%)`;
}

export const FlamegraphExplorer: React.FC<FlamegraphExplorerProps> = ({ data, profileType }) => {
  const [search, setSearch] = useState('');
  const [zoomFrame, setZoomFrame] = useState<FrameNode | null>(null);

  const payload = data?.flamegraph || data?.flamebearer;
  const totalRoot = payload?.total ?? 0;
  const names = payload?.names ?? [];
  const levels = payload?.levels ?? [];

  const parsedFrames = useMemo(() => {
    if (!names.length || !levels.length || totalRoot <= 0) return [];
    const out: FrameNode[] = [];
    for (let lvl = 0; lvl < levels.length; lvl++) {
      const row = levels[lvl];
      if (!Array.isArray(row)) continue;
      let cursor = 0;
      for (let i = 0; i + 3 < row.length; i += 4) {
        const xOffset = Number(row[i]) || 0;
        const totalVal = Number(row[i + 1]) || 0;
        const selfVal = Number(row[i + 2]) || 0;
        const nameIdx = Number(row[i + 3]);
        const x = cursor + xOffset;
        cursor = x + totalVal;
        const name = names[nameIdx] ?? 'unknown';
        if (totalVal <= 0) continue;
        out.push({
          key: `${lvl}-${i}-${nameIdx}`,
          level: lvl,
          x,
          width: totalVal,
          total: totalVal,
          self: selfVal,
          name,
        });
      }
    }
    return out;
  }, [names, levels, totalRoot]);

  const query = search.trim().toLowerCase();

  const visibleFrames = useMemo(() => {
    if (!zoomFrame) return parsedFrames;
    const zStart = zoomFrame.x;
    const zEnd = zoomFrame.x + zoomFrame.width;
    return parsedFrames.filter(
      (f) => f.level >= zoomFrame.level && f.x + f.width > zStart && f.x < zEnd,
    );
  }, [parsedFrames, zoomFrame]);

  const matchCount = useMemo(() => {
    if (!query) return 0;
    return visibleFrames.filter((f) => f.name.toLowerCase().includes(query)).length;
  }, [visibleFrames, query]);

  if (!payload || totalRoot <= 0 || parsedFrames.length === 0) {
    return (
      <Empty
        image={Empty.PRESENTED_IMAGE_SIMPLE}
        description="No flamegraph frames recorded for the selected service and time window."
      />
    );
  }

  const viewStart = zoomFrame ? zoomFrame.x : 0;
  const viewWidth = zoomFrame ? zoomFrame.width : totalRoot;
  const maxLevel = visibleFrames.reduce((m, f) => Math.max(m, f.level), 0);
  const minLevel = zoomFrame ? zoomFrame.level : 0;
  const rowHeight = 24;
  const levelCount = Math.max(1, maxLevel - minLevel + 1);

  return (
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, justifyContent: 'space-between', alignItems: 'center' }}>
        <Space wrap size={8}>
          <Input
            allowClear
            prefix={<SearchOutlined />}
            placeholder="Filter functions or symbols..."
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            style={{ width: 280 }}
            aria-label="Filter flamegraph functions"
          />
          {query && <Tag color="indigo">{matchCount} matching frames</Tag>}
        </Space>
        <Space wrap size={8}>
          {zoomFrame && (
            <>
              <Tag color="blue">Zoomed: {zoomFrame.name}</Tag>
              <Button size="small" icon={<CompressOutlined />} onClick={() => setZoomFrame(null)}>
                Reset Zoom
              </Button>
            </>
          )}
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            Total: {formatUnitValue(totalRoot, profileType)} · Click any frame to zoom
          </Typography.Text>
        </Space>
      </div>

      <div
        role="region"
        aria-label="Interactive flamegraph"
        style={{
          position: 'relative',
          width: '100%',
          height: Math.min(520, levelCount * rowHeight + 8),
          overflowY: 'auto',
          overflowX: 'hidden',
          border: '1px solid var(--pt-border)',
          borderRadius: 8,
          background: 'var(--pt-surface-elevated, var(--pt-surface))',
          padding: 4,
        }}
      >
        <div style={{ position: 'relative', width: '100%', height: levelCount * rowHeight }}>
          {visibleFrames.map((frame) => {
            const clampedStart = Math.max(frame.x, viewStart);
            const clampedEnd = Math.min(frame.x + frame.width, viewStart + viewWidth);
            const leftPct = ((clampedStart - viewStart) / viewWidth) * 100;
            const widthPct = ((clampedEnd - clampedStart) / viewWidth) * 100;
            if (widthPct < 0.12) return null;

            const pctOfRoot = ((frame.total / totalRoot) * 100).toFixed(2);
            const selfPct = ((frame.self / totalRoot) * 100).toFixed(2);
            const isMatch = Boolean(query && frame.name.toLowerCase().includes(query));
            const dimmed = Boolean(query && !isMatch);
            const topPx = (frame.level - minLevel) * rowHeight;

            return (
              <Tooltip
                key={frame.key}
                mouseEnterDelay={0.15}
                title={
                  <div style={{ fontSize: 12 }}>
                    <div style={{ fontWeight: 600, wordBreak: 'break-all', marginBottom: 4 }}>{frame.name}</div>
                    <div>Total: {formatUnitValue(frame.total, profileType)} ({pctOfRoot}%)</div>
                    <div>Self: {formatUnitValue(frame.self, profileType)} ({selfPct}%)</div>
                  </div>
                }
              >
                <button
                  type="button"
                  onClick={() => setZoomFrame(frame)}
                  style={{
                    position: 'absolute',
                    left: `${leftPct}%`,
                    width: `calc(${widthPct}% - 1px)`,
                    top: topPx,
                    height: rowHeight - 2,
                    border: isMatch ? '1px solid #ffffff' : '1px solid rgba(0,0,0,0.18)',
                    borderRadius: 3,
                    background: frameColor(frame.name, isMatch),
                    opacity: dimmed ? 0.32 : 1,
                    color: '#ffffff',
                    fontSize: 11,
                    fontWeight: 500,
                    lineHeight: `${rowHeight - 4}px`,
                    padding: '0 4px',
                    textAlign: 'left',
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                    whiteSpace: 'nowrap',
                    cursor: 'pointer',
                  }}
                >
                  {widthPct > 2.5 ? `${frame.name} (${pctOfRoot}%)` : ''}
                </button>
              </Tooltip>
            );
          })}
        </div>
      </div>
    </Space>
  );
};

export { formatUnitValue };
