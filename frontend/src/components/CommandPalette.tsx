import React, { useEffect } from 'react';
import { Command } from 'cmdk';
import { useNavigate } from 'react-router-dom';
import { useTheme } from '../theme/ThemeProvider';
import { TIME_RANGE_PRESETS, useGlobalContext } from '../context/GlobalContext';

export interface CommandPaletteProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  permissions?: string[];
}

interface RouteCommandItem {
  path: string;
  label: string;
  group: 'Observe' | 'Investigate' | 'Resources' | 'Reliability' | 'Manage';
  keywords: string;
  requiredPermission?: string;
}

const ROUTE_COMMANDS: RouteCommandItem[] = [
  { path: '/overview', label: 'Overview', group: 'Observe', keywords: 'overview home summary golden signals health' },
  { path: '/services', label: 'Service Inventory', group: 'Observe', keywords: 'services red latency throughput' },
  { path: '/topology', label: 'Service Map & Topology', group: 'Observe', keywords: 'map dependencies graph' },
  { path: '/applications', label: 'Applications & Onboarding', group: 'Observe', keywords: 'apps keys onboarding java' },
  { path: '/traces', label: 'Trace Investigation', group: 'Investigate', keywords: 'distributed tracing spans waterfall' },
  { path: '/errors', label: 'Error Investigation', group: 'Investigate', keywords: 'exceptions fingerprints culprit' },
  { path: '/logs', label: 'Log Explorer', group: 'Investigate', keywords: 'logs histogram search' },
  { path: '/profiling', label: 'Continuous Profiling', group: 'Investigate', keywords: 'pyroscope flamegraph cpu alloc' },
  { path: '/rca', label: 'Root-Cause Analysis', group: 'Investigate', keywords: 'rca incident candidates' },
  { path: '/databases', label: 'Database Monitoring', group: 'Resources', keywords: 'dbm sql postgres mysql redis oracle mongo' },
  { path: '/infrastructure', label: 'Infrastructure & Containers', group: 'Resources', keywords: 'hosts cpu memory containers' },
  { path: '/jvm', label: 'JVM & Connection Pools', group: 'Resources', keywords: 'jvm gc heap threads hikaricp' },
  { path: '/alerts', label: 'Alerts & Baselines', group: 'Reliability', keywords: 'alerts rules firing channels' },
  { path: '/slos', label: 'SLOs & Releases', group: 'Reliability', keywords: 'slo error budget burn rate deployments' },
  { path: '/fleet', label: 'Agent Fleet (OpAMP & Java)', group: 'Manage', keywords: 'opamp fleet rollouts canary' },
  { path: '/dashboards', label: 'Custom Dashboards', group: 'Manage', keywords: 'dashboards widgets query builder' },
  { path: '/rum', label: 'Browser RUM', group: 'Manage', keywords: 'rum web vitals lcp cls inp' },
  { path: '/synthetics', label: 'Synthetic Monitoring', group: 'Manage', keywords: 'synthetics playwright uptime' },
  { path: '/audit', label: 'Audit Log', group: 'Manage', keywords: 'audit compliance events', requiredPermission: 'AUDIT_READ' },
  { path: '/users', label: 'Users & RBAC', group: 'Manage', keywords: 'users roles permissions', requiredPermission: 'USER_MANAGE' },
  { path: '/identity', label: 'Enterprise Identity (SAML & SCIM)', group: 'Manage', keywords: 'saml sso scim idp', requiredPermission: 'USER_MANAGE' },
];

