import { onCLS, onFCP, onINP, onLCP, onTTFB, type Metric } from 'web-vitals';

export interface RumEventPayload {
  eventType: 'web_vital' | 'page_load' | 'js_error' | 'api_request';
  route: string;
  urlPath: string;
  vitalName?: string;
  vitalValue?: number;
  vitalRating?: 'good' | 'needs-improvement' | 'poor';
  ttfbMs?: number;
  fcpMs?: number;
  domLoadMs?: number;
  errorMessage?: string;
  errorStack?: string;
  browserName?: string;
  osName?: string;
  deviceType?: string;
  sessionId?: string;
  traceId?: string;
  spanId?: string;
  timestamp: string;
}

export interface PulseTraceRumConfig {
  appName: string;
  environment?: string;
  apiKey: string;
  endpoint?: string;
  flushIntervalMs?: number;
  maxBatchSize?: number;
  propagateTraceOrigins?: string[];
  enableFetchInstrumentation?: boolean;
}

export interface PulseTraceRumHandle {
  trackPageView: (routeOverride?: string) => void;
  trackError: (err: unknown, routeOverride?: string) => void;
  flush: () => Promise<void>;
  stop: () => void;
  getQueueSize: () => number;
}

const EMAIL_RE = /\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b/gi;
const BEARER_RE = /\bBearer\s+[A-Za-z0-9\-._~+/]+=*/gi;
const JWT_RE = /\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b/g;

export function scrubPii(value: string | undefined | null): string {
  if (!value) return '';
  return value
    .replace(EMAIL_RE, '[REDACTED_EMAIL]')
    .replace(BEARER_RE, 'Bearer [REDACTED_TOKEN]')
    .replace(JWT_RE, '[REDACTED_JWT]');
}

export function sanitizePath(rawPath: string): string {
  if (!rawPath) return '/';
  const withoutQuery = rawPath.split('?')[0].split('#')[0];
  // Collapse numeric / UUID path segments so route cardinality stays bounded
  return withoutQuery
    .replace(/\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?=\/|$)/gi, '/:uuid')
    .replace(/\/\d+(?=\/|$)/g, '/:id');
}

function randomHex(bytes: number): string {
  const arr = new Uint8Array(bytes);
  if (typeof crypto !== 'undefined' && crypto.getRandomValues) {
    crypto.getRandomValues(arr);
  } else {
    for (let i = 0; i < bytes; i++) arr[i] = Math.floor(Math.random() * 256);
  }
  return Array.from(arr, (b) => b.toString(16).padStart(2, '0')).join('');
}

export function buildTraceparent(): { traceparent: string; traceId: string; spanId: string } {
  const traceId = randomHex(16);
  const spanId = randomHex(8);
  return {
    traceparent: `00-${traceId}-${spanId}-01`,
    traceId,
    spanId,
  };
}

