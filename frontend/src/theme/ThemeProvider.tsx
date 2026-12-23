import React, { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import { ConfigProvider, theme as antdTheme } from 'antd';
import { MotionConfig } from 'motion/react';

export const CHART_PALETTE = [
  '#6366f1',
  '#06b6d4',
  '#10b981',
  '#f59e0b',
  '#ec4899',
  '#8b5cf6',
] as const;

export type ThemePreference = 'dark' | 'light' | 'system';
export type ResolvedTheme = 'dark' | 'light';

const STORAGE_KEY = 'pulsetrace.theme';

interface ThemeContextValue {
  preference: ThemePreference;
  resolvedTheme: ResolvedTheme;
  setPreference: (pref: ThemePreference) => void;
}

const ThemeContext = createContext<ThemeContextValue>({
  preference: 'dark',
  resolvedTheme: 'dark',
  setPreference: () => undefined,
});

function getSystemTheme(): ResolvedTheme {
  if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
    return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
  }
  return 'dark';
}

function readStoredPreference(): ThemePreference {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (raw === 'dark' || raw === 'light' || raw === 'system') {
      return raw;
    }
  } catch {
    // ignore storage errors
  }
  return 'dark';
}

export const ThemeProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [preference, setPreferenceState] = useState<ThemePreference>(readStoredPreference);
  const [systemTheme, setSystemTheme] = useState<ResolvedTheme>(getSystemTheme);

  useEffect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
      return undefined;
    }
    const mql = window.matchMedia('(prefers-color-scheme: dark)');
    const handler = (e: MediaQueryListEvent) => setSystemTheme(e.matches ? 'dark' : 'light');
    if (typeof mql.addEventListener === 'function') {
      mql.addEventListener('change', handler);
      return () => mql.removeEventListener('change', handler);
    }
    return undefined;
  }, []);

  const resolvedTheme: ResolvedTheme = preference === 'system' ? systemTheme : preference;

  useEffect(() => {
    document.documentElement.dataset.theme = resolvedTheme;
    document.documentElement.dataset.themePreference = preference;
    document.documentElement.style.colorScheme = resolvedTheme;
  }, [resolvedTheme, preference]);

  const setPreference = useCallback((next: ThemePreference) => {
    setPreferenceState(next);
    try {
      localStorage.setItem(STORAGE_KEY, next);
    } catch {
      // ignore storage errors
    }
  }, []);

  const contextValue = useMemo(
    () => ({ preference, resolvedTheme, setPreference }),
    [preference, resolvedTheme, setPreference]
  );

  const antdConfig = useMemo(() => {
    const isDark = resolvedTheme === 'dark';
    return {
      algorithm: isDark ? antdTheme.darkAlgorithm : antdTheme.defaultAlgorithm,
      token: {
        colorPrimary: '#6366f1',
        colorInfo: '#3b82f6',
        colorSuccess: '#10b981',
        colorWarning: '#f59e0b',
        colorError: '#ef4444',
        fontFamily: "var(--pt-font-sans, 'Inter', -apple-system, BlinkMacSystemFont, sans-serif)",
        fontFamilyCode: "var(--pt-font-mono, 'JetBrains Mono', monospace)",
        fontSize: 13,
        borderRadius: 8,
        colorBgBase: isDark ? '#0b0e14' : '#f5f7fb',
        colorBgContainer: isDark ? '#121722' : '#ffffff',
        colorBgElevated: isDark ? '#181f2e' : '#ffffff',
        colorBorder: isDark ? 'rgba(148, 163, 184, 0.16)' : 'rgba(15, 23, 42, 0.1)',
      },
      components: {
        Layout: {
          siderBg: isDark ? '#0e121b' : '#ffffff',
          headerBg: isDark ? '#0e121b' : '#ffffff',
          bodyBg: isDark ? '#0b0e14' : '#f5f7fb',
        },
        Menu: {
          darkItemBg: '#0e121b',
          darkItemSelectedBg: 'rgba(99, 102, 241, 0.18)',
          itemSelectedBg: 'rgba(99, 102, 241, 0.12)',
          itemSelectedColor: isDark ? '#e0e7ff' : '#4f46e5',
        },
        Table: {
          headerBg: isDark ? '#181f2e' : '#f1f5f9',
          rowHoverBg: isDark ? '#1e273a' : '#f8fafc',
        },
        Drawer: {
          colorBgElevated: isDark ? '#121722' : '#ffffff',
        },
        Modal: {
          contentBg: isDark ? '#121722' : '#ffffff',
          headerBg: isDark ? '#121722' : '#ffffff',
        },
      },
    };
  }, [resolvedTheme]);

  return (
    <ThemeContext.Provider value={contextValue}>
      <MotionConfig reducedMotion="user">
        <ConfigProvider theme={antdConfig}>{children}</ConfigProvider>
      </MotionConfig>
    </ThemeContext.Provider>
  );
};

export function useTheme() {
  return useContext(ThemeContext);
}
