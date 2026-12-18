#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — Lightweight Operational Self-Observability Diagnostics
# Checks all platform components independently of ClickHouse query pipelines.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_FILE="${ROOT_DIR}/infra/.env"
if [[ -f "${ENV_FILE}" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "${ENV_FILE}"
  set +a
fi

BACKEND_URL="${BACKEND_URL:-http://127.0.0.1:8080}"
ENVOY_ADMIN_URL="${ENVOY_ADMIN_URL:-http://127.0.0.1:${ENVOY_ADMIN_PORT:-9901}}"
ALERTMANAGER_URL="${ALERTMANAGER_URL:-http://127.0.0.1:${ALERTMANAGER_PORT:-9093}}"
SYNTH_URL="${SYNTH_URL:-http://127.0.0.1:${SYNTHETIC_RUNNER_PORT:-8090}}"
CH_URL="${CH_URL:-http://127.0.0.1:${CLICKHOUSE_HTTP_PORT:-8123}}"

echo "=== PulseTrace Platform Diagnostics ($(date -u +%Y-%m-%dT%H:%M:%SZ)) ==="

echo -n "[1] Spring Boot Control Plane (/actuator/health): "
if curl -fsS --max-time 3 "${BACKEND_URL}/actuator/health" 2>/dev/null; then
  echo ""
else
  echo "UNREACHABLE (is apm-server running?)"
fi

if [[ -n "${PULSETRACE_METRICS_SCRAPE_SECRET:-}" ]]; then
  echo -n "[2] Spring Boot Prometheus (/actuator/prometheus sample): "
  if curl -fsS --max-time 3 -H "X-PulseTrace-Metrics-Secret: ${PULSETRACE_METRICS_SCRAPE_SECRET}" \
      "${BACKEND_URL}/actuator/prometheus" 2>/dev/null | grep -E "^(jvm_memory_used_bytes|hikaricp_connections_active|http_server_requests_seconds_count|pulsetrace_clickhouse_query_)" | head -n 10; then
    true
  else
    echo "UNAVAILABLE"
  fi
fi

echo -n "[3] Envoy Admin (/ready): "
curl -fsS --max-time 3 "${ENVOY_ADMIN_URL}/ready" 2>/dev/null || echo "UNREACHABLE"

echo -n "[4] Alertmanager (/-/healthy): "
curl -fsS --max-time 3 "${ALERTMANAGER_URL}/-/healthy" 2>/dev/null && echo "" || echo "UNREACHABLE"

echo -n "[5] Synthetic Runner (/health): "
curl -fsS --max-time 3 "${SYNTH_URL}/health" 2>/dev/null && echo "" || echo "UNREACHABLE"

echo -n "[6] PostgreSQL (pg_isready): "
docker exec apm-postgres pg_isready -U "${POSTGRES_USER:-apm_user}" -d "${POSTGRES_DB:-apm_control}" 2>/dev/null || echo "UNREACHABLE"

echo -n "[7] ClickHouse (/ping): "
curl -fsS --max-time 3 "${CH_URL}/ping" 2>/dev/null && echo "" || echo "UNREACHABLE"

for col in apm-otel-collector apm-otel-collector-tail-1 apm-otel-collector-tail-2 apm-otel-collector-dbm; do
  echo -n "[8] Collector ${col} (:13133 health / :8888 metrics): "
  health="$(docker run --rm --network infra_default alpine:3.20 wget -qO- "http://${col}:13133/" 2>/dev/null || echo "DOWN")"
  metric_count="$(docker run --rm --network infra_default alpine:3.20 wget -qO- "http://${col}:8888/metrics" 2>/dev/null | grep -c '^otelcol_' || true)"
  echo "health=${health} otelcol_metrics=${metric_count}"
done
