import test from "node:test";
import assert from "node:assert/strict";
import { createApiHandler } from "../api/index.mjs";
import { webSkills } from "../src/skills/web-skills.mjs";

function invokeRegistration(handler, deviceId, token) {
  return new Promise((resolve, reject) => {
    const req = {
      method: "POST",
      url: "/api/devices/register",
      headers: { "content-type": "application/json", "x-jarvis-token": token },
      body: { deviceId, name: "Test phone", model: "Android" }
    };
    const res = {
      statusCode: 200,
      setHeader() {},
      end(chunk) {
        try {
          resolve({ status: this.statusCode, data: JSON.parse(chunk || "{}") });
        } catch (error) {
          reject(error);
        }
      }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });
}

test("QR generation stays removed from the executable skill catalog", () => {
  assert.equal(webSkills.some((skill) => skill.name === "generate_qr"), false);
});

test("Pair now accepts only the exact downloaded Device ID/token map", async (t) => {
  const deviceId = "android-1234abcd";
  const token = "07".repeat(32);
  const previous = process.env.JARVIS_DEVICE_TOKENS;
  // This is the same compact object shape exported by Android PairingIdentity.
  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ [deviceId]: token });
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

  assert.equal((await invokeRegistration(handler, deviceId, "08".repeat(32))).status, 401);
  assert.equal((await invokeRegistration(handler, "android-deadbeef", token)).status, 401);
  assert.equal(devices.size, 0, "rejected Pair now attempts must not register a device");

  const accepted = await invokeRegistration(handler, deviceId, token);
  assert.equal(accepted.status, 200);
  assert.equal(accepted.data.ok, true);
  assert.equal(accepted.data.device.id, deviceId);
  assert.equal(devices.size, 1);
  assert.equal(JSON.stringify(accepted.data).includes(token), false, "registration must not reflect the token");
});

test("Pair now tolerates pasted map formatting: BOM, smart quotes, wrapped string, whitespace", async (t) => {
  const deviceId = "android-format-test";
  const token = "ab".repeat(32);
  const previous = process.env.JARVIS_DEVICE_TOKENS;
  t.after(() => {
    if (previous === undefined) delete process.env.JARVIS_DEVICE_TOKENS;
    else process.env.JARVIS_DEVICE_TOKENS = previous;
  });
  const store = { mode: "test", async upsertDevice(d) { return d; }, async addLog() {} };
  const handler = createApiHandler(() => store);

  // What a phone/chat clipboard or Vercel secret editor can produce even when the
  // user copied the exact object: a BOM, smart quotes, a wrapping string, newlines.
  const variants = [
    `\uFEFF{"${deviceId}":"${token}"}\n`,
    `  { "${deviceId}" : "${token}" }  `,
    `\u201C${deviceId}\u201D:\u201C${token}\u201D`, // not valid JSON object, must stay rejected
    JSON.stringify(`{"${deviceId}":"${token}"}`),
    `export JARVIS_DEVICE_TOKENS={"${deviceId}":"${token}"}`,
  ];
  for (const variant of [variants[0], variants[1], variants[3], variants[4]]) {
    process.env.JARVIS_DEVICE_TOKENS = variant;
    const accepted = await invokeRegistration(handler, deviceId, token);
    assert.equal(accepted.status, 200, `variant must authenticate: ${JSON.stringify(variant)}`);
    assert.equal(accepted.data.device.id, deviceId);
  }
  process.env.JARVIS_DEVICE_TOKENS = variants[2];
  assert.equal((await invokeRegistration(handler, deviceId, token)).status, 401);
});

test("device auth failures return a secret-free reason code so Pair now can explain the fix", async (t) => {
  const deviceId = "android-code-test";
  const token = "cd".repeat(32);
  const previous = process.env.JARVIS_DEVICE_TOKENS;
  t.after(() => {
    if (previous === undefined) delete process.env.JARVIS_DEVICE_TOKENS;
    else process.env.JARVIS_DEVICE_TOKENS = previous;
  });
  const store = { mode: "test", async upsertDevice(d) { return d; }, async addLog() {} };
  const handler = createApiHandler(() => store);

  process.env.JARVIS_DEVICE_TOKENS = "not-json";
  const invalid = await invokeRegistration(handler, deviceId, token);
  assert.equal(invalid.status, 401);
  assert.equal(invalid.data.code, "DEVICE_TOKENS_INVALID_JSON");

  process.env.JARVIS_DEVICE_TOKENS = "{}";
  assert.equal((await invokeRegistration(handler, deviceId, token)).data.code, "DEVICE_TOKENS_EMPTY");

  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ "android-other": "ef".repeat(32) });
  assert.equal((await invokeRegistration(handler, deviceId, token)).data.code, "TOKEN_NOT_IN_MAP");

  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ [deviceId]: token });
  assert.equal((await invokeRegistration(handler, "android-different", token)).data.code, "DEVICE_ID_MISMATCH");

  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ [deviceId]: token });
  const ok = await invokeRegistration(handler, deviceId, token);
  assert.equal(ok.status, 200);
  assert.equal(JSON.stringify(ok.data).includes(token), false);
  assert.equal("code" in ok.data, false);
});

test("public health reports device pairing configuration without leaking secrets", async (t) => {
  const previous = process.env.JARVIS_DEVICE_TOKENS;
  t.after(() => {
    if (previous === undefined) delete process.env.JARVIS_DEVICE_TOKENS;
    else process.env.JARVIS_DEVICE_TOKENS = previous;
  });
  const handler = createApiHandler(() => ({ mode: "test" }));
  const call = () => new Promise((resolve, reject) => {
    const req = { method: "GET", url: "/api/health", headers: {} };
    const res = {
      statusCode: 200,
      setHeader() {},
      end(chunk) { try { resolve({ status: this.statusCode, data: JSON.parse(chunk) }); } catch (error) { reject(error); } }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });

  process.env.JARVIS_DEVICE_TOKENS = "not-json";
  const broken = await call();
  assert.equal(broken.status, 200);
  assert.equal(broken.data.devicePairing.valid, false);
  assert.equal(broken.data.devicePairing.configured, false);

  const secret = "12".repeat(32);
  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ "android-health": secret });
  const healthy = await call();
  assert.equal(healthy.data.devicePairing.valid, true);
  assert.equal(healthy.data.devicePairing.configured, true);
  assert.equal(healthy.data.devicePairing.deviceCount, 1);
  assert.equal(JSON.stringify(healthy.data).includes(secret), false);
  assert.equal(JSON.stringify(healthy.data).includes("android-health"), false);
});
