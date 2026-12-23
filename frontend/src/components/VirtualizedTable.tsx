import React, { useRef } from 'react';
import { useVirtualizer } from '@tanstack/react-virtual';
import { Alert, Empty, Spin } from 'antd';

export interface VirtualTableColumn<TData> {
  id: string;
  header: React.ReactNode;
  size?: number;
  cell: (row: TData, index: number) => React.ReactNode;
}

export interface VirtualizedTableProps<TData> {
  data: TData[];
  columns: VirtualTableColumn<TData>[];
  getRowId: (row: TData, index: number) => string;
  height?: number;
  rowHeight?: number;
  loading?: boolean;
  error?: string | null;
  emptyText?: string;
  onRowClick?: (row: TData) => void;
  ariaLabel?: string;
}

export function VirtualizedTable<TData>({
  data,
  columns,
  getRowId,
  height = 480,
  rowHeight = 42,
  loading = false,
  error = null,
  emptyText = 'No records match the current filters.',
  onRowClick,
  ariaLabel = 'Virtualized telemetry table',
}: VirtualizedTableProps<TData>) {
  const scrollContainerRef = useRef<HTMLDivElement | null>(null);

  const rowVirtualizer = useVirtualizer({
    count: data.length,
    getScrollElement: () => scrollContainerRef.current,
    estimateSize: () => rowHeight,
    overscan: 8,
    initialRect: { width: 1200, height },
    observeElementRect: (instance, cb) => {
      const el = instance.scrollElement;
      const rect = el?.getBoundingClientRect();
      cb({
        width: rect && rect.width > 0 ? rect.width : 1200,
        height: rect && rect.height > 0 ? rect.height : height,
      });
      if (!el || typeof ResizeObserver === 'undefined') return;
      const ro = new ResizeObserver(() => {
        const next = el.getBoundingClientRect();
        cb({
          width: next.width > 0 ? next.width : 1200,
          height: next.height > 0 ? next.height : height,
        });
      });
      ro.observe(el);
      return () => ro.disconnect();
    },
  });

  if (error) {
    return <Alert type="error" showIcon message="Failed to load table data" description={error} />;
  }

  if (loading && data.length === 0) {
    return (
      <div
        style={{
          height: 220,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          background: 'var(--pt-bg-surface)',
          border: '1px solid var(--pt-border)',
          borderRadius: 'var(--pt-radius-md)',
        }}
      >
        <Spin />
      </div>
    );
  }

  if (!loading && data.length === 0) {
    return (
      <div
        style={{
          padding: 32,
          background: 'var(--pt-bg-surface)',
          border: '1px solid var(--pt-border)',
          borderRadius: 'var(--pt-radius-md)',
        }}
      >
        <Empty description={emptyText} />
      </div>
    );
  }

  const virtualItems = rowVirtualizer.getVirtualItems();
  const totalSize = rowVirtualizer.getTotalSize();
  const paddingTop = virtualItems.length > 0 ? virtualItems[0].start : 0;
  const paddingBottom =
    virtualItems.length > 0 ? totalSize - virtualItems[virtualItems.length - 1].end : 0;

  return (
    <div
      ref={scrollContainerRef}
      role="region"
      aria-label={ariaLabel}
      style={{
        height,
        overflow: 'auto',
        background: 'var(--pt-bg-surface)',
        border: '1px solid var(--pt-border)',
        borderRadius: 'var(--pt-radius-md)',
        position: 'relative',
      }}
    >
      <table
        className="pt-vtable"
        style={{
          width: '100%',
          borderCollapse: 'separate',
          borderSpacing: 0,
          tableLayout: 'fixed',
          fontVariantNumeric: 'tabular-nums',
        }}
      >
        <thead
          style={{
            position: 'sticky',
            top: 0,
            zIndex: 2,
            background: 'var(--pt-bg-subtle)',
          }}
        >
          <tr>
            {columns.map((col) => (
              <th
                key={col.id}
                style={{
                  width: col.size,
                  textAlign: 'left',
                  padding: '10px 12px',
                  fontSize: 11,
                  fontWeight: 600,
                  textTransform: 'uppercase',
                  letterSpacing: '0.04em',
                  color: 'var(--pt-text-secondary)',
                  borderBottom: '1px solid var(--pt-border)',
                  whiteSpace: 'nowrap',
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                }}
              >
                {col.header}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {paddingTop > 0 && (
            <tr aria-hidden="true">
              <td colSpan={columns.length} style={{ height: paddingTop, padding: 0, border: 'none' }} />
            </tr>
          )}
          {virtualItems.map((vRow) => {
            const row = data[vRow.index];
            if (!row) return null;
            return (
              <tr
                key={getRowId(row, vRow.index)}
                data-index={vRow.index}
                tabIndex={onRowClick ? 0 : undefined}
                onClick={onRowClick ? () => onRowClick(row) : undefined}
                onKeyDown={
                  onRowClick
                    ? (e) => {
                        if (e.key === 'Enter' || e.key === ' ') {
                          e.preventDefault();
                          onRowClick(row);
                        }
                      }
                    : undefined
                }
                className={onRowClick ? 'pt-vtable-row-clickable' : 'pt-vtable-row'}
                style={{
                  height: rowHeight,
                  cursor: onRowClick ? 'pointer' : 'default',
                }}
              >
                {columns.map((col) => (
                  <td
                    key={col.id}
                    style={{
                      padding: '8px 12px',
                      fontSize: 13,
                      color: 'var(--pt-text-primary)',
                      borderBottom: '1px solid var(--pt-border)',
                      whiteSpace: 'nowrap',
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                    }}
                  >
                    {col.cell(row, vRow.index)}
                  </td>
                ))}
              </tr>
            );
          })}
          {paddingBottom > 0 && (
            <tr aria-hidden="true">
              <td colSpan={columns.length} style={{ height: paddingBottom, padding: 0, border: 'none' }} />
            </tr>
          )}
        </tbody>
      </table>
    </div>
  );
}
