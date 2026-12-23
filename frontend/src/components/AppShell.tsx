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
import { GlobalContextBar } from './GlobalContextBar';
import { CommandPalette } from './CommandPalette';
import { GlobalContextProvider } from '../context/GlobalContext';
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

const ROUTE_META: Record<string, { domain: string; title: string }> = {
  '/overview': { domain: 'Observe', title: 'Overview' },
  '/services': { domain: 'Observe', title: 'Service Inventory' },
  '/topology': { domain: 'Observe', title: 'Service Map' },
  '/applications': { domain: 'Observe', title: 'Applications' },
  '/traces': { domain: 'Investigate', title: 'Traces' },
  '/errors': { domain: 'Investigate', title: 'Errors' },
  '/logs': { domain: 'Investigate', title: 'Logs' },
  '/profiling': { domain: 'Investigate', title: 'Profiling' },
  '/rca': { domain: 'Investigate', title: 'Root-Cause Analysis' },
  '/databases': { domain: 'Resources', title: 'Databases' },
  '/infrastructure': { domain: 'Resources', title: 'Infrastructure' },
  '/jvm': { domain: 'Resources', title: 'JVM & Runtime' },
  '/alerts': { domain: 'Reliability', title: 'Alerts' },
  '/slos': { domain: 'Reliability', title: 'SLOs & Releases' },
  '/fleet': { domain: 'Manage', title: 'Telemetry & Fleet' },
  '/dashboards': { domain: 'Manage', title: 'Dashboards' },
  '/rum': { domain: 'Manage', title: 'Browser RUM' },
  '/synthetics': { domain: 'Manage', title: 'Synthetics' },
  '/audit': { domain: 'Manage', title: 'Audit Log' },
  '/users': { domain: 'Manage', title: 'Users & RBAC' },
  '/identity': { domain: 'Manage', title: 'Enterprise Identity' },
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
  const [cmdkOpen, setCmdkOpen] = useState(false);

  const selectedKey = (() => {
    if (location.pathname === '/' || location.pathname.startsWith('/overview')) return '/overview';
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
      label: collapsed && !isMobile ? undefined : 'OBSERVE',
      children: [
        { key: '/overview', icon: <CompassOutlined />, label: 'Overview' },
        { key: '/services', icon: <AppstoreOutlined />, label: 'Service Inventory' },
        { key: '/topology', icon: <ApartmentOutlined />, label: 'Service Map' },
        { key: '/applications', icon: <SettingOutlined />, label: 'Applications' },
      ],
    },
    { type: 'divider' as const },
    {
      type: 'group' as const,
      label: collapsed && !isMobile ? undefined : 'INVESTIGATE',
      children: [
        { key: '/traces', icon: <NodeIndexOutlined />, label: 'Traces' },
        { key: '/errors', icon: <BugOutlined />, label: 'Errors' },
        { key: '/logs', icon: <FileTextOutlined />, label: 'Logs' },
        { key: '/profiling', icon: <DashboardOutlined />, label: 'Profiling' },
        { key: '/rca', icon: <RobotOutlined />, label: 'Root-Cause Analysis' },
      ],
    },
    { type: 'divider' as const },
    {
      type: 'group' as const,
      label: collapsed && !isMobile ? undefined : 'RESOURCES',
      children: [
        { key: '/databases', icon: <DatabaseOutlined />, label: 'Databases' },
        { key: '/infrastructure', icon: <CloudServerOutlined />, label: 'Infrastructure' },
        { key: '/jvm', icon: <DashboardOutlined />, label: 'JVM & Runtime' },
      ],
    },
    { type: 'divider' as const },
    {
      type: 'group' as const,
      label: collapsed && !isMobile ? undefined : 'RELIABILITY',
      children: [
        { key: '/alerts', icon: <AlertOutlined />, label: 'Alerts' },
        { key: '/slos', icon: <SafetyCertificateOutlined />, label: 'SLOs & Releases' },
      ],
    },
    { type: 'divider' as const },
    {
      type: 'group' as const,
      label: collapsed && !isMobile ? undefined : 'MANAGE',
      children: [
        { key: '/fleet', icon: <CloudServerOutlined />, label: 'Telemetry & Fleet' },
        { key: '/dashboards', icon: <BarChartOutlined />, label: 'Dashboards' },
        { key: '/rum', icon: <GlobalOutlined />, label: 'Browser RUM' },
        { key: '/synthetics', icon: <CompassOutlined />, label: 'Synthetics' },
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

  const routeInfo = location.pathname.startsWith('/applications/')
    ? { domain: 'Observe', title: 'Application Details' }
    : location.pathname.startsWith('/services/')
      ? { domain: 'Observe', title: 'Service Detail' }
      : (ROUTE_META[selectedKey] ?? { domain: 'PulseTrace', title: 'Console' });

  return (
    <GlobalContextProvider>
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
              transition: 'width var(--pt-dur-base) var(--pt-ease-out)',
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
              height: 56,
              lineHeight: 'normal',
              padding: isMobile ? '0 12px' : '0 24px',
              background: 'var(--pt-bg-header)',
              backdropFilter: 'blur(10px)',
              borderBottom: '1px solid var(--pt-border)',
              display: 'flex',
              justifyContent: 'space-between',
              alignItems: 'center',
              gap: 8,
              position: 'sticky',
              top: 0,
              zIndex: 20,
            }}
          >
            <div style={{ display: 'flex', alignItems: 'center', gap: isMobile ? 8 : 12, minWidth: 0, flex: '1 1 auto' }}>
              {isMobile && (
                <Button
                  type="text"
                  aria-label="Open navigation"
                  icon={<MenuOutlined />}
                  onClick={() => setMobileOpen(true)}
                  style={{ flexShrink: 0 }}
                />
              )}
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0, overflow: 'hidden' }}>
                {!isMobile && (
                  <>
                    <Typography.Text style={{ fontSize: 13, color: 'var(--pt-text-muted)', whiteSpace: 'nowrap' }}>
                      {routeInfo.domain}
                    </Typography.Text>
                    <Typography.Text style={{ fontSize: 13, color: 'var(--pt-text-muted)' }}>/</Typography.Text>
                  </>
                )}
                <Typography.Text
                  strong
                  style={{
                    fontSize: 14,
                    color: 'var(--pt-text-primary)',
                    whiteSpace: 'nowrap',
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                    display: 'block',
                  }}
                >
                  {routeInfo.title}
                </Typography.Text>
              </div>
            </div>

            <Space size={isMobile ? 8 : 14} align="center" style={{ flexShrink: 0 }}>
              <ThemeSwitcher />
              {!isMobile && (
                <Typography.Text style={{ fontSize: 13, color: 'var(--pt-text-secondary)' }}>
                  Signed in as {username}
                </Typography.Text>
              )}
              <Button size="small" icon={<LogoutOutlined />} onClick={onLogout} aria-label="Logout">
                {!isMobile && 'Logout'}
              </Button>
            </Space>
          </Header>

          <GlobalContextBar onOpenCommandPalette={() => setCmdkOpen(true)} compact={isMobile} />

          <Content className="pt-main-canvas" style={{ padding: isMobile ? '16px 14px' : '20px 24px', backgroundColor: 'var(--pt-bg-canvas)', minWidth: 0 }}>
            <div style={{ maxWidth: 1560, margin: 0, marginLeft: 'auto', marginRight: 'auto', minWidth: 0 }}>
              <PageTransition routeKey={location.pathname}>{children}</PageTransition>
            </div>
          </Content>
        </Layout>
      </Layout>

      <CommandPalette open={cmdkOpen} onOpenChange={setCmdkOpen} permissions={permissions} />
    </GlobalContextProvider>
  );
};
