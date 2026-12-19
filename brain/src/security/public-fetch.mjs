/**
 * Bounded HTTP(S) fetch for user-supplied URLs.
 *
 * This deliberately uses node:http/node:https instead of global fetch: the
 * lookup callback pins every connection to addresses validated immediately
 * before connect. Global fetch does not expose a portable way to do that.
 * Credentials are never forwarded by this helper; trusted provider clients
 * should use their own fixed-endpoint authentication code.
 */
import http from "node:http";
import https from "node:https";
import { promises as dns } from "node:dns";
import { BlockList, isIP } from "node:net";

export const DEFAULT_FETCH_TIMEOUT_MS = 10_000;
export const DEFAULT_FETCH_MAX_BYTES = 1_000_000;
export const DEFAULT_FETCH_MAX_REDIRECTS = 3;
export const DEFAULT_FETCH_MAX_REQUEST_BYTES = 64_000;

const IPV4_DENY = Object.freeze([
  ["0.0.0.0", 8],       // "this" network
  ["10.0.0.0", 8],      // private
  ["100.64.0.0", 10],   // carrier-grade NAT
  ["127.0.0.0", 8],     // loopback
  ["169.254.0.0", 16],  // link-local / cloud metadata
  ["172.16.0.0", 12],   // private
  ["192.0.0.0", 24],    // IETF protocol assignments
  ["192.0.2.0", 24],    // documentation
  ["192.88.99.0", 24],  // deprecated relay
  ["192.168.0.0", 16],  // private
  ["198.18.0.0", 15],   // benchmarking
  ["198.51.100.0", 24], // documentation
  ["203.0.113.0", 24],  // documentation
  ["224.0.0.0", 4],     // multicast
  ["240.0.0.0", 4]      // reserved / broadcast
]);

const IPV6_DENY = Object.freeze([
  ["::", 128],          // unspecified
  ["::1", 128],         // loopback
  ["::", 96],           // deprecated IPv4-compatible addresses
  ["::ffff:0:0", 96],   // IPv4-mapped; conservatively deny the whole form
  ["64:ff9b::", 96],    // NAT64 well-known prefix
  ["64:ff9b:1::", 48],  // local-use NAT64
  ["100::", 64],        // discard-only
  ["2001::", 23],       // IETF protocol assignments
  ["2001:db8::", 32],   // documentation
  ["2002::", 16],       // 6to4 can embed a private IPv4 address
  ["3fff::", 20],       // documentation
  ["5f00::", 16],       // segment routing / special purpose
  ["fc00::", 7],        // unique local
  ["fe80::", 10],       // link-local
  ["fec0::", 10],       // deprecated site-local
  ["ff00::", 8]         // multicast
]);

// Keep families separate. Node's BlockList treats an IPv4-mapped IPv6
// subnet as matching IPv4 checks too; combining both lists would deny every
// public IPv4 address when the mapped-IPv6 rule is present.
const IPV4_DENY_LIST = new BlockList();
const IPV6_DENY_LIST = new BlockList();
for (const [network, prefix] of IPV4_DENY) IPV4_DENY_LIST.addSubnet(network, prefix, "ipv4");
for (const [network, prefix] of IPV6_DENY) IPV6_DENY_LIST.addSubnet(network, prefix, "ipv6");

const BLOCKED_HOSTNAMES = new Set([
  "localhost",
  "localhost.localdomain",
  "metadata.google.internal",
  "metadata.azure.internal",
  "instance-data",
  "kubernetes.default.svc"
]);

const SENSITIVE_HEADERS = new Set([
  "authorization",
  "proxy-authorization",
  "cookie",
  "cookie2",
  "x-api-key",
  "api-key",
  "x-auth-token",
  "x-access-token"
]);
const HOP_BY_HOP_HEADERS = new Set([
  "host",
  "content-length",
  "connection",
  "keep-alive",
  "proxy-connection",
  "transfer-encoding",
  "upgrade",
  "te",
  "trailer"
]);

export class PublicFetchError extends Error {
  constructor(code, message, status = 400) {
    super(message);
    this.name = "PublicFetchError";
    this.code = code;
    this.status = status;
  }
}

function fail(code, message, status = 400) {
  throw new PublicFetchError(code, message, status);
}

function cleanHostname(value) {
  return String(value || "").trim().toLowerCase().replace(/^\[|\]$/g, "").replace(/\.$/, "");
}

