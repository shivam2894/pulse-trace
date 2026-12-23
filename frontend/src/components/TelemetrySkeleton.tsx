import React from 'react';

export type TelemetrySkeletonVariant = 'kpi-row' | 'chart' | 'table' | 'panel';

export interface TelemetrySkeletonProps {
  variant?: TelemetrySkeletonVariant;
  count?: number;
  height?: number;
  label?: string;
}

export const TelemetrySkeleton: React.FC<TelemetrySkeletonProps> = ({
  variant = 'panel',
  count = 4,
  height = 180,
  label = 'Loading telemetry',
}) => {
  if (variant === 'kpi-row') {
    return (
      <div
        role="status"
        aria-label={label}
        style={{
          display: 'grid',
          gridTemplateColumns: `repeat(${Math.max(1, count)}, minmax(0, 1fr))`,
          gap: 12,
        }}
      >
        {Array.from({ length: count }).map((_, idx) => (
          <div key={idx} className="pt-skeleton-card">
            <div className="pt-skeleton-line" style={{ width: '48%', height: 11, marginBottom: 12 }} />
            <div className="pt-skeleton-line" style={{ width: '36%', height: 26, marginBottom: 8 }} />
            <div className="pt-skeleton-line" style={{ width: '62%', height: 11 }} />
          </div>
        ))}
      </div>
    );
  }

  if (variant === 'chart') {
    return (
      <div role="status" aria-label={label} className="pt-skeleton-card" style={{ height }}>
        <div className="pt-skeleton-line" style={{ width: '28%', height: 13, marginBottom: 16 }} />
        <div
          className="pt-skeleton-line"
          style={{ width: '100%', height: Math.max(80, height - 64), borderRadius: 8 }}
        />
      </div>
    );
  }

  if (variant === 'table') {
    return (
      <div role="status" aria-label={label} className="pt-skeleton-card">
        <div className="pt-skeleton-line" style={{ width: '100%', height: 28, marginBottom: 10 }} />
        {Array.from({ length: count }).map((_, idx) => (
          <div
            key={idx}
            className="pt-skeleton-line"
            style={{ width: '100%', height: 34, marginBottom: idx === count - 1 ? 0 : 6 }}
          />
        ))}
      </div>
    );
  }

  return (
    <div role="status" aria-label={label} className="pt-skeleton-card" style={{ minHeight: height }}>
      <div className="pt-skeleton-line" style={{ width: '34%', height: 14, marginBottom: 14 }} />
      <div className="pt-skeleton-line" style={{ width: '88%', height: 12, marginBottom: 8 }} />
      <div className="pt-skeleton-line" style={{ width: '72%', height: 12 }} />
    </div>
  );
};
