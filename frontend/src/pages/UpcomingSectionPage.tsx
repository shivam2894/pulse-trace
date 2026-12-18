import React from 'react';
import { Card, Empty, Tag, Typography, Button, Space } from 'antd';
import { useNavigate } from 'react-router-dom';
import { PageHeader } from '../components/PageHeader';

interface UpcomingSectionPageProps {
  title: string;
  targetPhase: string;
  description: string;
}

export const UpcomingSectionPage: React.FC<UpcomingSectionPageProps> = ({
  title,
  targetPhase,
  description,
}) => {
  const navigate = useNavigate();

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <PageHeader
        title={title}
        badge={<Tag color="geekblue">{targetPhase}</Tag>}
        subtitle="Planned observability workspace"
      />
      <Card>
        <Empty
          description={
            <Space direction="vertical" size={4}>
              <Typography.Text>{description}</Typography.Text>
              <Typography.Text type="secondary">
                Register your applications and generate API keys so agents are ready when this section activates.
              </Typography.Text>
            </Space>
          }
        >
          <Button type="primary" onClick={() => navigate('/applications')}>
            Go to Applications
          </Button>
        </Empty>
      </Card>
    </Space>
  );
};