function addressFamily(address) {
  const version = isIP(address);
  return version === 4 ? "ipv4" : version === 6 ? "ipv6" : null;
}

export function isPublicIpAddress(value) {
  const address = cleanHostname(value);
  if (!address || address.includes("%")) return false;
  const family = addressFamily(address);
  if (!family) return false;
  const denyList = family === "ipv4" ? IPV4_DENY_LIST : IPV6_DENY_LIST;
  return !denyList.check(address, family);
}

export function isPublicHostname(value) {
  const hostname = cleanHostname(value);
  if (!hostname || hostname.length > 253 || hostname.includes("..")) return false;
  if (BLOCKED_HOSTNAMES.has(hostname)) return false;
  if (hostname.endsWith(".localhost") || hostname.endsWith(".local") || hostname.endsWith(".internal")) return false;
  if (isIP(hostname)) return isPublicIpAddress(hostname);
  return true;
}

/** Synchronous URL validation only; DNS is checked by fetchPublic. */
export function validatePublicUrl(rawUrl, { requireHttps = false } = {}) {
  let url;
  try {
    url = new URL(String(rawUrl || ""));
  } catch {
    fail("INVALID_URL", "Enter a valid public HTTP(S) URL.");
  }
  if (!['http:', 'https:'].includes(url.protocol) || (requireHttps && url.protocol !== "https:")) {
    fail("INVALID_PROTOCOL", requireHttps ? "HTTPS is required." : "Only public HTTP(S) URLs are allowed.");
  }
  if (url.username || url.password) fail("CREDENTIALS_IN_URL", "URLs containing credentials are not allowed.");
  const hostname = cleanHostname(url.hostname);
  if (!isPublicHostname(hostname)) fail("PRIVATE_DESTINATION", "Private, local, metadata, and special-use destinations are blocked.", 403);
  if (isIP(hostname) && !isPublicIpAddress(hostname)) fail("PRIVATE_DESTINATION", "Private, local, metadata, and special-use destinations are blocked.", 403);
  url.hash = "";
  return { url, hostname };
}

export function isSafePublicUrl(rawUrl, options = {}) {
  try {
    validatePublicUrl(rawUrl, options);
    return true;
  } catch {
    return false;
  }
}

async function defaultLookup(hostname) {
  return dns.lookup(hostname, { all: true, verbatim: true });
}

/** Resolve and reject the whole answer if even one address is non-public. */
export async function resolvePublicAddresses(hostname, lookup = defaultLookup) {
  const clean = cleanHostname(hostname);
  if (!isPublicHostname(clean)) fail("PRIVATE_DESTINATION", "This destination is not allowed.", 403);
  if (isIP(clean)) {
    if (!isPublicIpAddress(clean)) fail("PRIVATE_DESTINATION", "This IP address is not allowed.", 403);
    return [{ address: clean, family: isIP(clean) }];
  }

  let answer;
  try {
    answer = await lookup(clean, { all: true, verbatim: true });
  } catch {
    fail("DNS_FAILED", "The destination hostname could not be resolved.", 502);
  }
  const addresses = Array.isArray(answer) ? answer : [answer];
  if (!addresses.length) fail("DNS_FAILED", "The destination hostname returned no addresses.", 502);

  const seen = new Set();
  const result = [];
  for (const entry of addresses) {
    const address = cleanHostname(entry?.address ?? entry);
    const family = Number(entry?.family) || isIP(address);
    if (!isPublicIpAddress(address) || ![4, 6].includes(family) || isIP(address) !== family) {
      fail("PRIVATE_DESTINATION", "The destination resolves to a blocked or invalid address.", 403);
    }
    const key = `${family}:${address}`;
    if (!seen.has(key)) {
      seen.add(key);
      result.push({ address, family });
    }
  }
  return result;
}

function pinnedLookup(addresses) {
  return (hostname, options, callback) => {
    if (typeof options === "function") {
      callback = options;
      options = {};
    }
    const all = addresses.map(({ address, family }) => ({ address, family }));
    if (options?.all) callback(null, all);
    else callback(null, all[0].address, all[0].family);
  };
}

