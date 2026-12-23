import React from 'react';
import { Tag } from 'antd';

export type StatusKind =
  | 'HEALTHY'
  | 'DEGRADED'
  | 'ERROR'
  | 'ONLINE'
  | 'STALE'
  | 'OFFLINE'
  | 'ACTIVE'
  | 'ARCHIVED'
  | 'REVOKED'
  | 'IDENTIFIED'
  | 'INFERRED'
  | 'UNAVAILABLE';

const STATUS_STYLE: Record<
  StatusKind,
  { color: string; label?: string; dotClass: string; glyph: string }
> = {
  HEALTHY: { color: 'success', dotClass: 'pt-status-dot-live', glyph: '●' },
  ONLINE: { color: 'success', dotClass: 'pt-status-dot-live', glyph: '●' },
  ACTIVE: { color: 'success', dotClass: 'pt-status-dot-live', glyph: '●' },
  IDENTIFIED: { color: 'gold', label: 'Identified App Frame', dotClass: 'pt-status-dot-accent', glyph: '◆' },
  DEGRADED: { color: 'warning', dotClass: 'pt-status-dot-warn', glyph: '▲' },
  STALE: { color: 'warning', dotClass: 'pt-status-dot-warn', glyph: '▲' },
  INFERRED: { color: 'orange', label: 'Inferred (Library Only)', dotClass: 'pt-status-dot-warn', glyph: '◇' },
  ERROR: { color: 'error', dotClass: 'pt-status-dot-error', glyph: '■' },
  OFFLINE: { color: 'error', dotClass: 'pt-status-dot-error', glyph: '■' },
  REVOKED: { color: 'error', dotClass: 'pt-status-dot-error', glyph: '■' },
  ARCHIVED: { color: 'default', dotClass: 'pt-status-dot-muted', glyph: '○' },
  UNAVAILABLE: { color: 'default', label: 'Unavailable', dotClass: 'pt-status-dot-muted', glyph: '○' },
};

export const StatusBadge: React.FC<{ status: StatusKind; label?: string }> = ({ status, label }) => {
  const cfg = STATUS_STYLE[status] ?? { color: 'default', dotClass: 'pt-status-dot-muted', glyph: '○' };
  return (
    <Tag
      color={cfg.color}
      className="pt-status-badge"
      style={{ margin: 0, fontWeight: 500, borderRadius: 6 }}
    >
      <span className={`pt-status-dot ${cfg.dotClass}`} aria-hidden="true">
        {cfg.dotClass === 'pt-status-dot-live' ? '' : cfg.glyph}
      </span>
      <span>{label ?? cfg.label ?? status}</span>
    </Tag>
  );
};
