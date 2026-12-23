import { useCallback, useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { apiClient } from '../api/client';
import { useGlobalContext } from '../context/GlobalContext';

export type AutoRefreshInterval = 0 | 30_000 | 60_000;

export function useOverviewData() {
  const qc = useQueryClient();
  const { timeRange, fromIso, toIso, environment } = useGlobalContext();
  const [autoRefreshMs, setAutoRefreshMs] = useState<AutoRefreshInterval>(0);
  const [lastRefreshedAt, setLastRefreshedAt] = useState<Date>(() => new Date());

  const envParam = environment || undefined;
  const contextKey = useMemo(
    () => ({ range: timeRange, from: fromIso, to: toIso, env: environment || 'all' }),
    [timeRange, fromIso, toIso, environment],
  );

  const refetchInterval = autoRefreshMs > 0 ? autoRefreshMs : false;

  const servicesQuery = useQuery({
    queryKey: ['overview', 'services', contextKey],
    queryFn: () =>
      apiClient.fetchTelemetryServices({
        environment: envParam,
        from: fromIso,
        to: toIso,
      }),
    refetchInterval,
    staleTime: 15_000,
  });

  const timeSeriesQuery = useQuery({
    queryKey: ['overview', 'timeseries', contextKey],
    queryFn: () =>
      apiClient.fetchTelemetryServiceTimeSeries({
        environment: envParam,
        from: fromIso,
        to: toIso,
      }),
    refetchInterval,
    staleTime: 15_000,
  });

  const alertsQuery = useQuery({
    queryKey: ['overview', 'alerts', 'FIRING'],
    queryFn: () => apiClient.listAlertInstances('FIRING'),
    refetchInterval,
    staleTime: 15_000,
  });

  const slosQuery = useQuery({
    queryKey: ['overview', 'slos'],
    queryFn: () => apiClient.listSlos(),
    refetchInterval,
    staleTime: 30_000,
  });

  const hostsQuery = useQuery({
    queryKey: ['overview', 'infra-hosts', { range: timeRange, from: fromIso, to: toIso }],
    queryFn: () => apiClient.getInfraHosts({ from: fromIso, to: toIso }),
    refetchInterval,
    staleTime: 20_000,
  });

  const jvmQuery = useQuery({
    queryKey: ['overview', 'jvm', contextKey],
    queryFn: () =>
      apiClient.getJvmOverview({
        environment: envParam,
        from: fromIso,
        to: toIso,
      }),
    refetchInterval,
    staleTime: 20_000,
  });

  const dbTargetsQuery = useQuery({
    queryKey: ['overview', 'db-targets'],
    queryFn: () => apiClient.listDbTargets(),
    refetchInterval,
    staleTime: 30_000,
  });

  const fleetQuery = useQuery({
    queryKey: ['overview', 'fleet'],
    queryFn: () => apiClient.listFleetAgents(),
    refetchInterval,
    staleTime: 20_000,
  });

  const errorsQuery = useQuery({
    queryKey: ['overview', 'recent-errors', contextKey],
    queryFn: () =>
      apiClient.fetchTelemetryErrors({
        environment: envParam,
        from: fromIso,
        to: toIso,
        limit: 5,
      }),
    refetchInterval,
    staleTime: 20_000,
  });

  const deploymentsQuery = useQuery({
    queryKey: ['overview', 'recent-deployments', { env: environment || 'all' }],
    queryFn: () =>
      apiClient.listDeployments({
        environment: envParam,
        limit: 5,
      }),
    refetchInterval,
    staleTime: 30_000,
  });

  const refreshAll = useCallback(async () => {
    await qc.invalidateQueries({ queryKey: ['overview'] });
    setLastRefreshedAt(new Date());
  }, [qc]);

  const isFetchingAny =
    servicesQuery.isFetching ||
    timeSeriesQuery.isFetching ||
    alertsQuery.isFetching ||
    hostsQuery.isFetching ||
    jvmQuery.isFetching ||
    dbTargetsQuery.isFetching ||
    fleetQuery.isFetching ||
    errorsQuery.isFetching ||
    deploymentsQuery.isFetching;

  return {
    contextKey,
    autoRefreshMs,
    setAutoRefreshMs,
    lastRefreshedAt,
    isFetchingAny,
    refreshAll,
    servicesQuery,
    timeSeriesQuery,
    alertsQuery,
    slosQuery,
    hostsQuery,
    jvmQuery,
    dbTargetsQuery,
    fleetQuery,
    errorsQuery,
    deploymentsQuery,
  };
}