export function sanitizeFetchHeaders(headers = {}) {
  const result = {};
  let count = 0;
  let totalBytes = 0;
  let input;
  try {
    input = new Headers(headers || {});
  } catch {
    fail("INVALID_HEADERS", "Request headers are invalid.");
  }
  for (const [name, value] of input.entries()) {
    const key = name.toLowerCase();
    count += 1;
    totalBytes += Buffer.byteLength(name) + Buffer.byteLength(value);
    if (count > 50 || totalBytes > 16_000) fail("INVALID_HEADERS", "Too many or oversized request headers.", 413);
    if (SENSITIVE_HEADERS.has(key) || HOP_BY_HOP_HEADERS.has(key)) continue;
    if (key === "accept-encoding") continue;
    result[key] = value.slice(0, 4_000);
  }
  result["accept-encoding"] = "identity";
  return result;
}

function requestBody(body, maxRequestBytes, method) {
  if (body === undefined || body === null) return null;
  if (["GET", "HEAD"].includes(method)) fail("INVALID_BODY", "GET and HEAD requests cannot include a body.");
  const buffer = Buffer.isBuffer(body) ? body : Buffer.from(typeof body === "string" ? body : JSON.stringify(body), "utf8");
  if (buffer.length > maxRequestBytes) fail("REQUEST_TOO_LARGE", "Request body is too large.", 413);
  return buffer;
}

function responseHeaders(rawHeaders) {
  const headers = new Headers();
  for (const [name, value] of Object.entries(rawHeaders || {})) {
    if (value === undefined) continue;
    for (const item of Array.isArray(value) ? value : [value]) headers.append(name, String(item));
  }
  return headers;
}

function makeResponse({ status, statusText, rawHeaders, body, finalUrl, redirects }) {
  const headers = responseHeaders(rawHeaders);
  const buffer = Buffer.from(body || []);
  return {
    ok: status >= 200 && status < 300,
    status,
    statusText: String(statusText || ""),
    url: finalUrl,
    finalUrl,
    headers,
    body: buffer,
    redirects,
    async text() { return buffer.toString("utf8"); },
    async json() { return JSON.parse(buffer.toString("utf8")); },
    async arrayBuffer() { return buffer.buffer.slice(buffer.byteOffset, buffer.byteOffset + buffer.byteLength); }
  };
}

function networkFailure(error) {
  if (error instanceof PublicFetchError) return error;
  if (error?.code === "FETCH_TIMEOUT" || error?.name === "AbortError") {
    return new PublicFetchError("FETCH_TIMEOUT", "The request timed out.", 504);
  }
  return new PublicFetchError("NETWORK_FAILED", "The public request could not be completed.", 502);
}

async function withinTimeout(promise, timeoutMs) {
  let timer;
  try {
    return await Promise.race([
      promise,
      new Promise((_, reject) => {
        timer = setTimeout(() => reject(new PublicFetchError("FETCH_TIMEOUT", "The request timed out.", 504)), timeoutMs);
      })
    ]);
  } finally {
    if (timer) clearTimeout(timer);
  }
}

async function requestOnce({
  url,
  hostname,
  method,
  headers,
  body,
  timeoutMs,
  maxBytes,
  lookup,
  requestImpl,
  redirects
}) {
  const addresses = await withinTimeout(resolvePublicAddresses(hostname, lookup), timeoutMs);
  const transport = requestImpl || (url.protocol === "https:" ? https.request : http.request);
  const options = {
    protocol: url.protocol,
    hostname,
    port: url.port || undefined,
    path: `${url.pathname}${url.search}`,
    method,
    headers: { ...headers, host: url.host },
    agent: false,
    lookup: pinnedLookup(addresses),
    servername: hostname,
    rejectUnauthorized: true
  };

  return new Promise((resolve, reject) => {
    let settled = false;
    let timer = null;
    let req;
    const finish = (callback, value) => {
      if (settled) return;
      settled = true;
      if (timer) clearTimeout(timer);
      callback(value);
    };
    timer = setTimeout(() => {
      finish(reject, new PublicFetchError("FETCH_TIMEOUT", "The request timed out.", 504));
      req?.destroy();
    }, timeoutMs);
    try {
      req = transport(options, (res) => {
        const chunks = [];
        let size = 0;
        const contentLength = Number(res.headers?.["content-length"]);
        if (Number.isFinite(contentLength) && contentLength > maxBytes) {
          res.resume();
          finish(reject, new PublicFetchError("RESPONSE_TOO_LARGE", "Response exceeds the configured size limit.", 413));
          req?.destroy();
          return;
        }
        const encoding = String(res.headers?.["content-encoding"] || "identity").toLowerCase();
        if (encoding !== "identity") {
          res.resume();
          finish(reject, new PublicFetchError("UNSUPPORTED_ENCODING", "Compressed responses are not accepted by this fetcher.", 415));
          req?.destroy();
          return;
        }
        res.on("data", (chunk) => {
          if (settled) return;
          const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
          size += buffer.length;
          if (size > maxBytes) {
            finish(reject, new PublicFetchError("RESPONSE_TOO_LARGE", "Response exceeds the configured size limit.", 413));
            res.destroy();
            req?.destroy();
            return;
          }
          chunks.push(buffer);
        });
        res.on("end", () => {
          finish(resolve, makeResponse({
            status: Number(res.statusCode || 0),
            statusText: res.statusMessage,
            rawHeaders: res.headers,
            body: Buffer.concat(chunks),
            finalUrl: url.href,
            redirects
          }));
        });
        res.on("error", (error) => finish(reject, networkFailure(error)));
      });
      if (settled) {
        req?.destroy();
        return;
      }
      req.once("error", (error) => finish(reject, networkFailure(error)));
      req.end(body === null ? undefined : body);
    } catch (error) {
      finish(reject, networkFailure(error));
    }
  });
}

