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
