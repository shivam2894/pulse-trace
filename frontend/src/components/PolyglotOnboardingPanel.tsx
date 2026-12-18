import React, { useState } from 'react';
import { Alert, Button, Card, Segmented, Space, Typography, message } from 'antd';
import { CopyOutlined } from '@ant-design/icons';

interface PolyglotOnboardingPanelProps {
  serviceName: string;
  defaultLanguage: string;
  environment?: string;
}

const LANGUAGE_OPTIONS = [
  { label: 'Java', value: 'java' },
  { label: 'eBPF Zero-Code (Linux/K8s)', value: 'ebpf' },
  { label: 'Node.js', value: 'nodejs' },
  { label: 'Python', value: 'python' },
  { label: 'Go', value: 'go' },
  { label: '.NET', value: 'dotnet' },
  { label: 'Browser RUM', value: 'browser' },
];

function buildSnippet(lang: string, serviceName: string, env: string): {
  title: string;
  install: string;
  run: string;
  notes: string;
} {
  const safeSvc = serviceName || 'my-service';
  const safeEnv = env || 'default';
  switch (lang) {
    case 'ebpf':
      return {
        title: 'eBPF Zero-Code Instrumentation (OBI — Linux >= 5.8 BTF / Kubernetes)',
        install:
          '# Kubernetes Helm (opt-in):\nhelm upgrade --install pulsetrace deploy/helm/pulsetrace \\\n  --set ebpf.enabled=true \\\n  --set secrets.values.obiApiKey=<YOUR_API_KEY>\n\n# Standalone Linux (systemd):\n# Install official otel/ebpf-instrument (obi v1.0.0) and deploy/systemd/pulsetrace-obi.service',
        run: [
          '# Required Linux kernel >= 5.8 with /sys/kernel/btf/vmlinux (unsupported on macOS host)',
          '# Least-privilege capabilities: CAP_BPF, CAP_PERFMON, CAP_SYS_PTRACE, CAP_DAC_READ_SEARCH, CAP_NET_RAW',
          '# No privileged: true and no CAP_SYS_ADMIN (Java TLS injection skipped; use Java agent for JVM TLS/profiling)',
          'export OTEL_EXPORTER_OTLP_HEADERS="x-apm-api-key=<YOUR_API_KEY>"',
          'export OTEL_EBPF_EXCLUDE_OTEL_INSTRUMENTED_SERVICES="true"',
          'obi -config /etc/pulsetrace/obi-config.yaml',
        ].join('\n'),
        notes:
          'OBI automatically excludes processes already instrumented by pulsetrace-javaagent. Replace <YOUR_API_KEY> via Kubernetes Secret or chmod 0600 /etc/pulsetrace/obi.env; never hardcode credentials.',
      };
    case 'nodejs':
      return {
        title: 'Node.js (OpenTelemetry Zero-Code Auto-Instrumentation)',
        install: 'npm install @opentelemetry/auto-instrumentations-node @opentelemetry/api',
        run: [
          `export OTEL_SERVICE_NAME="${safeSvc}"`,
          `export OTEL_RESOURCE_ATTRIBUTES="deployment.environment.name=${safeEnv}"`,
          'export OTEL_EXPORTER_OTLP_PROTOCOL="http/protobuf"',
          'export OTEL_EXPORTER_OTLP_ENDPOINT="http://localhost:4318"',
          'export OTEL_EXPORTER_OTLP_HEADERS="x-apm-api-key=<YOUR_API_KEY>"',
          'export OTEL_NODE_RESOURCE_DETECTORS="env,host,os"',
          'node --require @opentelemetry/auto-instrumentations-node/register app.js',
        ].join('\n'),
        notes:
          'Generate an API key in the "API Keys" tab and replace <YOUR_API_KEY> in your runtime environment. Do not hardcode API keys in source control.',
      };
    case 'python':
      return {
        title: 'Python (OpenTelemetry Distro + OTLP HTTP/gRPC)',
        install:
          'pip install opentelemetry-distro opentelemetry-exporter-otlp && opentelemetry-bootstrap -a install',
        run: [
          `export OTEL_SERVICE_NAME="${safeSvc}"`,
          `export OTEL_RESOURCE_ATTRIBUTES="deployment.environment.name=${safeEnv}"`,
          'export OTEL_EXPORTER_OTLP_PROTOCOL="http/protobuf"',
          'export OTEL_EXPORTER_OTLP_ENDPOINT="http://localhost:4318"',
          'export OTEL_EXPORTER_OTLP_HEADERS="x-apm-api-key=<YOUR_API_KEY>"',
          'opentelemetry-instrument python app.py',
        ].join('\n'),
        notes:
          'For FastAPI/Flask/Django, opentelemetry-bootstrap installs framework instrumentations automatically.',
      };
    case 'go':
      return {
        title: 'Go (OpenTelemetry Go SDK + OTLP HTTP/gRPC Exporter)',
        install:
          'go get go.opentelemetry.io/otel go.opentelemetry.io/otel/sdk go.opentelemetry.io/otel/exporters/otlp/otlptrace/otlptracehttp go.opentelemetry.io/contrib/instrumentation/net/http/otelhttp',
        run: [
          `export OTEL_SERVICE_NAME="${safeSvc}"`,
          `export OTEL_RESOURCE_ATTRIBUTES="deployment.environment.name=${safeEnv}"`,
          'export OTEL_EXPORTER_OTLP_ENDPOINT="http://localhost:4318"',
          'export OTEL_EXPORTER_OTLP_HEADERS="x-apm-api-key=<YOUR_API_KEY>"',
          'go run ./cmd/server',
        ].join('\n'),
        notes:
          'Wrap HTTP handlers with otelhttp.NewHandler and initialize otlptracehttp.New(ctx) so standard OTEL_EXPORTER_OTLP_* env vars are honored automatically.',
      };
    case 'dotnet':
      return {
        title: '.NET (OpenTelemetry .NET Automatic Instrumentation)',
        install:
          'curl -sSfL https://github.com/open-telemetry/opentelemetry-dotnet-instrumentation/releases/latest/download/otel-dotnet-auto-install.sh | sh',
        run: [
          'source $HOME/.otel-dotnet-auto/instrument.sh',
          `export OTEL_SERVICE_NAME="${safeSvc}"`,
          `export OTEL_RESOURCE_ATTRIBUTES="deployment.environment.name=${safeEnv}"`,
          'export OTEL_EXPORTER_OTLP_PROTOCOL="http/protobuf"',
          'export OTEL_EXPORTER_OTLP_ENDPOINT="http://localhost:4318"',
          'export OTEL_EXPORTER_OTLP_HEADERS="x-apm-api-key=<YOUR_API_KEY>"',
          'dotnet YourApp.dll',
        ].join('\n'),
        notes:
          'Supports ASP.NET Core, HttpClient, SqlClient, and Npgsql zero-code instrumentation.',
      };
    case 'browser':
      return {
        title: 'Browser RUM (PulseTrace Web Vitals + W3C Trace Context)',
        install: 'npm install web-vitals',
        run: [
          'initPulseTraceRum({',
          '  endpoint: "/api/v1/rum/ingest",',
          '  apiKey: import.meta.env.VITE_PULSETRACE_RUM_KEY,',
          `  environment: "${safeEnv}",`,
          '});',
        ].join('\n'),
        notes:
          'Authoritative appName is bound server-side to your authenticated API key application. Ensure apm.cors.allowed-origins includes your frontend origin if cross-origin.',
      };
    default:
      return {
        title: 'Java (PulseTrace OpenTelemetry Java Agent)',
        install: '# Package agent/pulsetrace-javaagent.jar via Maven',
        run: [
          'java -javaagent:/path/to/pulsetrace-javaagent.jar \\',
          `  -Dpulsetrace.service.name=${safeSvc} \\`,
          `  -Dpulsetrace.environment=${safeEnv} \\`,
          '  -Dpulsetrace.control.plane.url=http://localhost:8080 \\',
          '  -Dpulsetrace.api.key=<YOUR_API_KEY> \\',
          '  -Dotel.exporter.otlp.endpoint=http://localhost:4317 \\',
          '  -Dotel.exporter.otlp.headers=x-apm-api-key=<YOUR_API_KEY> \\',
          '  # Optional continuous profiling (disabled by default; sends CPU/alloc JFR to Pyroscope): \\',
          '  -Dpulsetrace.profiling.enabled=true \\',
          '  -jar your-app.jar',
        ].join('\n'),
        notes:
          'Default instrumentation profile is "balanced" and continuous profiling is opt-in (pulsetrace.profiling.enabled=false). When enabled, verify CPU and allocation flamegraphs under Continuous Profiling (/profiling).',
      };
  }
}

