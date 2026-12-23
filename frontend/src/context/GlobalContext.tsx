import React, { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { apiClient } from '../api/client';

export type TimeRangePreset =
  | '5m'
  | '15m'
  | '30m'
  | '1h'
  | '3h'
  | '6h'
  | '12h'
  | '24h'
  | '7d'
  | '30d'
  | 'custom';

export const TIME_RANGE_PRESETS: Array<{ value: TimeRangePreset; label: string; minutes?: number }> = [
  { value: '5m', label: 'Last 5m', minutes: 5 },
  { value: '15m', label: 'Last 15m', minutes: 15 },
  { value: '30m', label: 'Last 30m', minutes: 30 },
  { value: '1h', label: 'Last 1h', minutes: 60 },
  { value: '3h', label: 'Last 3h', minutes: 180 },
  { value: '6h', label: 'Last 6h', minutes: 360 },
  { value: '12h', label: 'Last 12h', minutes: 720 },
  { value: '24h', label: 'Last 24h', minutes: 1440 },
  { value: '7d', label: 'Last 7d', minutes: 10080 },
  { value: '30d', label: 'Last 30d', minutes: 43200 },
  { value: 'custom', label: 'Custom range' },
];

interface GlobalContextValue {
  timeRange: TimeRangePreset;
  setTimeRange: (preset: TimeRangePreset) => void;
  customFrom: string;
  customTo: string;
  setCustomRange: (fromIso: string, toIso: string) => void;
  fromIso: string;
  toIso: string;
  environment: string;
  setEnvironment: (env: string) => void;
  environments: string[];
  timePopoverOpen: boolean;
  setTimePopoverOpen: (open: boolean) => void;
  envDropdownOpen: boolean;
  setEnvDropdownOpen: (open: boolean) => void;
}

const GlobalContext = createContext<GlobalContextValue | undefined>(undefined);

function isPreset(v: string | null): v is TimeRangePreset {
  return TIME_RANGE_PRESETS.some((p) => p.value === v);
}

export const GlobalContextProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [searchParams, setSearchParams] = useSearchParams();
  const initialRange = searchParams.get('range');
  const [timeRange, setTimeRangeState] = useState<TimeRangePreset>(
    isPreset(initialRange) ? initialRange : '1h',
  );
  const [customFrom, setCustomFrom] = useState<string>(() => searchParams.get('from') || '');
  const [customTo, setCustomTo] = useState<string>(() => searchParams.get('to') || '');
  const [environment, setEnvironmentState] = useState<string>(() => searchParams.get('env') || '');
  const [timePopoverOpen, setTimePopoverOpen] = useState(false);
  const [envDropdownOpen, setEnvDropdownOpen] = useState(false);

  const envQuery = useQuery({
    queryKey: ['global', 'environments'],
    queryFn: () =>
      typeof apiClient.listEnvironments === 'function'
        ? apiClient.listEnvironments()
        : Promise.resolve([]),
    staleTime: 60_000,
  });

  const environments = useMemo(
    () => (envQuery.data ?? []).map((e) => e.name).filter(Boolean),
    [envQuery.data],
  );

  useEffect(() => {
    const urlEnv = searchParams.get('env') ?? '';
    if (urlEnv !== environment) {
      setEnvironmentState(urlEnv);
    }
    const urlRange = searchParams.get('range');
    if (isPreset(urlRange) && urlRange !== timeRange) {
      setTimeRangeState(urlRange);
    }
  }, [searchParams]);

  const setTimeRange = useCallback(
    (preset: TimeRangePreset) => {
      setTimeRangeState(preset);
      setSearchParams(
        (prev) => {
          const next = new URLSearchParams(prev);
          next.set('range', preset);
          if (preset !== 'custom') {
            next.delete('from');
            next.delete('to');
          }
          return next;
        },
        { replace: true },
      );
    },
    [setSearchParams],
  );

  const setCustomRange = useCallback(
    (fromIso: string, toIso: string) => {
      setTimeRangeState('custom');
      setCustomFrom(fromIso);
      setCustomTo(toIso);
      setSearchParams(
        (prev) => {
          const next = new URLSearchParams(prev);
          next.set('range', 'custom');
          next.set('from', fromIso);
          next.set('to', toIso);
          return next;
        },
        { replace: true },
      );
    },
    [setSearchParams],
  );

  const setEnvironment = useCallback(
    (env: string) => {
      setEnvironmentState(env);
      setSearchParams(
        (prev) => {
          const next = new URLSearchParams(prev);
          if (env) {
            next.set('env', env);
          } else {
            next.delete('env');
          }
          return next;
        },
        { replace: true },
      );
    },
    [setSearchParams],
  );

  const { fromIso, toIso } = useMemo(() => {
    if (timeRange === 'custom' && customFrom && customTo) {
      return { fromIso: customFrom, toIso: customTo };
    }
    const preset = TIME_RANGE_PRESETS.find((p) => p.value === timeRange) ?? TIME_RANGE_PRESETS[3];
    const now = new Date();
    const from = new Date(now.getTime() - (preset.minutes ?? 60) * 60_000);
    return { fromIso: from.toISOString(), toIso: now.toISOString() };
  }, [timeRange, customFrom, customTo]);

  const value = useMemo<GlobalContextValue>(
    () => ({
      timeRange,
      setTimeRange,
      customFrom,
      customTo,
      setCustomRange,
      fromIso,
      toIso,
      environment,
      setEnvironment,
      environments,
      timePopoverOpen,
      setTimePopoverOpen,
      envDropdownOpen,
      setEnvDropdownOpen,
    }),
    [
      timeRange,
      setTimeRange,
      customFrom,
      customTo,
      setCustomRange,
      fromIso,
      toIso,
      environment,
      setEnvironment,
      environments,
      timePopoverOpen,
      envDropdownOpen,
    ],
  );

  return <GlobalContext.Provider value={value}>{children}</GlobalContext.Provider>;
};

const FALLBACK_NOW_MS = Date.now();
const FALLBACK_CONTEXT: GlobalContextValue = {
  timeRange: '1h',
  setTimeRange: () => undefined,
  customFrom: '',
  customTo: '',
  setCustomRange: () => undefined,
  fromIso: new Date(FALLBACK_NOW_MS - 3600_000).toISOString(),
  toIso: new Date(FALLBACK_NOW_MS).toISOString(),
  environment: '',
  setEnvironment: () => undefined,
  environments: [],
  timePopoverOpen: false,
  setTimePopoverOpen: () => undefined,
  envDropdownOpen: false,
  setEnvDropdownOpen: () => undefined,
};

export function useGlobalContext(): GlobalContextValue {
  const ctx = useContext(GlobalContext);
  return ctx ?? FALLBACK_CONTEXT;
}