function detectBrowser(ua: string): string {
  if (/Edg\//i.test(ua)) return 'Edge';
  if (/Chrome\//i.test(ua) && !/Chromium/i.test(ua)) return 'Chrome';
  if (/Firefox\//i.test(ua)) return 'Firefox';
  if (/Safari\//i.test(ua) && !/Chrome\//i.test(ua)) return 'Safari';
  return 'Other';
}

function detectOs(ua: string): string {
  if (/Mac OS X/i.test(ua)) return 'macOS';
  if (/Windows/i.test(ua)) return 'Windows';
  if (/Linux/i.test(ua)) return 'Linux';
  if (/Android/i.test(ua)) return 'Android';
  if (/iPhone|iPad/i.test(ua)) return 'iOS';
  return 'Other';
}

function detectDevice(ua: string): string {
  if (/Mobi|Android/i.test(ua)) return 'mobile';
  if (/iPad|Tablet/i.test(ua)) return 'tablet';
  return 'desktop';
}

export function initPulseTraceRum(config: PulseTraceRumConfig): PulseTraceRumHandle {
  const endpoint = config.endpoint ?? '/api/v1/rum/ingest';
  const environment = config.environment ?? 'production';
  const flushIntervalMs = config.flushIntervalMs ?? 5000;
  const maxBatchSize = config.maxBatchSize ?? 25;
  const sessionId = randomHex(12);
  const ua = typeof navigator !== 'undefined' ? navigator.userAgent : '';
  const browserName = detectBrowser(ua);
  const osName = detectOs(ua);
  const deviceType = detectDevice(ua);

  let queue: RumEventPayload[] = [];
  let stopped = false;
  let lastTraceId: string | undefined;
  let lastSpanId: string | undefined;

  const enqueue = (event: RumEventPayload) => {
    if (stopped) return;
    queue.push(event);
    if (queue.length >= maxBatchSize) {
      void flush();
    }
  };

  const currentRoute = () =>
    typeof window !== 'undefined' ? sanitizePath(window.location.pathname) : '/';

  const flush = async () => {
    if (queue.length === 0) return;
    const batch = queue.splice(0, maxBatchSize);
    const body = JSON.stringify({
      appName: config.appName,
      environment,
      events: batch,
    });

    try {
      const fetchFn = originalFetch ?? globalThis.fetch;
      if (!fetchFn) return;
      await fetchFn(endpoint, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-APM-API-Key': config.apiKey,
        },
        body,
        keepalive: true,
      });
    } catch {
      // Drop silently on transport failure so RUM never breaks user flows
    }
  };

  const reportVital = (metric: Metric) => {
    enqueue({
      eventType: 'web_vital',
      route: currentRoute(),
      urlPath: currentRoute(),
      vitalName: metric.name,
      vitalValue: Number(metric.value.toFixed(4)),
      vitalRating: metric.rating,
      browserName,
      osName,
      deviceType,
      sessionId,
      traceId: lastTraceId,
      spanId: lastSpanId,
      timestamp: new Date().toISOString(),
    });
  };

  const trackPageView = (routeOverride?: string) => {
    const route = sanitizePath(routeOverride ?? currentRoute());
    let ttfbMs: number | undefined;
    let domLoadMs: number | undefined;
    if (typeof performance !== 'undefined' && performance.getEntriesByType) {
      const navEntries = performance.getEntriesByType('navigation') as PerformanceNavigationTiming[];
      if (navEntries && navEntries.length > 0) {
        const nav = navEntries[0];
        if (nav.responseStart > 0) ttfbMs = Number(nav.responseStart.toFixed(2));
        if (nav.domContentLoadedEventEnd > 0) domLoadMs = Number(nav.domContentLoadedEventEnd.toFixed(2));
      }
    }
    enqueue({
      eventType: 'page_load',
      route,
      urlPath: route,
      ttfbMs,
      domLoadMs,
      browserName,
      osName,
      deviceType,
      sessionId,
      traceId: lastTraceId,
      spanId: lastSpanId,
      timestamp: new Date().toISOString(),
    });
  };

  const trackError = (err: unknown, routeOverride?: string) => {
    const route = sanitizePath(routeOverride ?? currentRoute());
    const rawMsg = err instanceof Error ? err.message : String(err ?? 'Unknown error');
    const rawStack = err instanceof Error ? err.stack ?? '' : '';
    enqueue({
      eventType: 'js_error',
      route,
      urlPath: route,
      errorMessage: scrubPii(rawMsg).slice(0, 500),
      errorStack: scrubPii(rawStack).slice(0, 2000),
      browserName,
      osName,
      deviceType,
      sessionId,
      traceId: lastTraceId,
      spanId: lastSpanId,
      timestamp: new Date().toISOString(),
    });
  };

  // Register Core Web Vitals listeners
  try {
    onLCP(reportVital);
    onINP(reportVital);
    onCLS(reportVital);
    onFCP(reportVital);
    onTTFB(reportVital);
  } catch {
    // Ignore in non-browser test environments lacking PerformanceObserver
  }

  // Instrument fetch with W3C traceparent for backend trace correlation
  const originalFetch = typeof globalThis.fetch === 'function' ? globalThis.fetch.bind(globalThis) : undefined;
  const shouldPropagate = (input: RequestInfo | URL): boolean => {
    if (typeof window === 'undefined') return false;
    const rawUrl = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    if (rawUrl.includes(endpoint)) return false;
    try {
      const target = new URL(rawUrl, window.location.origin);
      if (target.origin === window.location.origin) return true;
      return (config.propagateTraceOrigins ?? []).some((origin) => target.origin === origin);
    } catch {
      return false;
    }
  };

  if (config.enableFetchInstrumentation !== false && originalFetch && typeof window !== 'undefined') {
    globalThis.fetch = (input: RequestInfo | URL, init?: RequestInit) => {
      if (!shouldPropagate(input)) {
        return originalFetch(input, init);
      }
      const headers = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined));
      if (!headers.has('traceparent')) {
        const tp = buildTraceparent();
        headers.set('traceparent', tp.traceparent);
        lastTraceId = tp.traceId;
        lastSpanId = tp.spanId;
      }
      return originalFetch(input, { ...init, headers });
    };
  }

  const onWindowError = (event: ErrorEvent) => {
    trackError(event.error ?? event.message);
  };
  const onUnhandledRejection = (event: PromiseRejectionEvent) => {
    trackError(event.reason);
  };
  const onVisibilityChange = () => {
    if (document.visibilityState === 'hidden') {
      void flush();
    }
  };

  if (typeof window !== 'undefined') {
    window.addEventListener('error', onWindowError);
    window.addEventListener('unhandledrejection', onUnhandledRejection);
    document.addEventListener('visibilitychange', onVisibilityChange);
  }

  const timer = setInterval(() => {
    void flush();
  }, flushIntervalMs);

  const stop = () => {
    stopped = true;
    clearInterval(timer);
    if (typeof window !== 'undefined') {
      window.removeEventListener('error', onWindowError);
      window.removeEventListener('unhandledrejection', onUnhandledRejection);
      document.removeEventListener('visibilitychange', onVisibilityChange);
    }
    if (originalFetch && typeof globalThis.fetch === 'function') {
      globalThis.fetch = originalFetch;
    }
  };

  return {
    trackPageView,
    trackError,
    flush,
    stop,
    getQueueSize: () => queue.length,
  };
}
