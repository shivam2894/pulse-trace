import React, { Suspense, lazy } from 'react';
import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider, useQuery, useQueryClient } from '@tanstack/react-query';
import { Button, Result, Spin } from 'antd';
import { apiClient } from './api/client';
import { AppShell } from './components/AppShell';
import { LoginPage } from './pages/LoginPage';
import { ApplicationsPage } from './pages/ApplicationsPage';
import { ApplicationDetailPage } from './pages/ApplicationDetailPage';
import { ServicesPage } from './pages/ServicesPage';
import { ThemeProvider } from './theme/ThemeProvider';

const OverviewPage = lazy(() => import('./pages/OverviewPage').then((m) => ({ default: m.OverviewPage })));
const ServiceDetailPage = lazy(() =>
  import('./pages/ServiceDetailPage').then((m) => ({ default: m.ServiceDetailPage })),
);

const TopologyPage = lazy(() => import('./pages/TopologyPage').then((m) => ({ default: m.TopologyPage })));
const TracesPage = lazy(() => import('./pages/TracesPage').then((m) => ({ default: m.TracesPage })));
const ErrorsPage = lazy(() => import('./pages/ErrorsPage').then((m) => ({ default: m.ErrorsPage })));
const JvmDiagnosticsPage = lazy(() =>
  import('./pages/JvmDiagnosticsPage').then((m) => ({ default: m.JvmDiagnosticsPage })),
);
const DatabasesPage = lazy(() =>
  import('./pages/DatabasesPage').then((m) => ({ default: m.DatabasesPage })),
);
const SyntheticsPage = lazy(() =>
  import('./pages/SyntheticsPage').then((m) => ({ default: m.SyntheticsPage })),
);
const DashboardsPage = lazy(() => import('./pages/DashboardsPage').then((m) => ({ default: m.DashboardsPage })));
const AlertsPage = lazy(() => import('./pages/AlertsPage').then((m) => ({ default: m.AlertsPage })));
const SlosPage = lazy(() => import('./pages/SlosPage').then((m) => ({ default: m.SlosPage })));
const RcaPage = lazy(() => import('./pages/RcaPage').then((m) => ({ default: m.RcaPage })));
const ProfilingPage = lazy(() =>
  import('./pages/ProfilingPage').then((m) => ({ default: m.ProfilingPage })),
);
const InfrastructurePage = lazy(() =>
  import('./pages/InfrastructurePage').then((m) => ({ default: m.InfrastructurePage })),
);
const LogsPage = lazy(() => import('./pages/LogsPage').then((m) => ({ default: m.LogsPage })));
const RumPage = lazy(() => import('./pages/RumPage').then((m) => ({ default: m.RumPage })));
const AuditPage = lazy(() => import('./pages/AuditPage').then((m) => ({ default: m.AuditPage })));
const UsersPage = lazy(() => import('./pages/UsersPage').then((m) => ({ default: m.UsersPage })));
const IdentityPage = lazy(() => import('./pages/IdentityPage').then((m) => ({ default: m.IdentityPage })));
const FleetPage = lazy(() => import('./pages/FleetPage').then((m) => ({ default: m.FleetPage })));

class RouteErrorBoundary extends React.Component<
  { children: React.ReactNode },
  { hasError: boolean; message: string }
> {
  constructor(props: { children: React.ReactNode }) {
    super(props);
    this.state = { hasError: false, message: '' };
  }

  static getDerivedStateFromError(error: Error) {
    return { hasError: true, message: error?.message || 'Unexpected rendering error' };
  }

  render() {
    if (this.state.hasError) {
      return (
        <Result
          status="error"
          title="Unable to render view"
          subTitle={this.state.message}
          extra={
            <Button type="primary" onClick={() => this.setState({ hasError: false, message: '' })}>
              Retry
            </Button>
          }
        />
      );
    }
    return this.props.children;
  }
}

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: false,
      refetchOnWindowFocus: false,
    },
  },
});

export const AppRoutes: React.FC = () => {
  const qc = useQueryClient();
  const { data: session, isLoading } = useQuery({
    queryKey: ['auth', 'me'],
    queryFn: apiClient.me,
  });

  if (isLoading) {
    return (
      <div style={{ minHeight: '100vh', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
        <Spin size="large" />
      </div>
    );
  }

  if (!session?.authenticated) {
    return <LoginPage onSuccess={() => qc.invalidateQueries({ queryKey: ['auth', 'me'] })} />;
  }

  const handleLogout = async () => {
    await apiClient.logout();
    qc.setQueryData(['auth', 'me'], null);
    qc.invalidateQueries();
  };

  return (
    <AppShell username={session.username} permissions={session.permissions} onLogout={handleLogout}>
      <RouteErrorBoundary>
        <Suspense
          fallback={
            <div style={{ minHeight: 280, display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
              <Spin size="large" />
            </div>
          }
        >
          <Routes>
            <Route path="/" element={<OverviewPage permissions={session.permissions} />} />
            <Route path="/overview" element={<OverviewPage permissions={session.permissions} />} />
            <Route path="/services" element={<ServicesPage />} />
            <Route path="/services/:serviceName" element={<ServiceDetailPage />} />
            <Route path="/topology" element={<TopologyPage />} />
            <Route path="/traces" element={<TracesPage />} />
            <Route path="/errors" element={<ErrorsPage />} />
            <Route path="/dashboards" element={<DashboardsPage />} />
            <Route path="/dashboards/:dashboardId" element={<DashboardsPage />} />
            <Route path="/alerts" element={<AlertsPage />} />
            <Route path="/slos" element={<SlosPage />} />
            <Route path="/rca" element={<RcaPage />} />
            <Route path="/profiling" element={<ProfilingPage />} />
            <Route path="/infrastructure" element={<InfrastructurePage />} />
            <Route path="/logs" element={<LogsPage />} />
            <Route path="/rum" element={<RumPage />} />
            <Route path="/jvm" element={<JvmDiagnosticsPage />} />
            <Route path="/databases" element={<DatabasesPage />} />
            <Route path="/synthetics" element={<SyntheticsPage />} />
            <Route path="/applications" element={<ApplicationsPage />} />
            <Route path="/applications/:applicationId" element={<ApplicationDetailPage />} />
            <Route path="/fleet" element={<FleetPage permissions={session.permissions} />} />
            <Route path="/audit" element={<AuditPage />} />
            <Route path="/users" element={<UsersPage />} />
            <Route path="/identity" element={<IdentityPage />} />
            <Route path="*" element={<Navigate to="/applications" replace />} />
          </Routes>
        </Suspense>
      </RouteErrorBoundary>
    </AppShell>
  );
};

export function App() {
  return (
    <ThemeProvider>
      <QueryClientProvider client={queryClient}>
        <BrowserRouter>
          <AppRoutes />
        </BrowserRouter>
      </QueryClientProvider>
    </ThemeProvider>
  );
}

export default App;