export const CommandPalette: React.FC<CommandPaletteProps> = ({
  open,
  onOpenChange,
  permissions,
}) => {
  const navigate = useNavigate();
  const { setPreference } = useTheme();
  const { setTimeRange, setTimePopoverOpen, setEnvDropdownOpen, environments, setEnvironment } =
    useGlobalContext();

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        onOpenChange(!open);
      } else if (e.key === 'Escape' && open) {
        onOpenChange(false);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [open, onOpenChange]);

  const visibleRoutes = ROUTE_COMMANDS.filter(
    (item) => !item.requiredPermission || !permissions || permissions.includes(item.requiredPermission),
  );

  const runAndClose = (fn: () => void) => {
    fn();
    onOpenChange(false);
  };

  return (
    <Command.Dialog
      open={open}
      onOpenChange={onOpenChange}
      label="PulseTrace Command Palette"
      className="pt-cmdk-dialog"
    >
      <div className="pt-cmdk-header">
        <Command.Input
          placeholder="Jump to view, switch theme, or set time range..."
          aria-label="Command palette search"
          className="pt-cmdk-input"
        />
        <kbd className="pt-cmdk-esc">ESC</kbd>
      </div>
      <Command.List className="pt-cmdk-list">
        <Command.Empty className="pt-cmdk-empty">
          No matching views or actions found.
        </Command.Empty>

        <Command.Group heading="Navigation" className="pt-cmdk-group">
          {visibleRoutes.map((route) => (
            <Command.Item
              key={route.path}
              value={`${route.label} ${route.group} ${route.keywords}`}
              onSelect={() => runAndClose(() => navigate(route.path))}
              className="pt-cmdk-item"
            >
              <span>{route.label}</span>
              <span className="pt-cmdk-badge">{route.group}</span>
            </Command.Item>
          ))}
        </Command.Group>

        <Command.Group heading="Time Range" className="pt-cmdk-group">
          <Command.Item
            value="open custom time range picker"
            onSelect={() => runAndClose(() => setTimePopoverOpen(true))}
            className="pt-cmdk-item"
          >
            <span>Open Time-Range Picker</span>
            <span className="pt-cmdk-badge">Context</span>
          </Command.Item>
          {TIME_RANGE_PRESETS.filter((p) => ['15m', '1h', '6h', '24h', '7d'].includes(p.value)).map(
            (preset) => (
              <Command.Item
                key={preset.value}
                value={`time range ${preset.label}`}
                onSelect={() => runAndClose(() => setTimeRange(preset.value))}
                className="pt-cmdk-item"
              >
                <span>Set Time Range: {preset.label}</span>
                <span className="pt-cmdk-badge">Preset</span>
              </Command.Item>
            ),
          )}
        </Command.Group>

        <Command.Group heading="Environment" className="pt-cmdk-group">
          <Command.Item
            value="open environment selector"
            onSelect={() => runAndClose(() => setEnvDropdownOpen(true))}
            className="pt-cmdk-item"
          >
            <span>Open Environment Selector</span>
            <span className="pt-cmdk-badge">Context</span>
          </Command.Item>
          <Command.Item
            value="environment all environments"
            onSelect={() => runAndClose(() => setEnvironment(''))}
            className="pt-cmdk-item"
          >
            <span>Environment: All environments</span>
            <span className="pt-cmdk-badge">Filter</span>
          </Command.Item>
          {environments.map((env) => (
            <Command.Item
              key={env}
              value={`environment ${env}`}
              onSelect={() => runAndClose(() => setEnvironment(env))}
              className="pt-cmdk-item"
            >
              <span>Environment: {env}</span>
              <span className="pt-cmdk-badge">Filter</span>
            </Command.Item>
          ))}
        </Command.Group>

        <Command.Group heading="Theme" className="pt-cmdk-group">
          <Command.Item
            value="theme dark mode"
            onSelect={() => runAndClose(() => setPreference('dark'))}
            className="pt-cmdk-item"
          >
            <span>Switch to Dark Theme</span>
            <span className="pt-cmdk-badge">Theme</span>
          </Command.Item>
          <Command.Item
            value="theme light mode"
            onSelect={() => runAndClose(() => setPreference('light'))}
            className="pt-cmdk-item"
          >
            <span>Switch to Light Theme</span>
            <span className="pt-cmdk-badge">Theme</span>
          </Command.Item>
          <Command.Item
            value="theme system preference"
            onSelect={() => runAndClose(() => setPreference('system'))}
            className="pt-cmdk-item"
          >
            <span>Follow System Theme</span>
            <span className="pt-cmdk-badge">Theme</span>
          </Command.Item>
        </Command.Group>
      </Command.List>
    </Command.Dialog>
  );
};
