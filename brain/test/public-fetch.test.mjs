import test from "node:test";
import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import {
  fetchPublic,
  isPublicIpAddress,
  isSafePublicUrl,
  resolvePublicAddresses,
  sanitizeFetchHeaders,
  PublicFetchError
} from "../src/security/public-fetch.mjs";
import { executeHttpSkill } from "../src/skills/registry.mjs";
import { readWebPage } from "../src/skills/web-skills.mjs";

const PUBLIC_IP = "93.184.216.34";
const publicLookup = async () => [{ address: PUBLIC_IP, family: 4 }];

function fakeTransport(handler) {
  const calls = [];
  const requestImpl = (options, callback) => {
    const req = new EventEmitter();
    req.destroyed = false;
    req.destroy = (error) => {
      req.destroyed = true;
      if (error) queueMicrotask(() => req.emit("error", error));
    };
    req.end = (body) => {
      calls.push({ options, body });
      queueMicrotask(() => handler({ options, callback, req, body, call: calls.at(-1) }));
    };
    return req;
  };
  return { requestImpl, calls };
}

function sendResponse(callback, { status = 200, statusText = "OK", headers = {}, body = "", chunks = null } = {}) {
  const res = new EventEmitter();
  res.statusCode = status;
  res.statusMessage = statusText;
  res.headers = headers;
  res.resume = () => {};
  res.destroy = () => {};
  callback(res);
  for (const chunk of chunks || [Buffer.from(body)]) {
    if (chunk !== null) res.emit("data", Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));
  }
  res.emit("end");
}

function successTransport(body = "hello", extra = {}) {
  return fakeTransport(({ callback }) => sendResponse(callback, { body, ...extra }));
}

async function expectCode(promise, code) {
  await assert.rejects(promise, (error) => {
    assert.ok(error instanceof PublicFetchError);
    assert.equal(error.code, code);
    return true;
  });
}

test("URL and IP preflight blocks local, special-use, encoded, and credential destinations", () => {
  for (const url of [
    "http://127.0.0.1/admin",
    "http://2130706433/admin",
    "http://0x7f000001/admin",
    "http://[::1]/admin",
    "http://[::ffff:127.0.0.1]/admin",
    "http://169.254.169.254/latest/meta-data",
    "http://10.0.0.1/",
    "http://192.168.1.1/",
    "http://localhost:3000/",
    "http://foo.localhost/",
    "http://metadata.google.internal/",
    "file:///etc/passwd",
    "ftp://example.com/file",
    "https://user:pass@example.com/"
  ]) assert.equal(isSafePublicUrl(url), false, url);

  for (const url of ["https://example.com/hook", "https://8.8.8.8/", "https://[2606:4700:4700::1111]/"]) {
    assert.equal(isSafePublicUrl(url), true, url);
  }
  for (const ip of ["0.0.0.0", "100.64.0.1", "172.16.0.1", "192.0.2.1", "198.18.0.1", "224.0.0.1", "255.255.255.255", "::", "::1", "fc00::1", "fe80::1", "ff02::1", "2001:db8::1", "2002::1"]) {
    assert.equal(isPublicIpAddress(ip), false, ip);
  }
  assert.equal(isPublicIpAddress("8.8.8.8"), true);
  assert.equal(isPublicIpAddress("2606:4700:4700::1111"), true);
});

test("DNS resolution fails closed for private, mixed, malformed, and empty answers", async () => {
  await expectCode(resolvePublicAddresses("example.com", async () => [{ address: "127.0.0.1", family: 4 }]), "PRIVATE_DESTINATION");
  await expectCode(resolvePublicAddresses("example.com", async () => [
    { address: PUBLIC_IP, family: 4 },
    { address: "10.0.0.8", family: 4 }
  ]), "PRIVATE_DESTINATION");
  await expectCode(resolvePublicAddresses("example.com", async () => []), "DNS_FAILED");
  await expectCode(resolvePublicAddresses("example.com", async () => { throw new Error("raw dns details"); }), "DNS_FAILED");
  const direct = await resolvePublicAddresses("8.8.8.8", async () => { throw new Error("must not resolve IP literals"); });
  assert.deepEqual(direct, [{ address: "8.8.8.8", family: 4 }]);
});

test("successful request pins validated DNS, strips credentials, and bounds headers", async () => {
  const fake = successTransport('{"ok":true}', { headers: { "content-type": "application/json" } });
  let lookupCalls = 0;
  const response = await fetchPublic("https://example.com/path?q=1", {
    method: "POST",
    body: JSON.stringify({ hello: "world" }),
    headers: {
      Authorization: "Bearer secret",
      Cookie: "session=secret",
      "X-API-Key": "secret",
      "Content-Type": "application/json",
      "X-Test": "yes"
    },
    lookup: async () => { lookupCalls += 1; return [{ address: PUBLIC_IP, family: 4 }]; },
    requestImpl: fake.requestImpl
  });
  assert.equal(response.ok, true);
  assert.equal(response.status, 200);
  assert.equal(await response.text(), '{"ok":true}');
  assert.deepEqual(await response.json(), { ok: true });
  assert.equal(lookupCalls, 1);
  assert.equal(fake.calls.length, 1);
  const { options, body } = fake.calls[0];
  assert.equal(options.hostname, "example.com");
  assert.equal(options.path, "/path?q=1");
  assert.equal(options.headers.authorization, undefined);
  assert.equal(options.headers.cookie, undefined);
  assert.equal(options.headers["x-api-key"], undefined);
  assert.equal(options.headers["x-test"], "yes");
  assert.equal(options.headers["accept-encoding"], "identity");
  assert.equal(options.headers.host, "example.com");
  assert.equal(body.toString(), '{"hello":"world"}');
  const pinned = await new Promise((resolve, reject) => options.lookup("rebind.example", {}, (error, address, family) => error ? reject(error) : resolve({ address, family })));
  assert.deepEqual(pinned, { address: PUBLIC_IP, family: 4 });
  assert.equal(lookupCalls, 1, "connection lookup must not resolve a second, attacker-controlled answer");
});

