import React, { useEffect, useRef } from 'react';
import uPlot from 'uplot';
import 'uplot/dist/uPlot.min.css';
import { Empty, Typography } from 'antd';
import { useTheme } from '../theme/ThemeProvider';

export interface UPlotSeriesConfig {
  label: string;
  stroke: string;
  values: number[];
  dash?: number[];
  fill?: string;
}

interface UPlotTimeSeriesChartProps {
  title: string;
  timestamps: number[];
  series: UPlotSeriesConfig[];
  height?: number;
  unit?: string;
}

export const UPlotTimeSeriesChart: React.FC<UPlotTimeSeriesChartProps> = ({
  title,
  timestamps,
  series,
  height = 190,
  unit = '',
}) => {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const plotRef = useRef<uPlot | null>(null);
  const { resolvedTheme } = useTheme();

  useEffect(() => {
    const el = containerRef.current;
    if (!el || timestamps.length === 0 || series.length === 0) {
      return undefined;
    }

    const probe = document.createElement('canvas');
    if (typeof probe.getContext !== 'function' || !probe.getContext('2d')) {
      return undefined;
    }

    const width = Math.max(260, el.clientWidth || 360);
    const data: uPlot.AlignedData = [timestamps, ...series.map((s) => s.values)];
    const axisStroke = resolvedTheme === 'dark' ? '#94a3b8' : '#64748b';
    const gridStroke = resolvedTheme === 'dark' ? 'rgba(148, 163, 184, 0.1)' : 'rgba(15, 23, 42, 0.07)';

    const opts: uPlot.Options = {
      width,
      height,
      scales: {
        x: { time: true },
      },
      axes: [
        {
          stroke: axisStroke,
          grid: { stroke: gridStroke },
        },
        {
          stroke: axisStroke,
          grid: { stroke: gridStroke },
          size: unit ? 64 : 52,
          values: (_u, vals) => vals.map((v) => (unit ? `${v}${unit}` : `${v}`)),
        },
      ],
      series: [
        {},
        ...series.map((s) => ({
          label: s.label,
          stroke: s.stroke,
          width: 2,
          dash: s.dash,
          fill: s.fill,
          value: (_u: uPlot, rawValue: number | null) =>
            rawValue === null || rawValue === undefined
              ? '—'
              : `${Number(rawValue).toFixed(unit === '' ? 0 : 2)}${unit}`,
        })),
      ],
    };

    try {
      plotRef.current = new uPlot(opts, data, el);
    } catch {
      // jsdom does not implement HTMLCanvasElement.getContext('2d')
      return undefined;
    }

    const observer =
      typeof ResizeObserver !== 'undefined'
        ? new ResizeObserver((entries) => {
            const entry = entries[0];
            if (entry && plotRef.current && entry.contentRect.width > 0) {
              plotRef.current.setSize({ width: entry.contentRect.width, height });
            }
          })
        : null;
    observer?.observe(el);

    return () => {
      observer?.disconnect();
      plotRef.current?.destroy();
      plotRef.current = null;
    };
  }, [timestamps, series, height, unit, resolvedTheme]);

  if (timestamps.length === 0) {
    return (
      <div className="pt-chart-surface" style={{ padding: '12px 14px' }}>
        <Typography.Text strong>{title}</Typography.Text>
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No time-series points" />
      </div>
    );
  }

  return (
    <div
      className="pt-chart-surface"
      data-testid={`uplot-chart-${title.toLowerCase().replace(/[^a-z0-9]+/g, '-')}`}
    >
      <Typography.Text strong style={{ display: 'block', marginBottom: 6 }}>
        {title}
      </Typography.Text>
      <div ref={containerRef} style={{ width: '100%' }} />
    </div>
  );
};
