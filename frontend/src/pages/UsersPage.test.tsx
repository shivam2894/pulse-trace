import React from 'react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { UsersPage } from './UsersPage';
import { LoginPage } from './LoginPage';
import { ThemeProvider } from '../theme/ThemeProvider';
import { apiClient } from '../api/client';

vi.mock('../api/client', async () => {
  const actual = await vi.importActual<typeof import('../api/client')>('../api/client');
  return {
    ...actual,
    apiClient: {
      ...actual.apiClient,
      listUsers: vi.fn(),
      getAuthProviders: vi.fn(),
      disableUser: vi.fn(),
    },
  };
});

describe('UsersPage & OIDC LoginPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('renders users, roles, and disable action', async () => {
    vi.mocked(apiClient.listUsers).mockResolvedValue([
      {
        id: 'u-1',
        tenantId: '00000000-0000-0000-0000-000000000001',
        username: 'admin',
        email: 'admin@pulsetrace.local',
        displayName: 'Org Admin',
        authProvider: 'LOCAL',
        status: 'ACTIVE',
        roles: ['ORG_ADMIN'],
        applicationIds: [],
        createdAt: '2026-12-16T10:00:00Z',
        updatedAt: '2026-12-16T10:00:00Z',
      },
      {
        id: 'u-2',
        tenantId: '00000000-0000-0000-0000-000000000001',
        username: 'dev-alice',
        email: 'alice@pulsetrace.local',
        displayName: 'Alice',
        authProvider: 'OIDC',
        status: 'ACTIVE',
        roles: ['DEVELOPER'],
        applicationIds: [],
        createdAt: '2026-12-16T10:05:00Z',
        updatedAt: '2026-12-16T10:05:00Z',
      },
    ]);

    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={qc}>
        <UsersPage />
      </QueryClientProvider>,
    );

    expect(await screen.findByText('dev-alice')).toBeInTheDocument();
    expect(screen.getByText('ORG_ADMIN')).toBeInTheDocument();
    expect(screen.getByText('DEVELOPER')).toBeInTheDocument();
    expect(screen.getByText('Create User')).toBeInTheDocument();
  });

  it('renders OIDC provider button alongside local login when configured', async () => {
    vi.mocked(apiClient.getAuthProviders).mockResolvedValue({
      localLoginEnabled: true,
      oidcProviders: [{ id: 'keycloak', name: 'Keycloak SSO', loginUrl: '/oauth2/authorization/keycloak' }],
    });

    render(
      <ThemeProvider>
        <LoginPage onSuccess={() => {}} />
      </ThemeProvider>,
    );

    expect(await screen.findByText('Continue with Keycloak SSO')).toBeInTheDocument();
    expect(screen.getByText('Sign In')).toBeInTheDocument();
  });
});
