import React, { useState } from 'react';
import { Layout, Menu, Button, Typography, Space, Drawer, Grid, Tooltip } from 'antd';
import {
  AppstoreOutlined,
  ApartmentOutlined,
  BarChartOutlined,
  NodeIndexOutlined,
  BugOutlined,
  CloudServerOutlined,
  AlertOutlined,
  FileTextOutlined,
  GlobalOutlined,
  RobotOutlined,
  DashboardOutlined,
  DatabaseOutlined,
  CompassOutlined,
  SettingOutlined,
  SafetyCertificateOutlined,
  TeamOutlined,
  LogoutOutlined,
  MenuFoldOutlined,
  MenuUnfoldOutlined,
  MenuOutlined,
} from '@ant-design/icons';
import { useLocation, useNavigate } from 'react-router-dom';
import { ThemeSwitcher } from './ThemeSwitcher';
import { PageTransition } from './PageTransition';
import { useTheme } from '../theme/ThemeProvider';

const { Header, Sider, Content } = Layout;

interface AppShellProps {
  username: string;
  permissions?: string[];
  onLogout: () => void;
  children: React.ReactNode;
}

const PulseLogoMark: React.FC = () => (
  <svg width="26" height="26" viewBox="0 0 28 28" fill="none" aria-hidden="true">
    <rect width="28" height="28" rx="8" fill="url(#ptLogoGrad)" />
    <path
      d="M5 14.5H9.2L11.8 8.5L15.4 19.5L18.2 12.5L20 14.5H23"
      stroke="#ffffff"
      strokeWidth="2.1"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <defs>
      <linearGradient id="ptLogoGrad" x1="0" y1="0" x2="28" y2="28" gradientUnits="userSpaceOnUse">
        <stop stopColor="#6366f1" />
        <stop offset="1" stopColor="#06b6d4" />
      </linearGradient>
    </defs>
  </svg>
);

const ROUTE_TITLES: Record<string, string> = {
  '/services': 'Service Inventory',
  '/topology': 'Service Topology',
  '/traces': 'Trace Investigation',
  '/errors': 'Error Investigation',
  '/jvm': 'JVM & Pool Diagnostics',
  '/databases': 'Database Monitoring',
  '/synthetics': 'Synthetic Monitoring',
  '/dashboards': 'Custom Dashboards',
  '/alerts': 'Alerting & Baselines',
  '/slos': 'SLOs & Releases',
  '/rca': 'Causal Root-Cause Analysis',
  '/profiling': 'Continuous Profiling',
  '/infrastructure': 'Infrastructure & Containers',
  '/logs': 'Log Explorer',
  '/rum': 'Browser RUM & Web Vitals',
  '/applications': 'Applications & Fleet',
  '/fleet': 'Agent Fleet (OpAMP & Java)',
  '/audit': 'Audit Log',
  '/users': 'Users & RBAC',
  '/identity': 'Enterprise Identity (SAML & SCIM)',
};

