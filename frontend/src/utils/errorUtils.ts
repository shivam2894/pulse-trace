import type { ErrorGroupSummaryItem } from '../api/client';

export type ErrorSortKey = 'occurrences' | 'lastSeen' | 'affectedTraces' | 'exceptionType';

export function getEffectiveOccurrences(group: Pick<ErrorGroupSummaryItem, 'occurrenceCount' | 'rollupErrorCount'>): number {
  return group.rollupErrorCount ?? group.occurrenceCount;
}

export function sortErrorGroups(groups: ErrorGroupSummaryItem[], sortBy: ErrorSortKey): ErrorGroupSummaryItem[] {
  const copy = [...groups];
  copy.sort((a, b) => {
    if (sortBy === 'lastSeen') {
      return Date.parse(b.lastSeen) - Date.parse(a.lastSeen);
    }
    if (sortBy === 'affectedTraces') {
      return b.affectedTracesCount - a.affectedTracesCount;
    }
    if (sortBy === 'exceptionType') {
      return a.exceptionType.localeCompare(b.exceptionType);
    }
    return getEffectiveOccurrences(b) - getEffectiveOccurrences(a);
  });
  return copy;
}

export function formatErrorTimestamp(ts: string | null | undefined): string {
  if (!ts) return '—';
  const parsed = Date.parse(ts);
  if (Number.isNaN(parsed)) return ts;
  return new Date(parsed).toLocaleString();
}
