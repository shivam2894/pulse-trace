import http from 'k6/http';
import { check, sleep } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://host.docker.internal:8080/api/v1';
const USERNAME = __ENV.APM_ADMIN_USERNAME || 'admin';
const PASSWORD = __ENV.APM_ADMIN_PASSWORD || '';

export const options = {
  vus: Number(__ENV.K6_VUS || 5),
  duration: __ENV.K6_DURATION || '10s',
  thresholds: {
    http_req_failed: ['rate<0.05'],
  },
};

export function setup() {
  if (!PASSWORD) {
    throw new Error('APM_ADMIN_PASSWORD environment variable is required');
  }
  const loginRes = http.post(
    `${BASE_URL}/auth/login`,
    JSON.stringify({ username: USERNAME, password: PASSWORD }),
    { headers: { 'Content-Type': 'application/json' } },
  );
  if (loginRes.status !== 200) {
    throw new Error(`Login failed with status ${loginRes.status}`);
  }
  const cookies = {};
  for (const [name, list] of Object.entries(loginRes.cookies)) {
    if (list && list.length > 0) {
      cookies[name] = list[0].value;
    }
  }
  return { cookies };
}

export default function (data) {
  const params = { cookies: data.cookies, timeout: '5s' };
  const endpoints = [
    `${BASE_URL}/applications`,
    `${BASE_URL}/telemetry/services`,
    `${BASE_URL}/telemetry/traces?limit=20`,
    `${BASE_URL}/audit?page=0&size=20`,
    `${BASE_URL}/users`,
  ];
  for (const url of endpoints) {
    const res = http.get(url, params);
    check(res, { 'status is 200': (r) => r.status === 200 });
  }
  sleep(0.2);
}
