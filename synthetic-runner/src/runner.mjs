import http from 'node:http';
import crypto from 'node:crypto';
import { chromium } from 'playwright';
import {
  parseAllowlist,
  validateTargetUrl,
  validateWebSocketUrl,
  pinnedHttpRequest,
} from './ssrf.mjs';
import { createSyntheticTelemetry } from './telemetry.mjs';

const PORT = Number(process.env.RUNNER_PORT || 8090);
const RUNNER_TOKEN = process.env.RUNNER_TOKEN || 'pulsetrace-dev-runner-token';
const MAX_CONCURRENCY = Math.max(1, Math.min(4, Number(process.env.MAX_CONCURRENCY || 2)));
const DEV_ALLOWLIST = parseAllowlist(process.env.SYNTHETIC_DEV_ALLOWLIST || '');

const telemetry = createSyntheticTelemetry();
let activeRuns = 0;

function readJson(req, maxBytes = 65536) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (c) => {
      size += c.length;
      if (size > maxBytes) {
        reject(new Error('Payload too large'));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => {
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}'));
      } catch {
        reject(new Error('Invalid JSON'));
      }
    });
    req.on('error', reject);
  });
}

function getJsonPath(obj, dotPath) {
  if (!dotPath || typeof dotPath !== 'string') return undefined;
  const parts = dotPath.replace(/^\$\./, '').split('.');
  let cur = obj;
  for (const p of parts) {
    if (cur === null || cur === undefined || typeof cur !== 'object') return undefined;
    cur = cur[p];
  }
  return cur;
}

async function runHttpCheck(spec, traceparent) {
  const timeoutMs = Math.max(1000, Math.min(30000, Number(spec.timeoutMs || 10000)));
  const assertions = spec.assertions || {};
  const maxRedirects = 5;
  let currentUrl = spec.targetUrl;
  const start = performance.now();
  let resp = null;
  let hops = 0;

  while (hops <= maxRedirects) {
    const validated = await validateTargetUrl(currentUrl, DEV_ALLOWLIST);
    const headers = {
      ...(spec.headers || {}),
      traceparent,
      'x-pulsetrace-synthetic': 'true',
    };
    resp = await pinnedHttpRequest(validated, {
      method: spec.httpMethod || 'GET',
      headers,
      body: spec.httpMethod === 'POST' && spec.requestBody ? spec.requestBody : undefined,
      timeoutMs,
    });

    const loc = resp.headers?.location;
    if (resp.status >= 300 && resp.status < 400 && loc) {
      hops += 1;
      if (hops > maxRedirects) {
        throw new Error('Too many redirects');
      }
      currentUrl = new URL(Array.isArray(loc) ? loc[0] : loc, currentUrl).toString();
      continue;
    }
    break;
  }

  const latencyMs = Math.round((performance.now() - start) * 100) / 100;
  const bodyText = resp.bodyText || '';
  const diagnostics = [];

  const expectedStatus = assertions.expectedStatus ?? 200;
  if (resp.status !== Number(expectedStatus)) {
    diagnostics.push({ step: 'status', passed: false, message: `Expected HTTP ${expectedStatus}, got ${resp.status}` });
    return { status: 'FAIL', failureCategory: 'ASSERTION_STATUS', latencyMs, httpStatus: resp.status, diagnostics, consoleErrors: [] };
  }
  diagnostics.push({ step: 'status', passed: true, message: `HTTP ${resp.status}` });

  if (assertions.maxLatencyMs && latencyMs > Number(assertions.maxLatencyMs)) {
    diagnostics.push({ step: 'latency', passed: false, message: `Latency ${latencyMs}ms > ${assertions.maxLatencyMs}ms` });
    return { status: 'FAIL', failureCategory: 'ASSERTION_LATENCY', latencyMs, httpStatus: resp.status, diagnostics, consoleErrors: [] };
  }

  if (assertions.headerContains && typeof assertions.headerContains === 'object') {
    for (const [k, expectedVal] of Object.entries(assertions.headerContains)) {
      const raw = resp.headers?.[k.toLowerCase()];
      const actual = Array.isArray(raw) ? raw.join(', ') : (raw || '');
      if (!actual.toLowerCase().includes(String(expectedVal).toLowerCase())) {
        diagnostics.push({ step: `header:${k}`, passed: false, message: `Header ${k} missing "${expectedVal}"` });
        return { status: 'FAIL', failureCategory: 'ASSERTION_HEADER', latencyMs, httpStatus: resp.status, diagnostics, consoleErrors: [] };
      }
    }
  }

  if (assertions.jsonPath && assertions.jsonExpected !== undefined) {
    let parsedJson;
    try {
      parsedJson = JSON.parse(bodyText);
    } catch {
      diagnostics.push({ step: 'jsonPath', passed: false, message: 'Response body is not valid JSON' });
      return { status: 'FAIL', failureCategory: 'ASSERTION_BODY', latencyMs, httpStatus: resp.status, diagnostics, consoleErrors: [] };
    }
    const actualVal = getJsonPath(parsedJson, String(assertions.jsonPath));
    if (String(actualVal) !== String(assertions.jsonExpected)) {
      diagnostics.push({ step: 'jsonPath', passed: false, message: `${assertions.jsonPath} expected "${assertions.jsonExpected}", got "${actualVal}"` });
      return { status: 'FAIL', failureCategory: 'ASSERTION_BODY', latencyMs, httpStatus: resp.status, diagnostics, consoleErrors: [] };
    }
    diagnostics.push({ step: 'jsonPath', passed: true, message: `${assertions.jsonPath}=${actualVal}` });
  }

  return { status: 'PASS', failureCategory: 'NONE', latencyMs, httpStatus: resp.status, diagnostics, consoleErrors: [] };
}