function positiveInteger(value, fallback, maximum, name) {
  const number = value === undefined ? fallback : Number(value);
  if (!Number.isInteger(number) || number < 1 || number > maximum) {
    fail("INVALID_FETCH_OPTION", `${name} must be an integer from 1 to ${maximum}.`);
  }
  return number;
}

/**
 * Fetch a public URL with DNS pinning, redirect re-validation, credential
 * stripping, timeouts, and bounded request/response bodies.
 *
 * `lookup` and `requestImpl` are injectable solely for deterministic tests.
 * Production callers should leave both unset.
 */
export async function fetchPublic(rawUrl, options = {}) {
  const timeoutMs = positiveInteger(options.timeoutMs, DEFAULT_FETCH_TIMEOUT_MS, 60_000, "timeoutMs");
  const maxBytes = positiveInteger(options.maxBytes, DEFAULT_FETCH_MAX_BYTES, 20_000_000, "maxBytes");
  const maxRequestBytes = positiveInteger(options.maxRequestBytes, DEFAULT_FETCH_MAX_REQUEST_BYTES, 1_000_000, "maxRequestBytes");
  const maxRedirects = options.maxRedirects === undefined ? DEFAULT_FETCH_MAX_REDIRECTS : Number(options.maxRedirects);
  if (!Number.isInteger(maxRedirects) || maxRedirects < 0 || maxRedirects > 5) {
    fail("INVALID_FETCH_OPTION", "maxRedirects must be an integer from 0 to 5.");
  }
  const lookup = options.lookup || defaultLookup;
  const requestImpl = options.requestImpl || null;
  let { url, hostname } = validatePublicUrl(rawUrl, { requireHttps: options.requireHttps === true });
  let method = String(options.method || "GET").toUpperCase();
  if (!["GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"].includes(method)) {
    fail("INVALID_METHOD", "Request method is not allowed.");
  }
  let body = requestBody(options.body, maxRequestBytes, method);
  const headers = sanitizeFetchHeaders(options.headers);
  let redirects = 0;

  while (true) {
    const response = await requestOnce({
      url, hostname, method, headers, body, timeoutMs, maxBytes, lookup, requestImpl, redirects
    });
    if (![301, 302, 303, 307, 308].includes(response.status)) return response;
    const location = response.headers.get("location");
    if (!location) return response;
    if (redirects >= maxRedirects) fail("TOO_MANY_REDIRECTS", "Too many redirects.", 508);
    let next;
    try {
      next = validatePublicUrl(new URL(location, url).href, { requireHttps: options.requireHttps === true });
    } catch (error) {
      if (error instanceof PublicFetchError) throw error;
      fail("INVALID_REDIRECT", "Redirect destination is invalid.", 502);
    }
    redirects += 1;
    if ((response.status === 303 || ((response.status === 301 || response.status === 302) && method === "POST")) && method !== "HEAD") {
      method = "GET";
      body = null;
    }
    url = next.url;
    hostname = next.hostname;
  }
}
