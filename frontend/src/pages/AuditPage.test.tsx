import React from 'react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AuditPage } from './AuditPage';
import { apiClient } from '../api/client';

vi.mock('../api/client', async () => {
  const actual = await vi.importActual<typeof import('../api/client')>('../api/client');
  return {
    ...actual,
    apiClient: {
      ...actual.apiClient,
      listAuditEvents: vi.fn(),
    },
  };
});

function renderPage() {
  const qc = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={qc}>
      <AuditPage />
    </QueryClientProvider>,
  );
}

describe('AuditPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders audit events, filters, and expands safe details', async () => {
    vi.mocked(apiClient.listAuditEvents).mockResolvedValue({
      items: [
        {
          id: 'evt-1',
          tenantId: '00000000-0000-0000-0000-000000000001',
          action: 'DBM_TARGET_CREATED',
          resourceType: 'DBM_TARGET',
          resourceId: 'target-123',
          actor: 'admin',
          outcome: 'SUCCESS',
          correlationId: 'corr-42',
          details: { engine: 'POSTGRESQL', displayName: 'prod-pg' },
          createdAt: '2026-12-16T12:00:00Z',
        },
        {
          id: 'evt-2',
          tenantId: '00000000-0000-0000-0000-000000000001',
          action: 'AUTH_LOGIN_FAILURE',
          resourceType: 'SESSION',
          resourceId: null,
          actor: 'unknown',
          outcome: 'FAILURE',
          correlationId: null,
          details: { reason: 'BAD_CREDENTIALS' },
          createdAt: '2026-12-16T11:55:00Z',
        },
      ],
      page: 0,
      size: 25,
      totalElements: 2,
      totalPages: 1,
    });

    renderPage();

    expect(await screen.findByText('DBM_TARGET_CREATED')).toBeInTheDocument();
    expect(screen.getByText('AUTH_LOGIN_FAILURE')).toBeInTheDocument();
    expect(screen.queryByText('prod-pg', { exact: false })).not.toBeInTheDocument();

    fireEvent.click(screen.getByText('DBM_TARGET_CREATED'));
    expect(await screen.findByText(/prod-pg/)).toBeInTheDocument();
    expect(screen.getByText(/corr-42/)).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText('Search audit events'), {
      target: { value: 'AUTH_LOGIN' },
    });
    await waitFor(() => {
      expect(apiClient.listAuditEvents).toHaveBeenCalledWith(
        expect.objectContaining({ q: 'AUTH_LOGIN', page: 0 }),
      );
    });
  });

  it('renders empty state when no events exist', async () => {
    vi.mocked(apiClient.listAuditEvents).mockResolvedValue({
      items: [],
      page: 0,
      size: 25,
      totalElements: 0,
      totalPages: 0,
    });

    renderPage();
    expect(await screen.findByText('No audit events match the selected filters')).toBeInTheDocument();
  });

  it('renders error alert when API fails', async () => {
    vi.mocked(apiClient.listAuditEvents).mockRejectedValue(new Error('Audit API unavailable'));

    renderPage();
    expect(await screen.findByText('Failed to load audit events')).toBeInTheDocument();
    expect(screen.getByText('Audit API unavailable')).toBeInTheDocument();
  });
});
