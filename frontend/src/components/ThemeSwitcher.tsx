import React from 'react';
import { Segmented, Tooltip } from 'antd';
import { DesktopOutlined, MoonOutlined, SunOutlined } from '@ant-design/icons';
import { ThemePreference, useTheme } from '../theme/ThemeProvider';

export const ThemeSwitcher: React.FC = () => {
  const { preference, setPreference } = useTheme();

  return (
    <Segmented<ThemePreference>
      size="small"
      aria-label="Theme selector"
      value={preference}
      onChange={(val) => setPreference(val)}
      options={[
        {
          value: 'light',
          label: (
            <Tooltip title="Light mode">
              <span aria-label="Light mode" style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                <SunOutlined />
              </span>
            </Tooltip>
          ),
        },
        {
          value: 'dark',
          label: (
            <Tooltip title="Dark mode">
              <span aria-label="Dark mode" style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                <MoonOutlined />
              </span>
            </Tooltip>
          ),
        },
        {
          value: 'system',
          label: (
            <Tooltip title="System preference">
              <span aria-label="System preference" style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                <DesktopOutlined />
              </span>
            </Tooltip>
          ),
        },
      ]}
    />
  );
};
