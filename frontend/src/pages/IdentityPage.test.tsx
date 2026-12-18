import React from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { IdentityPage } from './IdentityPage';
import { apiClient } from '../api/client';

vi.mock('../api/client', () => ({
  apiClient: {
    listSamlProviders: vi.fn(),
    createSamlProvider: vi.fn(),
    updateSamlProvider: vi.fn(),
    rotateSamlCertificate: vi.fn(),
    deleteSamlProvider: vi.fn(),
    listScimTokens: vi.fn(),
    createScimToken: vi.fn(),
    rotateScimToken: vi.fn(),
    revokeScimToken: vi.fn(),
  },
}));

const renderPage = () => {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <IdentityPage />
    </QueryClientProvider>,
  );
};

describe('IdentityPage (SAML 2.0 & SCIM 2.0)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    (apiClient.listSamlProviders as ReturnType<typeof vi.fn>).mockResolvedValue([
      {
        id: 'idp-1',
        registrationId: 'saml-corp',
        displayName: 'Corporate Keycloak SAML',
        idpEntityId: 'https://kc.example.com/realms/corp',
        idpSsoUrl: 'https://kc.example.com/realms/corp/protocol/saml',
        certNotAfter: '2027-12-31T00:00:00Z',
        hasSecondaryCert: false,
        spAcsUrl: '/login/saml2/sso/saml-corp',
        spMetadataUrl: '/saml2/service-provider-metadata/saml-corp',
        loginUrl: '/saml2/authenticate/saml-corp',
        attributeMappings: {},
        roleMappings: { 'apm-admins': 'ORG_ADMIN' },
        defaultRole: 'VIEWER',
        jitProvisioning: true,
        allowIdpInitiated: false,
        enabled: true,
        createdAt: '2026-12-18T00:00:00Z',
        updatedAt: '2026-12-18T00:00:00Z',
      },
    ]);
    (apiClient.listScimTokens as ReturnType<typeof vi.fn>).mockResolvedValue([
      {
        id: 'tok-1',
        name: 'okta-prod-scim',
        tokenPrefix: 'pt_scim_123456',
        status: 'ACTIVE',
        createdBy: 'admin',
        createdAt: '2026-12-18T00:00:00Z',
      },
    ]);
  });

  it('renders SAML Identity Providers and switches to SCIM tokens tab', async () => {
    renderPage();
    expect(await screen.findByText('Corporate Keycloak SAML')).toBeInTheDocument();
    expect(screen.getByText('JIT: Enabled')).toBeInTheDocument();

    fireEvent.click(screen.getByText('SCIM 2.0 Provisioning'));
    await waitFor(() => {
      expect(screen.getByText('okta-prod-scim')).toBeInTheDocument();
    });
    expect(screen.getByText(/pt_scim_123456/)).toBeInTheDocument();
  });
});