export const PolyglotOnboardingPanel: React.FC<PolyglotOnboardingPanelProps> = ({
  serviceName,
  defaultLanguage,
  environment,
}) => {
  const initial = LANGUAGE_OPTIONS.some((o) => o.value === defaultLanguage)
    ? defaultLanguage
    : 'java';
  const [lang, setLang] = useState<string>(initial);
  const snippet = buildSnippet(lang, serviceName, environment || 'default');

  const copyText = async (text: string, label: string) => {
    try {
      await navigator.clipboard.writeText(text);
      message.success(`${label} copied`);
    } catch {
      message.info('Copy manually from the code block');
    }
  };

  return (
    <Space direction="vertical" size={14} style={{ width: '100%' }}>
      <Segmented
        options={LANGUAGE_OPTIONS}
        value={lang}
        onChange={(v) => setLang(String(v))}
      />
      <Card size="small" title={snippet.title}>
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <div>
            <Space style={{ marginBottom: 6 }}>
              <Typography.Text strong>1. Install SDK / Agent</Typography.Text>
              <Button
                size="small"
                icon={<CopyOutlined />}
                onClick={() => void copyText(snippet.install, 'Install command')}
              >
                Copy
              </Button>
            </Space>
            <pre style={{ margin: 0, padding: 12, borderRadius: 6, overflowX: 'auto' }}>
              <code>{snippet.install}</code>
            </pre>
          </div>
          <div>
            <Space style={{ marginBottom: 6 }}>
              <Typography.Text strong>2. Configure OTLP & Run</Typography.Text>
              <Button
                size="small"
                icon={<CopyOutlined />}
                onClick={() => void copyText(snippet.run, 'Run configuration')}
              >
                Copy
              </Button>
            </Space>
            <pre style={{ margin: 0, padding: 12, borderRadius: 6, overflowX: 'auto' }}>
              <code>{snippet.run}</code>
            </pre>
          </div>
          <Alert type="info" showIcon message="Configuration & Troubleshooting" description={snippet.notes} />
        </Space>
      </Card>
    </Space>
  );
};
