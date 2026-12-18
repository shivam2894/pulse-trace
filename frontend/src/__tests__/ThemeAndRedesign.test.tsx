import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { App } from '../App';
import { apiClient } from '../api/client';

vi.mock('../api/client', async () => {
  const actual = await vi.importActual<typeof import('../api/client')>('../api/client');
  return {
    ...actual,
    apiClient: {
      me: vi.fn(),
      login: vi.fn(),
      logout: vi.fn(),
      listEnvironments: vi.fn(),
      createEnvironment: vi.fn(),
      listApplications: vi.fn(),
      getApplication: vi.fn(),
      registerApplication: vi.fn(),
      updateApplication: vi.fn(),
      archiveApplication: vi.fn(),
      associateEnvironment: vi.fn(),
      listApiKeys: vi.fn(),
      createApiKey: vi.fn(),
      revokeApiKey: vi.fn(),
      listAgents: vi.fn(),
      getAgentConfig: vi.fn(),
      updateAgentConfig: vi.fn(),
      fetchTelemetryServices: vi.fn(),
      fetchTelemetryServiceTimeSeries: vi.fn(),
      fetchTelemetryTraces: vi.fn(),
      fetchTelemetryTraceDetail: vi.fn(),
      fetchTelemetryErrors: vi.fn(),
      fetchTelemetryErrorDetail: vi.fn(),
    },
  };
});

describe('Design System, Theme Persistence & Navigation', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    localStorage.clear();
    window.history.pushState({}, '', '/applications');
    vi.mocked(apiClient.me).mockResolvedValue({ username: 'admin', authenticated: true });
    vi.mocked(apiClient.listEnvironments).mockResolvedValue([
      { id: 'e1', name: 'default', createdAt: '2026-12-16T00:00:00Z' },
    ]);
    vi.mocked(apiClient.listApplications).mockResolvedValue([]);
  });

  it('switches between dark and light themes and persists preference in localStorage', async () => {
    render(<App />);

    await waitFor(() => expect(screen.getByText('Registered Applications')).toBeInTheDocument());
    expect(document.documentElement.dataset.theme).toBe('dark');

    fireEvent.click(screen.getByLabelText('Light mode'));
    await waitFor(() => expect(document.documentElement.dataset.theme).toBe('light'));
    expect(localStorage.getItem('pulsetrace.theme')).toBe('light');

    fireEvent.click(screen.getByLabelText('Dark mode'));
    await waitFor(() => expect(document.documentElement.dataset.theme).toBe('dark'));
    expect(localStorage.getItem('pulsetrace.theme')).toBe('dark');
  });

  it('supports collapsing and expanding the desktop sidebar', async () => {
    render(<App />);

    await waitFor(() => expect(screen.getByLabelText('Collapse sidebar')).toBeInTheDocument());
    fireEvent.click(screen.getByLabelText('Collapse sidebar'));
    await waitFor(() => expect(screen.getByLabelText('Expand sidebar')).toBeInTheDocument());
  });
});
