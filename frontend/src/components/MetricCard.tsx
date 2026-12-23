import React from 'react';
import { Typography } from 'antd';
import SpotlightCard from './reactbits/SpotlightCard';
import CountUp from './reactbits/CountUp';
import { useTheme } from '../theme/ThemeProvider';

export type MetricTone = 'neutral' | 'accent' | 'success' | 'warning' | 'danger';

interface MetricCardProps {
  label: string;
  value: number | null;
  decimals?: number;
  suffix?: string;
  prefix?: React.ReactNode;
  subtext?: React.ReactNode;
  tone?: MetricTone;
  loading?: boolean;
}

const TONE_SPOTLIGHT: Record<MetricTone, string> = {
  neutral: 'rgba(99, 102, 241, 0.18)',
  accent: 'rgba(99, 102, 241, 0.24)',
  success: 'rgba(16, 185, 129, 0.22)',
  warning: 'rgba(245, 158, 11, 0.22)',
  danger: 'rgba(239, 68, 68, 0.22)',
};

const TONE_VALUE_COLOR: Record<MetricTone, string> = {
  neutral: 'var(--pt-text-primary)',
  accent: 'var(--pt-accent)',
  success: 'var(--pt-success)',
  warning: 'var(--pt-warning)',
  danger: 'var(--pt-danger)',
};

export const MetricCard: React.FC<MetricCardProps> = ({
  label,
  value,
  decimals = 0,
  suffix = '',
  prefix,
  subtext,
  tone = 'neutral',
  loading = false,
}) => {
  const { resolvedTheme } = useTheme();

  return (
    <SpotlightCard
      className={`pt-metric-card pt-metric-tone-${tone}`}
      theme={resolvedTheme}
      spotlightColor={TONE_SPOTLIGHT[tone]}
      intensity={resolvedTheme === 'dark' ? 0.16 : 0.08}
      borderGlow={resolvedTheme === 'dark' ? 0.35 : 0.2}
      spotlightSize={220}
    >
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 6 }}>
        <Typography.Text
          style={{
            fontSize: 12,
            fontWeight: 600,
            textTransform: 'uppercase',
            letterSpacing: '0.04em',
            color: 'var(--pt-text-secondary)',
          }}
        >
          {label}
        </Typography.Text>
        {prefix && <span style={{ color: TONE_VALUE_COLOR[tone], fontSize: 14 }}>{prefix}</span>}
      </div>

      {loading ? (
        <div role="status" aria-label={`Loading ${label}`}>
          <div className="pt-skeleton-line" style={{ width: '46%', height: 28, marginBottom: subtext ? 8 : 0 }} />
          {subtext && <div className="pt-skeleton-line" style={{ width: '64%', height: 12 }} />}
        </div>
      ) : (
        <>
          <div
            className="pt-num"
            style={{
              fontSize: 26,
              fontWeight: 700,
              lineHeight: 1.2,
              color: TONE_VALUE_COLOR[tone],
            }}
          >
            {value === null ? (
              '—'
            ) : (
              <>
                <CountUp
                  to={value}
                  decimals={decimals}
                  duration={0.55}
                  separator=","
                  trigger="load"
                />
                {suffix && (
                  <span style={{ fontSize: 14, fontWeight: 500, marginLeft: 3, color: 'var(--pt-text-secondary)' }}>
                    {suffix}
                  </span>
                )}
              </>
            )}
          </div>

          {subtext && (
            <div style={{ marginTop: 6, fontSize: 12, color: 'var(--pt-text-muted)' }}>
              {subtext}
            </div>
          )}
        </>
      )}
    </SpotlightCard>
  );
};
