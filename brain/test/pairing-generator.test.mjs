import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";
import { createApiHandler } from "../api/index.mjs";

const generatorUrl = new URL("../../tools/pairing/index.html", import.meta.url);
const html = fs.readFileSync(generatorUrl, "utf8");

function script(id) {
  const match = html.match(new RegExp(`<script id="${id}">([\\s\\S]*?)<\\/script>`));
  assert.ok(match, `inline script ${id} exists`);
  return match[1];
}

function loadCore() {
  const module = { exports: {} };
  vm.runInNewContext(script("pairing-core"), { module, URL, Uint8Array }, { filename: "pairing-core.js" });
  return module.exports;
}

const core = loadCore();
const deviceId = "android-1234abcd";
const token = "07".repeat(32);
const validPayload = `marcus://pair/v1?brain=https%3A%2F%2Fmarcuss.vercel.app&device=${deviceId}&token=${token}`;

test("all delivered generator scripts parse and the file is self-contained", () => {
  for (const id of ["qrcode-generator", "pairing-core", "pairing-app"]) {
    assert.doesNotThrow(() => new vm.Script(script(id), { filename: `${id}.js` }));
  }
  assert.equal(html.includes("/*__QRCODE_GENERATOR__*/"), false);
  assert.equal(/<script[^>]+src\s*=/i.test(html), false);
  assert.equal(/<link[^>]+href\s*=\s*["']https?:/i.test(html), false);
  assert.match(html, /default-src 'none'/);
  assert.match(html, /connect-src 'none'/);
  assert.match(html, /form-action 'none'/);
  for (const prohibited of ["fetch(", "XMLHttpRequest", "sendBeacon", "WebSocket", "localStorage", "sessionStorage", "indexedDB"]) {
    assert.equal(html.includes(prohibited), false, `${prohibited} must not be used by the offline generator`);
  }
  assert.equal(fs.existsSync(new URL("../public/pairing", import.meta.url)), false);
  assert.equal(fs.existsSync(new URL("../public/tools", import.meta.url)), false);
});

test("generator payload and Vercel JSON match the Android pairing contract", () => {
  assert.equal(core.createPayload("https://marcuss.vercel.app/", deviceId, token), validPayload);
  assert.equal(core.createDeviceTokens(deviceId, token), JSON.stringify({ [deviceId]: token }));
  assert.equal(core.normalizeBrainUrl("https://brain.example.com/marcus///"), "https://brain.example.com/marcus");
  assert.equal(core.normalizeDeviceId(`  ${deviceId}  `), deviceId);
});

test("token generation uses all 32 injected cryptographic random bytes", () => {
  let calls = 0;
  const random = {
    getRandomValues(bytes) {
      calls += 1;
      assert.equal(bytes.length, 32);
      bytes.fill(7);
      return bytes;
    }
  };
  assert.equal(core.createToken(random), token);
  assert.equal(calls, 1);
  assert.throws(() => core.createToken(null), /secure token/);
});

test("generator rejects insecure URLs, ambiguous IDs, and malformed tokens", () => {
  const badUrls = [
    "http://marcuss.vercel.app",
    "https://user:password@marcuss.vercel.app",
    "https://marcuss.vercel.app/?next=https://evil.example",
    "https://marcuss.vercel.app/#fragment",
    "https:///missing-host",
    "https://marcuss.vercel.app/%"
  ];
  for (const url of badUrls) assert.throws(() => core.normalizeBrainUrl(url));

  for (const id of ["", "sim-pixel-9", "auto", "__proto__", "constructor", "bad id", "x".repeat(65)]) {
    assert.throws(() => core.normalizeDeviceId(id));
  }
  for (const secret of ["", "1234", "A".repeat(64), "g".repeat(64), "07".repeat(33)]) {
    assert.throws(() => core.validateToken(secret));
  }
});

test("QR library produces a nonempty matrix for the exact pairing payload", () => {
  const module = { exports: {} };
  vm.runInNewContext(script("qrcode-generator"), { module, exports: module.exports }, { filename: "qrcode-generator.js" });
  const qrcode = module.exports;
  const qr = qrcode(0, "M");
  qr.addData(validPayload);
  qr.make();
  assert.ok(qr.getModuleCount() >= 21);
  assert.equal(qr.isDark(0, 0), true);
  assert.equal(qr.isDark(0, qr.getModuleCount() - 1), true);
  assert.match(qr.createSvgTag({ cellSize: 4, margin: 16, scalable: true }), /^<svg/);
});

test("generated Vercel JSON keeps device registration authenticated and ID-bound", async (t) => {
  const previous = process.env.JARVIS_DEVICE_TOKENS;
  process.env.JARVIS_DEVICE_TOKENS = core.createDeviceTokens(deviceId, token);
  t.after(() => {
    if (previous === undefined) delete process.env.JARVIS_DEVICE_TOKENS;
    else process.env.JARVIS_DEVICE_TOKENS = previous;
  });

  const devices = new Map();
  const store = {
    mode: "test",
    async upsertDevice(device) {
      devices.set(device.id, device);
      return device;
    },
    async addLog() {}
  };
  const handler = createApiHandler(() => store);
  const register = (submittedId, submittedToken) => new Promise((resolve, reject) => {
    const req = {
      method: "POST",
      url: "/api/devices/register",
      headers: { "content-type": "application/json", "x-jarvis-token": submittedToken },
      body: { deviceId: submittedId, name: "Test phone", model: "Android" }
    };
    const res = {
      statusCode: 200,
      setHeader() {},
      end(chunk) {
        resolve({ status: this.statusCode, data: JSON.parse(chunk || "{}") });
      }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });

  assert.equal((await register(deviceId, "08".repeat(32))).status, 401);
  assert.equal((await register("android-deadbeef", token)).status, 401);
  const accepted = await register(deviceId, token);
  assert.equal(accepted.status, 200);
  assert.equal(accepted.data.ok, true);
  assert.equal(accepted.data.device.id, deviceId);
  assert.equal(devices.size, 1);
});
