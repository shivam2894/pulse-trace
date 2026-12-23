import type { SpanItem } from '../api/client';
import { CHART_PALETTE } from '../theme/ThemeProvider';

export interface PositionedSpan {
  span: SpanItem;
  depth: number;
  hasChildren: boolean;
  isOrphan: boolean;
}

const SENSITIVE_KEY_PATTERN =
  /(password|passwd|secret|token|authorization|cookie|set-cookie|api[_-]?key|private[_-]?key|credential)/i;

export function formatDurationMs(ms: number | null | undefined): string {
  if (ms === null || ms === undefined || Number.isNaN(ms)) return '—';
  if (ms > 0 && ms < 1) {
    return `${(ms * 1000).toFixed(0)} µs`;
  }
  if (ms >= 1000) {
    return `${(ms / 1000).toFixed(2)} s`;
  }
  return `${ms.toFixed(2)} ms`;
}

export function isErrorSpan(span: Pick<SpanItem, 'statusCode'>): boolean {
  return (span.statusCode || '').toLowerCase().includes('error');
}

export function serviceColor(serviceName: string, isError: boolean): string {
  if (isError) return 'var(--pt-danger)';
  let hash = 0;
  for (let i = 0; i < serviceName.length; i += 1) {
    hash = (hash * 31 + serviceName.charCodeAt(i)) | 0;
  }
  return CHART_PALETTE[Math.abs(hash) % CHART_PALETTE.length];
}

export function computeRelativeTimeline(
  offsetMs: number,
  durationMs: number,
  totalDurationMs: number,
): { leftPct: number; widthPct: number } {
  const safeTotal = Math.max(totalDurationMs, 0.01);
  const leftPct = Math.min(100, Math.max(0, (Math.max(0, offsetMs) / safeTotal) * 100));
  const rawWidth = (Math.max(0, durationMs) / safeTotal) * 100;
  const widthPct = Math.min(100 - leftPct, Math.max(0.8, rawWidth));
  return { leftPct, widthPct };
}

export function buildSpanHierarchy(spans: SpanItem[]): PositionedSpan[] {
  const byId = new Map<string, SpanItem>();
  for (const s of spans) {
    byId.set(s.spanId, s);
  }

  const children = new Map<string, SpanItem[]>();
  const roots: SpanItem[] = [];

  for (const s of spans) {
    if (!s.parentSpanId || !byId.has(s.parentSpanId)) {
      roots.push(s);
    } else {
      const list = children.get(s.parentSpanId) ?? [];
      list.push(s);
      children.set(s.parentSpanId, list);
    }
  }

  const byOffset = (a: SpanItem, b: SpanItem) => a.offsetMs - b.offsetMs;
  roots.sort(byOffset);
  children.forEach((list) => list.sort(byOffset));

  const ordered: PositionedSpan[] = [];
  const visited = new Set<string>();

  const visit = (node: SpanItem, depth: number, isOrphan: boolean) => {
    if (visited.has(node.spanId)) return;
    visited.add(node.spanId);
    const kids = children.get(node.spanId) ?? [];
    ordered.push({
      span: node,
      depth,
      hasChildren: kids.length > 0,
      isOrphan,
    });
    for (const k of kids) {
      visit(k, depth + 1, false);
    }
  };

  for (const r of roots) {
    const orphan = Boolean(r.parentSpanId && !byId.has(r.parentSpanId));
    visit(r, 0, orphan);
  }

  return ordered;
}

export function isSensitiveAttributeKey(key: string): boolean {
  return SENSITIVE_KEY_PATTERN.test(key);
}

export function sanitizeAttributeValue(key: string, value: string): string {
  if (isSensitiveAttributeKey(key)) {
    return '•••••••• (masked)';
  }
  return value;
}

export function filterAttributeKeys(
  attrs: Record<string, string> | undefined,
  prefixes: string[],
): Array<[string, string]> {
  if (!attrs) return [];
  return Object.entries(attrs)
    .filter(([k]) => prefixes.some((p) => k.startsWith(p)))
    .sort(([a], [b]) => a.localeCompare(b));
}
