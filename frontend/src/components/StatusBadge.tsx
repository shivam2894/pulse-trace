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

const STATUS_STYLE: Record<StatusKind, { color: string; label?: string }> = {
  HEALTHY: { color: 'success' },
  ONLINE: { color: 'success' },
  ACTIVE: { color: 'success' },
  IDENTIFIED: { color: 'gold', label: 'Identified App Frame' },
  DEGRADED: { color: 'warning' },
  STALE: { color: 'warning' },
  INFERRED: { color: 'orange', label: 'Inferred (Library Only)' },
  ERROR: { color: 'error' },
  OFFLINE: { color: 'error' },
  REVOKED: { color: 'error' },
  ARCHIVED: { color: 'default' },
  UNAVAILABLE: { color: 'default', label: 'Unavailable' },
};

export const StatusBadge: React.FC<{ status: StatusKind; label?: string }> = ({ status, label }) => {
  const cfg = STATUS_STYLE[status] ?? { color: 'default' };
  return (
    <Tag color={cfg.color} style={{ margin: 0, fontWeight: 500, borderRadius: 6 }}>
      {label ?? cfg.label ?? status}
    </Tag>
  );
};
