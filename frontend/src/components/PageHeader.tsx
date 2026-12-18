import React from 'react';
import { Space, Typography } from 'antd';

interface PageHeaderProps {
  title: string;
  subtitle?: React.ReactNode;
  badge?: React.ReactNode;
  actions?: React.ReactNode;
  filters?: React.ReactNode;
}

export const PageHeader: React.FC<PageHeaderProps> = ({
  title,
  subtitle,
  badge,
  actions,
  filters,
}) => {
  return (
    <div
      style={{
        background: 'var(--pt-bg-surface)',
        border: '1px solid var(--pt-border)',
        borderRadius: 'var(--pt-radius-lg)',
        padding: '16px 20px',
        boxShadow: 'var(--pt-shadow-sm)',
      }}
    >
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          flexWrap: 'wrap',
          gap: 12,
        }}
      >
        <div>
          <Space size={10} align="center" wrap>
            <Typography.Title
              level={3}
              style={{
                margin: 0,
                fontSize: 20,
                fontWeight: 700,
                letterSpacing: '-0.015em',
                color: 'var(--pt-text-primary)',
              }}
            >
              {title}
            </Typography.Title>
            {badge}
          </Space>
          {subtitle && (
            <div style={{ marginTop: 3, fontSize: 13, color: 'var(--pt-text-secondary)' }}>
              {subtitle}
            </div>
          )}
        </div>
        {actions && (
          <Space wrap size={8}>
            {actions}
          </Space>
        )}
      </div>

      {filters && (
        <div
          style={{
            marginTop: 14,
            paddingTop: 14,
            borderTop: '1px solid var(--pt-border)',
            display: 'flex',
            flexWrap: 'wrap',
            gap: 8,
            alignItems: 'center',
          }}
        >
          {filters}
        </div>
      )}
    </div>
  );
};
