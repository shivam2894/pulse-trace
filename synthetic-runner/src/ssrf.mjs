import dns from 'node:dns/promises';
import http from 'node:http';
import https from 'node:https';
import net from 'node:net';

const BLOCKED_HOSTNAMES = new Set([
  'localhost',
  'metadata.google.internal',
  'metadata',
  'instance-data',
]);

export function parseAllowlist(raw) {
  if (!raw || typeof raw !== 'string') return new Set();
  return new Set(
    raw
      .split(',')
      .map((s) => s.trim().toLowerCase())
      .filter((s) => s && s !== '*' && !s.includes('*')),
  );
}

export function isForbiddenIp(rawIp) {
  if (!rawIp) return true;
  let ip = rawIp.trim().toLowerCase();
  const zoneIdx = ip.indexOf('%');
  if (zoneIdx >= 0) ip = ip.slice(0, zoneIdx);

  // Unwrap IPv4-mapped IPv6 (e.g. ::ffff:127.0.0.1 or ::ffff:7f00:1)
  if (ip.startsWith('::ffff:')) {
    const tail = ip.slice(7);
    if (net.isIPv4(tail)) {
      ip = tail;
    } else if (/^[0-9a-f]{1,4}:[0-9a-f]{1,4}$/i.test(tail)) {
      const [hi, lo] = tail.split(':').map((h) => parseInt(h, 16));
      ip = `${(hi >> 8) & 0xff}.${hi & 0xff}.${(lo >> 8) & 0xff}.${lo & 0xff}`;
    }
  }

  if (net.isIPv4(ip)) {
    const parts = ip.split('.').map(Number);
    if (parts.length !== 4 || parts.some((n) => Number.isNaN(n) || n < 0 || n > 255)) return true;
    const [a, b] = parts;
    if (a === 0) return true;
    if (a === 10) return true;
    if (a === 100 && b >= 64 && b <= 127) return true;
    if (a === 127) return true;
    if (a === 169 && b === 254) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    if (a >= 224) return true;
    return false;
  }

  if (net.isIPv6(ip)) {
    if (ip === '::' || ip === '::1') return true;
    if (ip.startsWith('fe80:') || ip.startsWith('fe9') || ip.startsWith('fea') || ip.startsWith('feb')) return true;
    if (ip.startsWith('fc') || ip.startsWith('fd')) return true;
    if (ip.startsWith('ff')) return true;
    return false;
  }

  return true;
}

export async function validateTargetUrl(rawUrl, devAllowlist = new Set(), lookupFn = dns.lookup) {
  let parsed;
  try {
    parsed = new URL(rawUrl);
  } catch {
    throw new Error('Invalid target URL');
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new Error(`Forbidden URL scheme: ${parsed.protocol}`);
  }
  if (parsed.username || parsed.password) {
    throw new Error('Embedded URL credentials are forbidden');
  }

  const hostname = parsed.hostname.replace(/^\[|\]$/g, '').toLowerCase();
  const port = parsed.port || (parsed.protocol === 'https:' ? '443' : '80');
  const hostPort = `${hostname}:${port}`;

  if (devAllowlist.size > 0 && (devAllowlist.has(hostPort) || devAllowlist.has(hostname))) {
    return { parsed, hostname, resolvedAddress: null, resolvedFamily: 0, isAllowlisted: true };
  }

  if (BLOCKED_HOSTNAMES.has(hostname) || hostname.endsWith('.internal') || hostname.endsWith('.local')) {
    throw new Error(`Forbidden internal hostname: ${hostname}`);
  }

  const ipVer = net.isIP(hostname);
  if (ipVer) {
    if (isForbiddenIp(hostname)) {
      throw new Error(`Forbidden IP address: ${hostname}`);
    }
    return { parsed, hostname, resolvedAddress: hostname, resolvedFamily: ipVer, isAllowlisted: false };
  }

  let addresses;
  try {
    addresses = await lookupFn(hostname, { all: true });
  } catch {
    throw new Error(`Unable to resolve hostname: ${hostname}`);
  }
  if (!addresses || addresses.length === 0) {
    throw new Error(`No DNS addresses resolved for: ${hostname}`);
  }
  for (const addr of addresses) {
    if (isForbiddenIp(addr.address)) {
      throw new Error(`Resolved IP ${addr.address} for ${hostname} is forbidden`);
    }
  }
  const primary = addresses[0];
  return {
    parsed,
    hostname,
    resolvedAddress: primary.address,
    resolvedFamily: primary.family || (net.isIPv6(primary.address) ? 6 : 4),
    isAllowlisted: false,
  };
}

export async function validateWebSocketUrl(rawUrl, devAllowlist = new Set(), lookupFn = dns.lookup) {
  let parsed;
  try {
    parsed = new URL(rawUrl);
  } catch {
    throw new Error('Invalid WebSocket URL');
  }
  if (parsed.protocol !== 'ws:' && parsed.protocol !== 'wss:') {
    throw new Error(`Forbidden WebSocket scheme: ${parsed.protocol}`);
  }
  const httpEquivalent = (parsed.protocol === 'wss:' ? 'https://' : 'http://')
    + parsed.host + parsed.pathname + parsed.search;
  return validateTargetUrl(httpEquivalent, devAllowlist, lookupFn);
}

/**
 * Executes an HTTP/HTTPS request pinning the validated IP address directly to the socket lookup,
 * preventing DNS rebinding TOCTOU between validation and TCP connect.
 */
export function pinnedHttpRequest(validated, { method = 'GET', headers = {}, body = undefined, timeoutMs = 10000 }) {
  return new Promise((resolve, reject) => {
    const { parsed, resolvedAddress, resolvedFamily, isAllowlisted } = validated;
    const isHttps = parsed.protocol === 'https:';
    const mod = isHttps ? https : http;

    const customLookup = !isAllowlisted && resolvedAddress
      ? (_hostname, opts, cb) => {
          if (typeof opts === 'function') {
            return opts(null, resolvedAddress, resolvedFamily);
          }
          if (opts && opts.all) {
            return cb(null, [{ address: resolvedAddress, family: resolvedFamily }]);
          }
          return cb(null, resolvedAddress, resolvedFamily);
        }
      : undefined;

    const req = mod.request(
      parsed,
      {
        method,
        headers,
        timeout: timeoutMs,
        ...(customLookup ? { lookup: customLookup } : {}),
      },
      (res) => {
        const chunks = [];
        let bytes = 0;
        const maxBody = 1024 * 1024;
        res.on('data', (chunk) => {
          bytes += chunk.length;
          if (bytes <= maxBody) chunks.push(chunk);
        });
        res.on('end', () => {
          resolve({
            status: res.statusCode || 0,
            headers: res.headers,
            bodyText: Buffer.concat(chunks).toString('utf8'),
          });
        });
      },
    );

    req.on('timeout', () => {
      req.destroy(new Error('Request timed out'));
    });
    req.on('error', reject);
    if (body) {
      req.write(body);
    }
    req.end();
  });
}
