import React, { useEffect, useState } from 'react';
import { Button, Popover, Select, Space, Typography } from 'antd';
import { ClockCircleOutlined, EnvironmentOutlined, SearchOutlined } from '@ant-design/icons';
import { TIME_RANGE_PRESETS, TimeRangePreset, useGlobalContext } from '../context/GlobalContext';

interface GlobalContextBarProps {
  onOpenCommandPalette: () => void;
  compact?: boolean;
}

function toLocalInputValue(iso: string): string {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export const GlobalContextBar: React.FC<GlobalContextBarProps> = ({
  onOpenCommandPalette,
  compact = false,
}) => {
  const {
    timeRange,
    setTimeRange,
    customFrom,
    customTo,
    setCustomRange,
    fromIso,
    toIso,
    environment,
    setEnvironment,
    environments,
    timePopoverOpen,
    setTimePopoverOpen,
    envDropdownOpen,
    setEnvDropdownOpen,
  } = useGlobalContext();

  const [draftFrom, setDraftFrom] = useState(() => toLocalInputValue(customFrom || fromIso));
  const [draftTo, setDraftTo] = useState(() => toLocalInputValue(customTo || toIso));
  const [rangeError, setRangeError] = useState<string | null>(null);

  useEffect(() => {
    if (timePopoverOpen) {
      setDraftFrom(toLocalInputValue(customFrom || fromIso));
      setDraftTo(toLocalInputValue(customTo || toIso));
      setRangeError(null);
    }
  }, [timePopoverOpen, customFrom, customTo, fromIso, toIso]);

  const applyCustomRange = () => {
    const start = new Date(draftFrom);
    const end = new Date(draftTo);
    if (Number.isNaN(start.getTime()) || Number.isNaN(end.getTime())) {
      setRangeError('Please enter valid start and end timestamps.');
      return;
    }
    if (start >= end) {
      setRangeError('Start time must be earlier than end time.');
      return;
    }
    setRangeError(null);
    setCustomRange(start.toISOString(), end.toISOString());
    setTimePopoverOpen(false);
  };

  const selectedTimeLabel =
    timeRange === 'custom' && customFrom && customTo
      ? `${new Date(customFrom).toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' })} – ${new Date(customTo).toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' })}`
      : (TIME_RANGE_PRESETS.find((p) => p.value === timeRange)?.label ?? 'Last 1h');

  const isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/i.test(navigator.platform);

  const timeContent = (
    <div style={{ width: 310 }}>
      <Typography.Text strong style={{ fontSize: 12, display: 'block', marginBottom: 8 }}>
        Quick Ranges
      </Typography.Text>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0, 1fr))', gap: 6, marginBottom: 12 }}>
        {TIME_RANGE_PRESETS.filter((p) => p.value !== 'custom').map((preset) => (
          <Button
            key={preset.value}
            size="small"
            type={timeRange === preset.value ? 'primary' : 'default'}
            onClick={() => {
              setTimeRange(preset.value as TimeRangePreset);
              setTimePopoverOpen(false);
            }}
          >
            {preset.label}
          </Button>
        ))}
      </div>
      <div style={{ borderTop: '1px solid var(--pt-border)', paddingTop: 10 }}>
        <Typography.Text strong style={{ fontSize: 12, display: 'block', marginBottom: 6 }}>
          Custom Range ({Intl.DateTimeFormat().resolvedOptions().timeZone})
        </Typography.Text>
        <Space direction="vertical" size={6} style={{ width: '100%' }}>
          <label style={{ fontSize: 11, color: 'var(--pt-text-secondary)', display: 'block' }}>
            From
            <input
              type="datetime-local"
              aria-label="Custom start time"
              value={draftFrom}
              onChange={(e) => setDraftFrom(e.target.value)}
              style={{
                width: '100%',
                marginTop: 2,
                padding: '4px 8px',
                borderRadius: 6,
                border: '1px solid var(--pt-border-strong)',
                background: 'var(--pt-bg-subtle)',
                color: 'var(--pt-text-primary)',
                fontSize: 12,
              }}
            />
          </label>
          <label style={{ fontSize: 11, color: 'var(--pt-text-secondary)', display: 'block' }}>
            To
            <input
              type="datetime-local"
              aria-label="Custom end time"
              value={draftTo}
              onChange={(e) => setDraftTo(e.target.value)}
              style={{
                width: '100%',
                marginTop: 2,
                padding: '4px 8px',
                borderRadius: 6,
                border: '1px solid var(--pt-border-strong)',
                background: 'var(--pt-bg-subtle)',
                color: 'var(--pt-text-primary)',
                fontSize: 12,
              }}
            />
          </label>
          {rangeError && (
            <Typography.Text type="danger" style={{ fontSize: 11 }}>
              {rangeError}
            </Typography.Text>
          )}
          <Button type="primary" size="small" block onClick={applyCustomRange}>
            Apply Custom Range
          </Button>
        </Space>
      </div>
    </div>
  );

  return (
    <div
      role="region"
      aria-label="Global telemetry context"
      style={{
        minHeight: 'var(--pt-context-bar-height)',
        padding: compact ? '6px 14px' : '6px 24px',
        background: 'var(--pt-glass-bg)',
        backdropFilter: 'var(--pt-glass-blur)',
        borderBottom: '1px solid var(--pt-border)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        flexWrap: 'wrap',
        gap: 8,
        position: 'sticky',
        top: 'var(--pt-header-height)',
        zIndex: 'var(--pt-z-context)' as unknown as number,
      }}
    >
      <Space size={8} wrap align="center">
        <Popover
          content={timeContent}
          trigger="click"
          open={timePopoverOpen}
          onOpenChange={setTimePopoverOpen}
          placement="bottomLeft"
        >
          <Button
            size="small"
            icon={<ClockCircleOutlined />}
            aria-label="Select global time range"
            className="pt-num"
          >
            {selectedTimeLabel}
          </Button>
        </Popover>

        <Select
          size="small"
          aria-label="Global environment filter"
          open={envDropdownOpen}
          onOpenChange={setEnvDropdownOpen}
          value={environment}
          onChange={setEnvironment}
          style={{ minWidth: compact ? 132 : 168 }}
          suffixIcon={<EnvironmentOutlined />}
          options={[
            { label: 'All environments', value: '' },
            ...environments.map((env) => ({ label: env, value: env })),
          ]}
        />
      </Space>

      <Button
        size="small"
        icon={<SearchOutlined />}
        onClick={onOpenCommandPalette}
        aria-label="Open command palette"
        style={{
          color: 'var(--pt-text-secondary)',
          borderColor: 'var(--pt-border)',
          background: 'var(--pt-bg-subtle)',
        }}
      >
        <span>{compact ? 'Search' : 'Jump to view or action'}</span>
        {!compact && (
          <kbd
            style={{
              marginLeft: 8,
              padding: '1px 5px',
              fontSize: 11,
              fontFamily: 'var(--pt-font-mono)',
              borderRadius: 4,
              border: '1px solid var(--pt-border-strong)',
              background: 'var(--pt-bg-surface)',
              color: 'var(--pt-text-muted)',
            }}
          >
            {isMac ? '⌘K' : 'Ctrl+K'}
          </kbd>
        )}
      </Button>
    </div>
  );
};