test("redirects are revalidated and POST redirect semantics drop the body", async () => {
  const blocked = fakeTransport(({ callback }) => sendResponse(callback, {
    status: 302,
    headers: { location: "http://127.0.0.1/admin" }
  }));
  await expectCode(fetchPublic("https://example.com/start", {
    lookup: publicLookup,
    requestImpl: blocked.requestImpl
  }), "PRIVATE_DESTINATION");
  assert.equal(blocked.calls.length, 1);

  const redirected = fakeTransport(({ options, callback, call }) => {
    if (call === redirected.calls[0]) {
      sendResponse(callback, { status: 303, headers: { location: "https://example.net/final" } });
    } else {
      sendResponse(callback, { body: "done" });
    }
  });
  const response = await fetchPublic("https://example.com/start", {
    method: "POST",
    body: "secret-body",
    lookup: publicLookup,
    requestImpl: redirected.requestImpl
  });
  assert.equal(await response.text(), "done");
  assert.equal(response.redirects, 1);
  assert.equal(response.finalUrl, "https://example.net/final");
  assert.equal(redirected.calls[1].options.method, "GET");
  assert.equal(redirected.calls[1].body, undefined);
});

test("redirect limit, response size, compression, and timeout fail closed", async () => {
  const loop = fakeTransport(({ callback }) => sendResponse(callback, {
    status: 302,
    headers: { location: "https://example.com/loop" }
  }));
  await expectCode(fetchPublic("https://example.com/loop", {
    maxRedirects: 1,
    lookup: publicLookup,
    requestImpl: loop.requestImpl
  }), "TOO_MANY_REDIRECTS");

  const large = fakeTransport(({ callback }) => sendResponse(callback, {
    headers: { "content-length": "100" },
    body: "x".repeat(100)
  }));
  await expectCode(fetchPublic("https://example.com/large", {
    maxBytes: 10,
    lookup: publicLookup,
    requestImpl: large.requestImpl
  }), "RESPONSE_TOO_LARGE");

  const streamed = fakeTransport(({ callback }) => sendResponse(callback, {
    chunks: ["123456", "789012"]
  }));
  await expectCode(fetchPublic("https://example.com/stream", {
    maxBytes: 10,
    lookup: publicLookup,
    requestImpl: streamed.requestImpl
  }), "RESPONSE_TOO_LARGE");

  const compressed = fakeTransport(({ callback }) => sendResponse(callback, {
    headers: { "content-encoding": "gzip" },
    body: "compressed"
  }));
  await expectCode(fetchPublic("https://example.com/gzip", {
    lookup: publicLookup,
    requestImpl: compressed.requestImpl
  }), "UNSUPPORTED_ENCODING");

  const hanging = fakeTransport(() => {});
  await expectCode(fetchPublic("https://example.com/slow", {
    timeoutMs: 5,
    lookup: publicLookup,
    requestImpl: hanging.requestImpl
  }), "FETCH_TIMEOUT");

  const dnsHanging = fakeTransport(() => {});
  await expectCode(fetchPublic("https://example.com/dns-slow", {
    timeoutMs: 5,
    lookup: () => new Promise(() => {}),
    requestImpl: dnsHanging.requestImpl
  }), "FETCH_TIMEOUT");
  assert.equal(dnsHanging.calls.length, 0);
});

test("request bodies and methods are bounded before any network request", async () => {
  const fake = successTransport();
  await expectCode(fetchPublic("https://example.com", {
    method: "POST",
    body: "x".repeat(100),
    maxRequestBytes: 10,
    lookup: publicLookup,
    requestImpl: fake.requestImpl
  }), "REQUEST_TOO_LARGE");
  await expectCode(fetchPublic("https://example.com", {
    method: "GET",
    body: "not-allowed",
    lookup: publicLookup,
    requestImpl: fake.requestImpl
  }), "INVALID_BODY");
  await expectCode(fetchPublic("https://example.com", {
    method: "CONNECT",
    lookup: publicLookup,
    requestImpl: fake.requestImpl
  }), "INVALID_METHOD");
  assert.equal(fake.calls.length, 0);
  assert.deepEqual(sanitizeFetchHeaders({ Authorization: "x", Accept: "application/json" }), {
    accept: "application/json",
    "accept-encoding": "identity"
  });
});

test("page reader and webhook use the injectable secure path and sanitize failures", async () => {
  const page = await readWebPage({
    url: "https://example.com",
    maxLength: 100,
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      finalUrl: "https://example.com/final",
      text: async () => "<title>Test</title><script>ignore()</script><p>Hello <b>world</b></p>"
    })
  });
  assert.equal(page.title, "Test");
  assert.equal(page.finalUrl, "https://example.com/final");
  assert.equal(page.content.includes("ignore"), false);
  assert.match(page.content, /Hello world/);

  let called = false;
  const blocked = await executeHttpSkill(
    { url: "http://169.254.169.254/latest" },
    { fetchImpl: async () => { called = true; } }
  );
  assert.equal(blocked.ok, false);
  assert.equal(called, false);

  const failed = await executeHttpSkill(
    { url: "https://example.com" },
    { fetchImpl: async () => { throw new PublicFetchError("NETWORK_FAILED", "safe failure", 502); } }
  );
  assert.deepEqual(failed, { ok: false, error: "safe failure" });
});
