import { useEffect, useState } from 'react';
import type { LogRecordItem } from '../api/client';

export type LogSeverityLevel = 'TRACE' | 'DEBUG' | 'INFO' | 'WARN' | 'ERROR' | 'FATAL';

const SENSITIVE_ATTR_PATTERN =
  /(password|passwd|secret|token|authorization|cookie|set-cookie|api[_-]?key|private[_-]?key|credential)/i;

export function normalizeSeverity(sev: string | null | undefined): LogSeverityLevel {
  const s = (sev || '').trim().toUpperCase();
  if (s === 'FATAL' || s === 'CRITICAL') return 'FATAL';
  if (s === 'ERROR' || s === 'ERR') return 'ERROR';
  if (s === 'WARN' || s === 'WARNING') return 'WARN';
  if (s === 'DEBUG') return 'DEBUG';
  if (s === 'TRACE') return 'TRACE';
  return 'INFO';
}

export function severityTagColor(sev: string | null | undefined): string {
  const norm = normalizeSeverity(sev);
  if (norm === 'FATAL' || norm === 'ERROR') return 'red';
  if (norm === 'WARN') return 'orange';
  if (norm === 'DEBUG' || norm === 'TRACE') return 'default';
  return 'blue';
}

export function formatLogTimestamp(ts: string | null | undefined): string {
  if (!ts) return '—';
  const d = new Date(ts);
  if (Number.isNaN(d.getTime())) return ts;
  const pad = (n: number, len = 2) => String(n).padStart(len, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`;
}

export function extractErrorFingerprint(log: Pick<LogRecordItem, 'logAttributes' | 'resourceAttributes'>): string | null {
  const la = log.logAttributes ?? {};
  const ra = log.resourceAttributes ?? {};
  const candidate =
    la['error.fingerprint'] ||
    la['pulsetrace.error.fingerprint'] ||
    ra['error.fingerprint'] ||
    ra['pulsetrace.error.fingerprint'];
  return candidate && candidate.trim() ? candidate.trim() : null;
}

export function sanitizeLogAttributes(attrs: Record<string, string> | undefined): Record<string, string> {
  if (!attrs) return {};
  const out: Record<string, string> = {};
  for (const [k, v] of Object.entries(attrs)) {
    out[k] = SENSITIVE_ATTR_PATTERN.test(k) ? '•••••••• (masked)' : v;
  }
  return out;
}

export function useDebouncedValue<T>(value: T, delayMs = 250): T {
  const [debounced, setDebounced] = useState<T>(value);

  useEffect(() => {
    if (delayMs <= 0) {
      setDebounced(value);
      return undefined;
    }
    const timer = window.setTimeout(() => setDebounced(value), delayMs);
    return () => window.clearTimeout(timer);
  }, [value, delayMs]);

  return debounced;
}
