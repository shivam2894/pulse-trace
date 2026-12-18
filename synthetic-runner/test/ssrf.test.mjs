import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import {
  isForbiddenIp,
  parseAllowlist,
  validateTargetUrl,
  validateWebSocketUrl,
  pinnedHttpRequest,
} from '../src/ssrf.mjs';
import { createSyntheticTelemetry } from '../src/telemetry.mjs';

test('blocks loopback, private, link-local, metadata, and IPv4-mapped IPv6', () => {
  assert.equal(isForbiddenIp('127.0.0.1'), true);
  assert.equal(isForbiddenIp('10.0.0.5'), true);
  assert.equal(isForbiddenIp('172.16.1.1'), true);
  assert.equal(isForbiddenIp('192.168.1.1'), true);
  assert.equal(isForbiddenIp('169.254.169.254'), true);
  assert.equal(isForbiddenIp('::1'), true);
  assert.equal(isForbiddenIp('fc00::1'), true);
  assert.equal(isForbiddenIp('fe80::1'), true);
  assert.equal(isForbiddenIp('::ffff:127.0.0.1'), true);
  assert.equal(isForbiddenIp('::ffff:7f00:1'), true);
  assert.equal(isForbiddenIp('93.184.216.34'), false);
});

test('validateTargetUrl blocks mixed public/private DNS and metadata hostnames', async () => {
  await assert.rejects(() => validateTargetUrl('http://127.0.0.1:8080/health'));
  await assert.rejects(() => validateTargetUrl('http://169.254.169.254/latest/meta-data/'));
  await assert.rejects(() => validateTargetUrl('http://user:pass@93.184.216.34/'));
  await assert.rejects(() =>
    validateTargetUrl('https://mixed.example.com', new Set(), async () => [
      { address: '93.184.216.34', family: 4 },
      { address: '10.0.0.8', family: 4 },
    ]),
  );

  const ok = await validateTargetUrl('https://public.example.com/status', new Set(), async () => [
    { address: '93.184.216.34', family: 4 },
  ]);
  assert.equal(ok.resolvedAddress, '93.184.216.34');
  assert.equal(ok.resolvedFamily, 4);
});

test('validateWebSocketUrl blocks internal/loopback/metadata WebSocket targets', async () => {
  await assert.rejects(() => validateWebSocketUrl('ws://127.0.0.1:8080/ws'));
  await assert.rejects(() => validateWebSocketUrl('wss://169.254.169.254/ws'));
  await assert.rejects(() => validateWebSocketUrl('wss://[::ffff:10.0.0.1]/ws'));
  await assert.rejects(() => validateWebSocketUrl('http://93.184.216.34/not-ws'));

  const ok = await validateWebSocketUrl('wss://ws.example.com/stream', new Set(), async () => [
    { address: '93.184.216.34', family: 4 },
  ]);
  assert.equal(ok.resolvedAddress, '93.184.216.34');
});

test('pinnedHttpRequest uses validated IP directly (prevents DNS rebinding TOCTOU)', async () => {
  const server = http.createServer((req, res) => {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ host: req.headers.host, ok: true }));
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();

  try {
    // Even for an allowlisted or pinned IP, pinnedHttpRequest connects to resolvedAddress
    const validated = {
      parsed: new URL(`http://rebind.example.test:${port}/check`),
      hostname: 'rebind.example.test',
      resolvedAddress: '127.0.0.1',
      resolvedFamily: 4,
      isAllowlisted: false,
    };
    const resp = await pinnedHttpRequest(validated, { method: 'GET', timeoutMs: 3000 });
    assert.equal(resp.status, 200);
    assert.match(resp.bodyText, /rebind\.example\.test/);
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});

test('synthetic telemetry exports OTLP root+child span with matching traceId and survives Collector failure', async () => {
  const received = [];
  const collector = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      received.push({ headers: req.headers, bytes: Buffer.concat(chunks).length });
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end('{}');
    });
  });
  await new Promise((resolve) => collector.listen(0, '127.0.0.1', resolve));
  const { port } = collector.address();

  const tel = createSyntheticTelemetry({
    endpoint: `http://127.0.0.1:${port}/v1/traces`,
    apiKey: 'pt_synth_test_key',
  });

  try {
    let capturedTraceparent = '';
    const out = await tel.withSyntheticTrace(
      { monitorId: 'mon-1', monitorType: 'HTTP', targetUrl: 'https://example.com/health' },
      'exec-1',
      async (tp) => {
        capturedTraceparent = tp;
        return { status: 'PASS', failureCategory: 'NONE', httpStatus: 200, latencyMs: 12, diagnostics: [], consoleErrors: [] };
      },
    );

    assert.match(capturedTraceparent, /^00-[0-9a-f]{32}-[0-9a-f]{16}-01$/);
    assert.equal(capturedTraceparent.split('-')[1], out.traceId);
    assert.equal(out.traceExportStatus, 'OK');
    assert.equal(received.length, 2); // child span + root span exported via OTLP HTTP
    assert.equal(received[0].headers['x-apm-api-key'], 'pt_synth_test_key');
  } finally {
    await tel.shutdown();
    await new Promise((resolve) => collector.close(resolve));
  }

  // Collector unavailable -> synthetic check PASS result still preserved!
  const brokenTel = createSyntheticTelemetry({
    endpoint: 'http://127.0.0.1:1/v1/traces',
    apiKey: 'pt_synth_test_key',
  });
  const out2 = await brokenTel.withSyntheticTrace(
    { monitorId: 'mon-2', monitorType: 'HTTP', targetUrl: 'https://example.com/health' },
    'exec-2',
    async () => ({ status: 'PASS', failureCategory: 'NONE', httpStatus: 200, latencyMs: 5, diagnostics: [], consoleErrors: [] }),
  );
  assert.equal(out2.status, 'PASS');
  assert.equal(out2.traceExportStatus, 'FAILED');
  await brokenTel.shutdown();
});
