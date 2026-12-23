import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { fireEvent, screen, waitFor } from '@testing-library/react';
import { renderWithProviders } from '../test/testUtils';
import { AppShell } from '../components/AppShell';
import { VirtualizedTable, type VirtualTableColumn } from '../components/VirtualizedTable';
import { apiClient } from '../api/client';

vi.mock('../api/client', async () => {
  const actual = await vi.importActual<typeof import('../api/client')>('../api/client');
  return {
    ...actual,
    apiClient: {
      ...actual.apiClient,
      listEnvironments: vi.fn(),
    },
  };
});

describe('UI-1B Foundation — Five-Domain Shell, Context Bar, Command Palette & VirtualizedTable', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'e1', name: 'production', createdAt: '2026-12-20T00:00:00Z' },
      { id: 'e2', name: 'staging', createdAt: '2026-12-20T00:00:00Z' },
    ]);
  });

  it('renders five-domain navigation and opens Command Palette with Ctrl+K / Escape', async () => {
    renderWithProviders(
      <AppShell username="admin" permissions={['AUDIT_READ', 'USER_MANAGE']} onLogout={vi.fn()}>
        <div>Workspace Content</div>
      </AppShell>,
      { initialEntries: ['/services'] },
    );

    expect(screen.getByText('OBSERVE')).toBeInTheDocument();
    expect(screen.getByText('INVESTIGATE')).toBeInTheDocument();
    expect(screen.getByText('RESOURCES')).toBeInTheDocument();
    expect(screen.getByText('RELIABILITY')).toBeInTheDocument();
    expect(screen.getByText('MANAGE')).toBeInTheDocument();

    expect(screen.getByRole('region', { name: 'Global telemetry context' })).toBeInTheDocument();

    // Open Command Palette via Ctrl+K
    fireEvent.keyDown(window, { key: 'k', ctrlKey: true });
    await waitFor(() => {
      expect(screen.getByLabelText('Command palette search')).toBeInTheDocument();
    });

    fireEvent.change(screen.getByLabelText('Command palette search'), { target: { value: 'Traces' } });
    expect(screen.getAllByText('Investigate').length).toBeGreaterThan(0);

    fireEvent.keyDown(window, { key: 'Escape' });
    await waitFor(() => {
      expect(screen.queryByLabelText('Command palette search')).not.toBeInTheDocument();
    });
  });

  it('virtualizes 10,000 rows in VirtualizedTable without rendering all DOM nodes', () => {
    interface Row {
      id: string;
      message: string;
    }
    const rows: Row[] = Array.from({ length: 10000 }, (_, i) => ({
      id: `row-${i}`,
      message: `Log event #${i}`,
    }));
    const cols: VirtualTableColumn<Row>[] = [
      { id: 'id', header: 'ID', size: 120, cell: (row) => row.id },
      { id: 'message', header: 'Message', size: 400, cell: (row) => row.message },
    ];

    const t0 = performance.now();
    const { container } = renderWithProviders(
      <VirtualizedTable<Row>
        data={rows}
        columns={cols}
        getRowId={(r) => r.id}
        height={400}
        rowHeight={40}
      />,
    );
    const elapsedMs = performance.now() - t0;

    const renderedBodyRows = container.querySelectorAll('tbody tr[data-index]');
    expect(renderedBodyRows.length).toBeGreaterThan(0);
    expect(renderedBodyRows.length).toBeLessThan(50);
    expect(elapsedMs).toBeLessThan(1000);
  });
});
