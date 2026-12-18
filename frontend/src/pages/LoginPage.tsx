import React, { useEffect, useState } from 'react';
import { Form, Input, Button, Alert, Typography, Space, Divider } from 'antd';
import { LockOutlined, UserOutlined, LoginOutlined } from '@ant-design/icons';
import { apiClient, ApiErrorPayload, AuthProvidersResponse } from '../api/client';
import SpotlightCard from '../components/reactbits/SpotlightCard';
import ShinyText from '../components/reactbits/ShinyText';
import DotGrid from '../components/reactbits/DotGrid';
import { ThemeSwitcher } from '../components/ThemeSwitcher';
import { useTheme } from '../theme/ThemeProvider';

interface LoginPageProps {
  onSuccess: () => void;
}

export const LoginPage: React.FC<LoginPageProps> = ({ onSuccess }) => {
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(() => {
    const params = new URLSearchParams(window.location.search);
    return params.get('authError') ? 'Single Sign-On authentication failed or your account is not provisioned.' : null;
  });
  const [providers, setProviders] = useState<AuthProvidersResponse>({ localLoginEnabled: true, oidcProviders: [] });
  const { resolvedTheme } = useTheme();
  const isDark = resolvedTheme === 'dark';

  useEffect(() => {
    apiClient.getAuthProviders?.().then(setProviders).catch(() => {});
  }, []);

  const handleFinish = async (values: { username: string; password: string }) => {
    setLoading(true);
    setError(null);
    try {
      await apiClient.login(values.username, values.password);
      onSuccess();
    } catch (err) {
      const e = err as ApiErrorPayload;
      setError(e.message || 'Authentication failed');
    } finally {
      setLoading(false);
    }
  };

  return (
    <div
      style={{
        position: 'relative',
        minHeight: '100vh',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 20,
        background: 'var(--pt-bg-canvas)',
        overflow: 'hidden',
      }}
    >
      {/* Subtle ReactBits WebGL2 DotGrid backdrop */}
      <div
        aria-hidden="true"
        style={{
          position: 'absolute',
          inset: 0,
          opacity: isDark ? 0.35 : 0.2,
          pointerEvents: 'none',
        }}
      >
        <DotGrid
          dotSize={3}
          gap={26}
          baseColor={isDark ? '#334155' : '#cbd5e1'}
          activeColor="#6366f1"
          proximity={110}
          shockRadius={180}
          shockStrength={3}
        />
      </div>

      {/* Selective atmospheric radial light pool behind login card */}
      <div
        aria-hidden="true"
        style={{
          position: 'absolute',
          width: 640,
          height: 640,
          borderRadius: '50%',
          background: isDark
            ? 'radial-gradient(circle, rgba(99, 102, 241, 0.14) 0%, rgba(6, 182, 212, 0.05) 42%, transparent 70%)'
            : 'radial-gradient(circle, rgba(99, 102, 241, 0.1) 0%, rgba(6, 182, 212, 0.04) 42%, transparent 70%)',
          pointerEvents: 'none',
        }}
      />

      {/* Top-right theme selector */}
      <div style={{ position: 'absolute', top: 20, right: 24, zIndex: 10 }}>
        <ThemeSwitcher />
      </div>

      <div style={{ position: 'relative', zIndex: 5, width: '100%', maxWidth: 420 }}>
        <SpotlightCard
          className="pt-login-card"
          theme={resolvedTheme}
          spotlightColor="rgba(99, 102, 241, 0.24)"
          intensity={isDark ? 0.18 : 0.09}
          borderGlow={isDark ? 0.4 : 0.2}
          spotlightSize={280}
        >
          <Space direction="vertical" size={4} style={{ width: '100%', marginBottom: 20 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
              <svg width="30" height="30" viewBox="0 0 28 28" fill="none" aria-hidden="true">
                <rect width="28" height="28" rx="8" fill="url(#ptLoginGrad)" />
                <path
                  d="M5 14.5H9.2L11.8 8.5L15.4 19.5L18.2 12.5L20 14.5H23"
                  stroke="#ffffff"
                  strokeWidth="2.1"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
                <defs>
                  <linearGradient id="ptLoginGrad" x1="0" y1="0" x2="28" y2="28" gradientUnits="userSpaceOnUse">
                    <stop stopColor="#6366f1" />
                    <stop offset="1" stopColor="#06b6d4" />
                  </linearGradient>
                </defs>
              </svg>
              <Typography.Title level={3} style={{ margin: 0, letterSpacing: '-0.02em' }}>
                <ShinyText
                  text="PulseTrace APM"
                  color={isDark ? '#f1f5f9' : '#0f172a'}
                  shineColor="#818cf8"
                  speed={4}
                />
              </Typography.Title>
            </div>
            <Typography.Text style={{ color: 'var(--pt-text-secondary)', fontSize: 13 }}>
              Sign in with your administrator credentials
            </Typography.Text>
          </Space>

          {error && <Alert type="error" message={error} showIcon style={{ marginBottom: 16 }} />}

          {(providers.oidcProviders.length > 0 || (providers.samlProviders?.length ?? 0) > 0) && (
            <Space direction="vertical" size={8} style={{ width: '100%', marginBottom: 12 }}>
              {providers.oidcProviders.map((p) => (
                <Button
                  key={`oidc-${p.id}`}
                  icon={<LoginOutlined />}
                  block
                  size="large"
                  onClick={() => {
                    window.location.assign(p.loginUrl);
                  }}
                >
                  Continue with {p.name}
                </Button>
              ))}
              {(providers.samlProviders ?? []).map((p) => (
                <Button
                  key={`saml-${p.id}`}
                  icon={<LoginOutlined />}
                  block
                  size="large"
                  onClick={() => {
                    window.location.assign(p.loginUrl);
                  }}
                >
                  Continue with {p.name} (SAML)
                </Button>
              ))}
              {providers.localLoginEnabled && <Divider plain style={{ margin: '8px 0' }}>or</Divider>}
            </Space>
          )}

          {providers.localLoginEnabled && (
            <Form layout="vertical" onFinish={handleFinish} size="large">
            <Form.Item
              name="username"
              label="Username"
              rules={[{ required: true, message: 'Username is required' }]}
            >
              <Input prefix={<UserOutlined />} placeholder="admin" autoComplete="username" />
            </Form.Item>
            <Form.Item
              name="password"
              label="Password"
              rules={[{ required: true, message: 'Password is required' }]}
            >
              <Input.Password
                prefix={<LockOutlined />}
                placeholder="Enter password"
                autoComplete="current-password"
              />
            </Form.Item>
              <Button type="primary" htmlType="submit" loading={loading} block style={{ marginTop: 6 }}>
                Sign In
              </Button>
            </Form>
          )}
        </SpotlightCard>
      </div>
    </div>
  );
};
