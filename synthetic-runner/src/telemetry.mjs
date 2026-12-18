import { context, trace, SpanKind, SpanStatusCode } from '@opentelemetry/api';
import { Resource } from '@opentelemetry/resources';
import { SEMRESATTRS_SERVICE_NAME } from '@opentelemetry/semantic-conventions';
import { BasicTracerProvider, SimpleSpanProcessor } from '@opentelemetry/sdk-trace-base';
import { OTLPTraceExporter } from '@opentelemetry/exporter-trace-otlp-http';

export function createSyntheticTelemetry({ endpoint, apiKey } = {}) {
  const targetEndpoint = endpoint || process.env.SYNTHETIC_OTLP_ENDPOINT || '';
  const targetApiKey = apiKey || process.env.SYNTHETIC_OTLP_API_KEY || '';

  let provider = null;
  let exporter = null;
  let lastExportFailed = false;

  if (targetEndpoint && targetApiKey) {
    const rawExporter = new OTLPTraceExporter({
      url: targetEndpoint,
      headers: { 'x-apm-api-key': targetApiKey },
      timeoutMillis: 2500,
    });
    exporter = {
      export(spans, resultCallback) {
        rawExporter.export(spans, (res) => {
          lastExportFailed = res.code !== 0;
          resultCallback(res);
        });
      },
      shutdown: () => rawExporter.shutdown(),
      forceFlush: () => rawExporter.forceFlush?.() ?? Promise.resolve(),
    };
    provider = new BasicTracerProvider({
      resource: new Resource({
        [SEMRESATTRS_SERVICE_NAME]: 'pulsetrace-synthetic-runner',
      }),
      spanProcessors: [new SimpleSpanProcessor(exporter)],
    });
  } else {
    provider = new BasicTracerProvider({
      resource: new Resource({
        [SEMRESATTRS_SERVICE_NAME]: 'pulsetrace-synthetic-runner',
      }),
    });
  }

  const tracer = provider.getTracer('pulsetrace.synthetic.runner', '1.0.0');

  async function withSyntheticTrace(spec, executionId, fn) {
    let targetHost = '';
    try {
      targetHost = new URL(spec.targetUrl).hostname;
    } catch {
      targetHost = 'invalid-url';
    }

    const rootSpan = tracer.startSpan('synthetic.execute', {
      kind: SpanKind.INTERNAL,
      attributes: {
        'pulsetrace.synthetic.monitor_id': String(spec.monitorId || 'ad-hoc'),
        'pulsetrace.synthetic.execution_id': executionId,
        'pulsetrace.synthetic.type': String(spec.monitorType || 'HTTP'),
        'server.address': targetHost,
      },
    });

    const traceId = rootSpan.spanContext().traceId;
    const rootCtx = trace.setSpan(context.active(), rootSpan);

    const childSpanName = spec.monitorType === 'BROWSER' ? 'synthetic.browser' : 'synthetic.http';
    const childSpan = tracer.startSpan(
      childSpanName,
      {
        kind: SpanKind.CLIENT,
        attributes: {
          'pulsetrace.synthetic.monitor_id': String(spec.monitorId || 'ad-hoc'),
          'pulsetrace.synthetic.type': String(spec.monitorType || 'HTTP'),
          'server.address': targetHost,
        },
      },
      rootCtx,
    );

    const childCtx = childSpan.spanContext();
    const traceparent = `00-${childCtx.traceId}-${childCtx.spanId}-01`;

    let result;
    try {
      result = await context.with(trace.setSpan(rootCtx, childSpan), () => fn(traceparent));
      childSpan.setAttribute('pulsetrace.synthetic.status', result.status || 'UNKNOWN');
      childSpan.setAttribute('pulsetrace.synthetic.failure_category', result.failureCategory || 'NONE');
      if (result.httpStatus) {
        childSpan.setAttribute('http.response.status_code', Number(result.httpStatus));
      }
      if (result.status === 'FAIL') {
        childSpan.setStatus({ code: SpanStatusCode.ERROR, message: result.failureCategory || 'FAIL' });
        rootSpan.setStatus({ code: SpanStatusCode.ERROR, message: result.failureCategory || 'FAIL' });
      } else {
        childSpan.setStatus({ code: SpanStatusCode.OK });
        rootSpan.setStatus({ code: SpanStatusCode.OK });
      }
    } catch (err) {
      childSpan.setStatus({ code: SpanStatusCode.ERROR, message: 'EXECUTION_ERROR' });
      rootSpan.setStatus({ code: SpanStatusCode.ERROR, message: 'EXECUTION_ERROR' });
      throw err;
    } finally {
      childSpan.end();
      rootSpan.end();
    }

    let traceExportStatus = exporter ? 'OK' : 'DISABLED';
    if (exporter) {
      try {
        lastExportFailed = false;
        await Promise.race([
          provider.forceFlush(),
          new Promise((_, reject) => setTimeout(() => reject(new Error('OTLP flush timeout')), 1500)),
        ]);
        if (lastExportFailed) {
          traceExportStatus = 'FAILED';
        }
      } catch {
        traceExportStatus = 'FAILED';
      }
    }

    return { ...result, traceId, traceExportStatus };
  }

  return { withSyntheticTrace, shutdown: () => provider.shutdown() };
}
