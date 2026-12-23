import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { ThemeProvider } from '../theme/ThemeProvider';
import { MetricCard } from '../components/MetricCard';
import { StatusBadge } from '../components/StatusBadge';
import { TelemetrySkeleton } from '../components/TelemetrySkeleton';
import { PT_DURATION, PT_EASE } from '../motion/presets';

describe('UI-1C Visual Foundation', () => {
  it('exports Precision Instrument motion presets', () => {
    expect(PT_EASE).toEqual([0.23, 1, 0.32, 1]);
    expect(PT_DURATION.fast).toBe(0.14);
    expect(PT_DURATION.base).toBe(0.2);
  });

  it('renders MetricCard loading skeleton without losing card chrome', () => {
    render(
      <ThemeProvider>
        <MetricCard label="Error Rate" value={1.25} suffix="%" tone="danger" loading />
      </ThemeProvider>,
    );
    expect(screen.getByText('Error Rate')).toBeInTheDocument();
    expect(screen.getByRole('status', { name: 'Loading Error Rate' })).toBeInTheDocument();
  });

  it('renders StatusBadge with semantic indicator glyph alongside text', () => {
    const { container } = render(
      <ThemeProvider>
        <div>
          <StatusBadge status="HEALTHY" />
          <StatusBadge status="DEGRADED" />
          <StatusBadge status="ERROR" />
        </div>
      </ThemeProvider>,
    );
    expect(screen.getByText('HEALTHY')).toBeInTheDocument();
    expect(screen.getByText('DEGRADED')).toBeInTheDocument();
    expect(screen.getByText('ERROR')).toBeInTheDocument();
    expect(container.querySelector('.pt-status-dot-live')).toBeInTheDocument();
    expect(container.querySelector('.pt-status-dot-warn')).toBeInTheDocument();
    expect(container.querySelector('.pt-status-dot-error')).toBeInTheDocument();
  });

  it('renders TelemetrySkeleton variants with accessible status role', () => {
    render(
      <ThemeProvider>
        <TelemetrySkeleton variant="kpi-row" count={3} label="Loading KPIs" />
        <TelemetrySkeleton variant="chart" label="Loading chart" />
        <TelemetrySkeleton variant="table" count={4} label="Loading table" />
      </ThemeProvider>,
    );
    expect(screen.getByRole('status', { name: 'Loading KPIs' })).toBeInTheDocument();
    expect(screen.getByRole('status', { name: 'Loading chart' })).toBeInTheDocument();
    expect(screen.getByRole('status', { name: 'Loading table' })).toBeInTheDocument();
  });
});
