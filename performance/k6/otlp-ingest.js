import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const TARGET_RATE = Number(__ENV.K6_RATE || 1000);
const DURATION = __ENV.K6_DURATION || '10s';
const OTLP_URL = __ENV.OTLP_URL || 'http://host.docker.internal:4318/v1/traces';
const API_KEYS = (__ENV.APM_API_KEYS || __ENV.APM_API_KEY || '')
  .split(',')
  .map((s) => s.trim())
  .filter(Boolean);
const SPANS_PER_REQ = Number(__ENV.SPANS_PER_REQ || 25);

export const acceptedSpans = new Counter('pulsetrace_accepted_spans');
export const rejectedSpans = new Counter('pulsetrace_rejected_spans');
export const status200 = new Counter('pulsetrace_http_200');
export const status403 = new Counter('pulsetrace_http_403');
export const status429 = new Counter('pulsetrace_http_429');
export const statusOther = new Counter('pulsetrace_http_other');

export const options = {
  scenarios: {
    otlp_ingest: {
      executor: 'constant-arrival-rate',
      rate: Math.max(1, Math.floor(TARGET_RATE / SPANS_PER_REQ)),
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: Number(__ENV.K6_VUS || 20),
      maxVUs: Number(__ENV.K6_MAX_VUS || 100),
    },
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

function randomHex(len) {
  const chars = '0123456789abcdef';
  let out = '';
  for (let i = 0; i < len; i += 1) {
    out += chars[Math.floor(Math.random() * 16)];
  }
  return out;
}

export default function () {
  if (API_KEYS.length === 0) {
    throw new Error('APM_API_KEY or APM_API_KEYS environment variable is required');
  }
  const apiKey = API_KEYS[__ITER % API_KEYS.length];
  const nowNs = String(Date.now() * 1000000);
  const endNs = String(Date.now() * 1000000 + 5000000);
  const traceId = randomHex(32);

  const spans = [];
  for (let i = 0; i < SPANS_PER_REQ; i += 1) {
    spans.push({
      traceId,
      spanId: randomHex(16),
      name: i === 0 ? 'GET /k6/bench' : `db.query.${i}`,
      kind: i === 0 ? 2 : 3,
      startTimeUnixNano: nowNs,
      endTimeUnixNano: endNs,
      attributes: [
        { key: 'pulsetrace.test', value: { stringValue: 'k6-closure' } },
        { key: 'http.request.method', value: { stringValue: 'GET' } },
      ],
      status: { code: 1 },
    });
  }

  const payload = JSON.stringify({
    resourceSpans: [
      {
        resource: {
          attributes: [
            { key: 'service.name', value: { stringValue: 'k6-otlp-bench' } },
            { key: 'deployment.environment.name', value: { stringValue: 'bench' } },
          ],
        },
        scopeSpans: [{ scope: { name: 'k6' }, spans }],
      },
    ],
  });

  const res = http.post(OTLP_URL, payload, {
    headers: {
      'Content-Type': 'application/json',
      'X-APM-API-Key': apiKey,
    },
    timeout: '5s',
  });

  if (res.status === 200) {
    status200.add(1);
    acceptedSpans.add(SPANS_PER_REQ);
  } else {
    rejectedSpans.add(SPANS_PER_REQ);
    if (res.status === 403) status403.add(1);
    else if (res.status === 429) status429.add(1);
    else statusOther.add(1);
  }
  check(res, { 'otlp status 200': (r) => r.status === 200 });
}
