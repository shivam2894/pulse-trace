#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — Reproducible k6 Performance & Failure-Injection Runner
# Uses grafana/k6:0.55.0 container without requiring a local k6 binary.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_FILE="${ROOT_DIR}/infra/.env"
if [[ -f "${ENV_FILE}" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "${ENV_FILE}"
  set +a
fi

K6_IMAGE="${K6_IMAGE:-grafana/k6:0.55.0}"
API_URL="${API_URL:-http://host.docker.internal:8080/api/v1}"
OTLP_URL="${OTLP_URL:-http://host.docker.internal:4318/v1/traces}"

echo "=== [1/2] Running k6 API Query Benchmark (5 VUs, 10s) ==="
docker run --rm --add-host=host.docker.internal:host-gateway \
  -v "${ROOT_DIR}/performance/k6:/scripts:ro" \
  -e BASE_URL="${API_URL}" \
  -e APM_ADMIN_USERNAME="${APM_ADMIN_USERNAME:-admin}" \
  -e APM_ADMIN_PASSWORD="${APM_ADMIN_PASSWORD:?APM_ADMIN_PASSWORD required}" \
  -e K6_VUS="${K6_API_VUS:-5}" \
  -e K6_DURATION="${K6_DURATION:-10s}" \
  "${K6_IMAGE}" run /scripts/api-queries.js

if [[ -n "${APM_API_KEY:-}" ]]; then
  echo "=== [2/2] Running k6 OTLP Ingestion Benchmark (${K6_RATE:-1000} spans/s, 10s) ==="
  docker run --rm --add-host=host.docker.internal:host-gateway \
    -v "${ROOT_DIR}/performance/k6:/scripts:ro" \
    -e OTLP_URL="${OTLP_URL}" \
    -e APM_API_KEY="${APM_API_KEY}" \
    -e K6_RATE="${K6_RATE:-1000}" \
    -e K6_DURATION="${K6_DURATION:-10s}" \
    "${K6_IMAGE}" run /scripts/otlp-ingest.js
else
  echo "=== [2/2] Skipping OTLP benchmark (set APM_API_KEY to enable) ==="
fi