export const AppShell: React.FC<AppShellProps> = ({ username, permissions, onLogout, children }) => {
  const location = useLocation();
  const navigate = useNavigate();
  const { resolvedTheme } = useTheme();
  const screens = Grid.useBreakpoint();
  const isMobile =
    screens.lg === false && (screens.xs === true || screens.sm === true || screens.md === true);

  const [collapsed, setCollapsed] = useState(false);
  const [mobileOpen, setMobileOpen] = useState(false);

  const selectedKey = (() => {
    if (location.pathname.startsWith('/services')) return '/services';
    if (location.pathname.startsWith('/topology')) return '/topology';
    if (location.pathname.startsWith('/traces')) return '/traces';
    if (location.pathname.startsWith('/errors')) return '/errors';
    if (location.pathname.startsWith('/jvm')) return '/jvm';
    if (location.pathname.startsWith('/databases')) return '/databases';
    if (location.pathname.startsWith('/synthetics')) return '/synthetics';
    if (location.pathname.startsWith('/dashboards')) return '/dashboards';
    if (location.pathname.startsWith('/alerts')) return '/alerts';
    if (location.pathname.startsWith('/slos')) return '/slos';
    if (location.pathname.startsWith('/rca')) return '/rca';
    if (location.pathname.startsWith('/profiling')) return '/profiling';
    if (location.pathname.startsWith('/infrastructure')) return '/infrastructure';
    if (location.pathname.startsWith('/logs')) return '/logs';
    if (location.pathname.startsWith('/rum')) return '/rum';
    if (location.pathname.startsWith('/fleet')) return '/fleet';
    if (location.pathname.startsWith('/audit')) return '/audit';
    if (location.pathname.startsWith('/users')) return '/users';
    if (location.pathname.startsWith('/identity')) return '/identity';
    return '/applications';
  })();

  const menuItems = [
    {
      type: 'group' as const,
      label: collapsed && !isMobile ? undefined : 'OBSERVABILITY',
      children: [
        { key: '/services', icon: <AppstoreOutlined />, label: 'Service Inventory' },
        { key: '/topology', icon: <ApartmentOutlined />, label: 'Service Topology' },
        { key: '/traces', icon: <NodeIndexOutlined />, label: 'Trace Investigation' },
        { key: '/errors', icon: <BugOutlined />, label: 'Error Investigation' },
        { key: '/infrastructure', icon: <CloudServerOutlined />, label: 'Infrastructure' },
        { key: '/logs', icon: <FileTextOutlined />, label: 'Log Explorer' },
        { key: '/rum', icon: <GlobalOutlined />, label: 'Browser RUM' },
        { key: '/jvm', icon: <DashboardOutlined />, label: 'JVM & Pool Diagnostics' },
        { key: '/databases', icon: <DatabaseOutlined />, label: 'Databases' },
        { key: '/synthetics', icon: <CompassOutlined />, label: 'Synthetics' },
        { key: '/dashboards', icon: <BarChartOutlined />, label: 'Dashboards' },
        { key: '/alerts', icon: <AlertOutlined />, label: 'Alerting' },
        { key: '/slos', icon: <SafetyCertificateOutlined />, label: 'SLOs & Releases' },
        { key: '/rca', icon: <RobotOutlined />, label: 'Root-Cause Analysis' },
        { key: '/profiling', icon: <DashboardOutlined />, label: 'Continuous Profiling' },
      ],
    },
    { type: 'divider' as const },
    {
      type: 'group' as const,
      label: collapsed && !isMobile ? undefined : 'CONTROL PLANE',
      children: [
        { key: '/applications', icon: <SettingOutlined />, label: 'Applications' },
        { key: '/fleet', icon: <CloudServerOutlined />, label: 'Agent Fleet' },
        ...(!permissions || permissions.includes('AUDIT_READ')
          ? [{ key: '/audit', icon: <SafetyCertificateOutlined />, label: 'Audit Log' }]
          : []),
        ...(!permissions || permissions.includes('USER_MANAGE')
          ? [
              { key: '/users', icon: <TeamOutlined />, label: 'Users & RBAC' },
              { key: '/identity', icon: <SafetyCertificateOutlined />, label: 'Enterprise Identity' },
            ]
          : []),
      ],
    },
  ];

  const handleNavigate = (key: string) => {
    navigate(key);
    setMobileOpen(false);
  };

  const siderContent = (
    <div style={{ display: 'flex', flexDirection: 'column', height: '100%' }}>
      <div
        style={{
          height: 60,
          padding: collapsed && !isMobile ? '0 18px' : '0 18px',
          display: 'flex',
          alignItems: 'center',
          justifyContent: collapsed && !isMobile ? 'center' : 'space-between',
          borderBottom: '1px solid var(--pt-border)',
        }}
      >
        <Space size={10} align="center">
          <PulseLogoMark />
          {(!collapsed || isMobile) && (
            <div>
              <Typography.Text
                strong
                style={{
                  fontSize: 15,
                  letterSpacing: '-0.02em',
                  color: 'var(--pt-text-primary)',
                  display: 'block',
                  lineHeight: 1.1,
                }}
              >
                PulseTrace
              </Typography.Text>
              <Typography.Text
                style={{
                  fontSize: 10,
                  fontWeight: 600,
                  letterSpacing: '0.08em',
                  color: 'var(--pt-accent)',
                  textTransform: 'uppercase',
                }}
              >
                Enterprise APM
              </Typography.Text>
            </div>
          )}
        </Space>
      </div>

      <div style={{ flex: 1, overflowY: 'auto', padding: '10px 6px' }}>
        <Menu
          theme={resolvedTheme}
          mode="inline"
          selectedKeys={[selectedKey]}
          items={menuItems}
          onClick={({ key }) => handleNavigate(key)}
          style={{ borderInlineEnd: 'none', background: 'transparent' }}
        />
      </div>

      {!isMobile && (
        <div
          style={{
            padding: '10px 12px',
            borderTop: '1px solid var(--pt-border)',
            display: 'flex',
            justifyContent: collapsed ? 'center' : 'flex-end',
          }}
        >
          <Tooltip title={collapsed ? 'Expand sidebar' : 'Collapse sidebar'} placement="right">
            <Button
              type="text"
              size="small"
              aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
              icon={collapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
              onClick={() => setCollapsed((c) => !c)}
            />
          </Tooltip>
        </div>
      )}
    </div>
  );

  return (
    <Layout style={{ minHeight: '100vh', background: 'var(--pt-bg-canvas)' }}>
      {!isMobile && (
        <Sider
          width={244}
          collapsedWidth={68}
          collapsed={collapsed}
          theme={resolvedTheme}
          style={{
            background: 'var(--pt-bg-sider)',
            borderRight: '1px solid var(--pt-border)',
            position: 'sticky',
            top: 0,
            height: '100vh',
          }}
        >
          {siderContent}
        </Sider>
      )}

      <Drawer
        placement="left"
        width={256}
        open={mobileOpen}
        onClose={() => setMobileOpen(false)}
        styles={{ body: { padding: 0, background: 'var(--pt-bg-sider)' }, header: { display: 'none' } }}
      >
        {siderContent}
      </Drawer>

      <Layout style={{ background: 'var(--pt-bg-canvas)', minWidth: 0 }}>
        <Header
          style={{
            height: 60,
            lineHeight: '60px',
            padding: isMobile ? '0 14px' : '0 24px',
            background: 'var(--pt-bg-header)',
            backdropFilter: 'blur(10px)',
            borderBottom: '1px solid var(--pt-border)',
            display: 'flex',
            justifyContent: 'space-between',
            alignItems: 'center',
            position: 'sticky',
            top: 0,
            zIndex: 20,
          }}
        >
          <Space size={12} align="center">
            {isMobile && (
              <Button
                type="text"
                aria-label="Open navigation"
                icon={<MenuOutlined />}
                onClick={() => setMobileOpen(true)}
              />
            )}
            <Space size={8} align="center">
              <Typography.Text style={{ fontSize: 13, color: 'var(--pt-text-muted)' }}>
                PulseTrace
              </Typography.Text>
              <Typography.Text style={{ fontSize: 13, color: 'var(--pt-text-muted)' }}>/</Typography.Text>
              <Typography.Text strong style={{ fontSize: 14, color: 'var(--pt-text-primary)' }}>
                {location.pathname.startsWith('/applications/')
                  ? 'Application Details'
                  : (ROUTE_TITLES[selectedKey] ?? 'Console')}
              </Typography.Text>
            </Space>
          </Space>

          <Space size={14} align="center">
            <ThemeSwitcher />
            {!isMobile && (
              <Typography.Text style={{ fontSize: 13, color: 'var(--pt-text-secondary)' }}>
                Signed in as {username}
              </Typography.Text>
            )}
            <Button size="small" icon={<LogoutOutlined />} onClick={onLogout}>
              Logout
            </Button>
          </Space>
        </Header>

        <Content style={{ padding: isMobile ? '16px 14px' : '20px 24px', background: 'var(--pt-bg-canvas)', minWidth: 0 }}>
          <div style={{ maxWidth: 1560, margin: '0 auto', minWidth: 0 }}>
            <PageTransition routeKey={location.pathname}>{children}</PageTransition>
          </div>
        </Content>
      </Layout>
    </Layout>
  );
};