async function runBrowserCheck(spec, traceparent) {
  const timeoutMs = Math.max(2000, Math.min(30000, Number(spec.timeoutMs || 15000)));
  const assertions = spec.assertions || {};
  await validateTargetUrl(spec.targetUrl, DEV_ALLOWLIST);

  const browser = await chromium.launch({
    headless: true,
    args: ['--no-sandbox', '--disable-dev-shm-usage'],
  });
  const start = performance.now();
  const consoleErrors = [];
  const diagnostics = [];
  let httpStatus = 0;

  try {
    const context = await browser.newContext({
      extraHTTPHeaders: {
        traceparent,
        'x-pulsetrace-synthetic': 'true',
      },
    });
    const page = await context.newPage();
    page.setDefaultTimeout(timeoutMs);

    page.on('console', (msg) => {
      if (msg.type() === 'error') {
        consoleErrors.push(msg.text().slice(0, 300));
      }
    });
    page.on('pageerror', (err) => {
      consoleErrors.push(String(err.message || err).slice(0, 300));
    });

    // Enforce SSRF validation on HTTP(S) navigation, redirects, fetch/XHR, frames, and subresources
    await page.route('**/*', async (route) => {
      const reqUrl = route.request().url();
      if (reqUrl.startsWith('data:') || reqUrl.startsWith('blob:') || reqUrl === 'about:blank') {
        await route.continue();
        return;
      }
      try {
        await validateTargetUrl(reqUrl, DEV_ALLOWLIST);
        await route.continue();
      } catch (err) {
        diagnostics.push({ step: 'ssrf-subresource-block', passed: false, message: `${reqUrl}: ${err.message}` });
        await route.abort('blockedbyclient');
      }
    });

    // Enforce SSRF validation on WebSocket upgrades (ws:// / wss://)
    await page.routeWebSocket('**/*', async (ws) => {
      const wsUrl = ws.url();
      try {
        await validateWebSocketUrl(wsUrl, DEV_ALLOWLIST);
        const serverWs = ws.connectToServer();
        ws.onMessage((msg) => serverWs.send(msg));
        serverWs.onMessage((msg) => ws.send(msg));
      } catch (err) {
        diagnostics.push({ step: 'ssrf-websocket-block', passed: false, message: `${wsUrl}: ${err.message}` });
        await ws.close({ code: 1008, reason: 'Blocked by SSRF policy' });
      }
    });

    const response = await page.goto(spec.targetUrl, { waitUntil: 'domcontentloaded', timeout: timeoutMs });
    httpStatus = response ? response.status() : 0;
    diagnostics.push({ step: 'navigate', passed: true, message: `Navigated (${httpStatus})` });

    if (assertions.expectedUrlContains && !page.url().includes(String(assertions.expectedUrlContains))) {
      const latencyMs = Math.round((performance.now() - start) * 100) / 100;
      diagnostics.push({ step: 'url', passed: false, message: `URL "${page.url()}" missing "${assertions.expectedUrlContains}"` });
      return { status: 'FAIL', failureCategory: 'ASSERTION_URL', latencyMs, httpStatus, diagnostics, consoleErrors };
    }

    if (assertions.expectedSelector) {
      await page.waitForSelector(String(assertions.expectedSelector), { state: 'visible', timeout: Math.min(timeoutMs, 8000) });
      diagnostics.push({ step: 'selector', passed: true, message: `Visible: ${assertions.expectedSelector}` });
    }

    if (assertions.expectedText) {
      const text = await page.textContent('body');
      if (!text || !text.includes(String(assertions.expectedText))) {
        const latencyMs = Math.round((performance.now() - start) * 100) / 100;
        diagnostics.push({ step: 'text', passed: false, message: `Body text missing "${assertions.expectedText}"` });
        return { status: 'FAIL', failureCategory: 'ASSERTION_TEXT', latencyMs, httpStatus, diagnostics, consoleErrors };
      }
      diagnostics.push({ step: 'text', passed: true, message: `Matched text: ${assertions.expectedText}` });
    }

    const latencyMs = Math.round((performance.now() - start) * 100) / 100;
    return { status: 'PASS', failureCategory: 'NONE', latencyMs, httpStatus, diagnostics, consoleErrors };
  } catch (err) {
    const latencyMs = Math.round((performance.now() - start) * 100) / 100;
    diagnostics.push({ step: 'browser', passed: false, message: String(err.message || err).slice(0, 300) });
    return { status: 'FAIL', failureCategory: 'BROWSER_ERROR', latencyMs, httpStatus, diagnostics, consoleErrors };
  } finally {
    await browser.close();
  }
}

