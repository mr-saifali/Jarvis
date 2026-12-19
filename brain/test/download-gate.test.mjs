import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import { createApiHandler } from "../api/index.mjs";
import { createDownloadGate } from "../src/download-gate.mjs";

function invokeHandler(handler, { method = "GET", url = "/api/download-apk", headers = {}, body = null } = {}) {
  return new Promise((resolve, reject) => {
    const payload = body === null ? "" : JSON.stringify(body);
    const req = {
      method,
      url,
      headers: { "content-type": "application/json", ...headers },
      socket: { remoteAddress: "192.0.2.10" },
      async *[Symbol.asyncIterator]() {
        if (payload) yield Buffer.from(payload);
      }
    };
    const responseHeaders = {};
    const chunks = [];
    const res = {
      statusCode: 200,
      setHeader(name, value) { responseHeaders[name.toLowerCase()] = value; },
      end(chunk) {
        if (chunk) chunks.push(Buffer.from(chunk));
        const text = Buffer.concat(chunks).toString("utf8");
        let data = null;
        try { data = text ? JSON.parse(text) : null; } catch { data = text; }
        resolve({ status: this.statusCode, headers: responseHeaders, data });
      }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });
}

function fixture(password = "correct horse", now = () => Date.now()) {
  const downloadGate = createDownloadGate({ password, now });
  const handler = createApiHandler(() => ({ mode: "test" }), { downloadGate });
  return { handler, downloadGate };
}

function cookiePair(response) {
  const cookie = response.headers["set-cookie"];
  assert.ok(cookie, "successful verification sets a cookie");
  return cookie.split(";")[0];
}

test("APK download rejects direct access and verifies the password on the server", async () => {
  const { handler } = fixture();
  const direct = await invokeHandler(handler);
  assert.equal(direct.status, 401);
  assert.equal(direct.headers.location, undefined);

  const wrong = await invokeHandler(handler, {
    method: "POST",
    url: "/api/download-access",
    body: { password: "wrong" }
  });
  assert.equal(wrong.status, 401);
  assert.equal(wrong.headers["set-cookie"], undefined);

  const verified = await invokeHandler(handler, {
    method: "POST",
    url: "/api/download-access",
    headers: { "x-forwarded-proto": "https" },
    body: { password: "correct horse" }
  });
  assert.equal(verified.status, 200);
  assert.equal(verified.data.ok, true);
  const setCookie = verified.headers["set-cookie"];
  assert.match(setCookie, /HttpOnly/);
  assert.match(setCookie, /SameSite=Strict/);
  assert.match(setCookie, /Secure/);
  assert.match(setCookie, /Path=\/api\/download-apk/);
  assert.equal(setCookie.includes("correct horse"), false);

  const anonymousSession = await invokeHandler(handler, { url: "/api/download-apk/session" });
  assert.equal(anonymousSession.status, 401);
  const session = await invokeHandler(handler, {
    url: "/api/download-apk/session",
    headers: { cookie: cookiePair(verified) }
  });
  assert.equal(session.status, 200);
  assert.equal(session.data.ok, true);

  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => { throw new Error("offline test"); };
  try {
    const download = await invokeHandler(handler, {
      headers: { cookie: cookiePair(verified) }
    });
    assert.equal(download.status, 302);
    assert.match(download.headers.location, /^https:\/\//);
    assert.equal(download.headers["cache-control"], "private, no-store");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("APK download preflight is not opened to cross-origin websites", async () => {
  const { handler } = fixture();
  const download = await invokeHandler(handler, {
    method: "OPTIONS",
    url: "/api/download-access",
    headers: { origin: "https://unrelated.example" }
  });
  assert.equal(download.status, 204);
  assert.equal(download.headers["access-control-allow-origin"], undefined);
  assert.equal(download.headers["access-control-allow-headers"], "Content-Type");

  const existingApi = await invokeHandler(handler, {
    method: "OPTIONS",
    url: "/api/health",
    headers: { origin: "https://unrelated.example" }
  });
  assert.equal(existingApi.headers["access-control-allow-origin"], "*");
});

test("APK gate rate-limits repeated failures and resets after the window", async () => {
  let now = 1_000_000;
  const { handler } = fixture("correct horse", () => now);
  const attempt = (password) => invokeHandler(handler, {
    method: "POST",
    url: "/api/download-access",
    body: { password }
  });

  for (let index = 0; index < 5; index += 1) {
    assert.equal((await attempt("wrong")).status, 401);
  }
  assert.equal((await attempt("wrong")).status, 429);
  assert.equal((await attempt("correct horse")).status, 429);

  now += 15 * 60 * 1000;
  assert.equal((await attempt("correct horse")).status, 200);
});

test("APK cookie rejects tampering, expiry, and a different client", async () => {
  let now = 1_000_000;
  const { handler, downloadGate } = fixture("correct horse", () => now);
  const verified = await invokeHandler(handler, {
    method: "POST",
    url: "/api/download-access",
    body: { password: "correct horse" }
  });
  const pair = cookiePair(verified);
  const request = (cookie, address = "192.0.2.10") => ({
    headers: { cookie },
    socket: { remoteAddress: address }
  });

  assert.equal(downloadGate.authorize(request(pair)), true);
  assert.equal(downloadGate.authorize(request(`${pair}x`)), false);
  assert.equal(downloadGate.authorize(request(pair, "192.0.2.11")), false);
  now += 12 * 60 * 60 * 1000;
  assert.equal(downloadGate.authorize(request(pair)), false);

  const direct = await invokeHandler(handler, { headers: { cookie: `${pair}x` } });
  assert.equal(direct.status, 401);
});

test("APK gate fails closed when its server password is not configured", async () => {
  const { handler } = fixture("");
  const response = await invokeHandler(handler, {
    method: "POST",
    url: "/api/download-access",
    body: { password: "anything" }
  });
  assert.equal(response.status, 503);
  assert.equal((await invokeHandler(handler)).status, 401);
});

test("public health and landing page do not expose an APK URL or dashboard", async () => {
  const { handler } = fixture();
  const health = await invokeHandler(handler, { url: "/api/health" });
  assert.equal(health.status, 200);
  assert.equal("apkUrl" in health.data, false);

  const html = fs.readFileSync(new URL("../public/index.html", import.meta.url), "utf8");
  assert.equal(html.includes("github.com"), false);
  assert.equal(html.includes("correct horse"), false);
  assert.equal(html.includes("/api/download-access"), true);
  assert.equal(html.includes('method="post" action="/api/download-access"'), true);
  assert.equal(html.includes("/api/state"), false);
  assert.equal(fs.existsSync(new URL("../public/app.js", import.meta.url)), false);
  assert.equal(fs.existsSync(new URL("../public/styles.css", import.meta.url)), false);
});