const server = http.createServer(async (req, res) => {
  if (req.method === 'GET' && req.url === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ status: 'UP', activeRuns, maxConcurrency: MAX_CONCURRENCY }));
    return;
  }

  if (req.method === 'POST' && req.url === '/execute') {
    const token = req.headers['x-pulsetrace-runner-token'];
    if (token !== RUNNER_TOKEN) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: 'UNAUTHORIZED' }));
      return;
    }
    if (activeRuns >= MAX_CONCURRENCY) {
      res.writeHead(429, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: 'RUNNER_BUSY' }));
      return;
    }
    activeRuns += 1;
    const executionId = crypto.randomUUID();
    try {
      const spec = await readJson(req);
      const outcome = await telemetry.withSyntheticTrace(spec, executionId, async (traceparent) => {
        try {
          return spec.monitorType === 'BROWSER'
            ? await runBrowserCheck(spec, traceparent)
            : await runHttpCheck(spec, traceparent);
        } catch (err) {
          return {
            status: 'FAIL',
            failureCategory: 'SSRF_OR_NETWORK',
            latencyMs: 0,
            httpStatus: 0,
            diagnostics: [{ step: 'validate', passed: false, message: String(err.message || err).slice(0, 300) }],
            consoleErrors: [],
          };
        }
      });
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(outcome));
    } catch (err) {
      res.writeHead(400, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: String(err.message || err) }));
    } finally {
      activeRuns -= 1;
    }
    return;
  }

  res.writeHead(404);
  res.end();
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`pulsetrace-synthetic-runner listening on :${PORT}`);
});

process.on('SIGTERM', () => {
  Promise.resolve(telemetry.shutdown()).finally(() => {
    server.close(() => process.exit(0));
  });
});
