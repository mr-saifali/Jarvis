import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { createApiHandler } from "../api/index.mjs";
import { LocalJsonStore } from "../src/store.mjs";

const TOKEN_A = "11".repeat(32);
const TOKEN_B = "22".repeat(32);

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "marcus-device-api-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const store = new LocalJsonStore(path.join(dir, "state.json"));
  const previous = process.env.JARVIS_DEVICE_TOKENS;
  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({
    "android-a": TOKEN_A,
    "android-b": TOKEN_B
  });
  t.after(() => {
    if (previous === undefined) delete process.env.JARVIS_DEVICE_TOKENS;
    else process.env.JARVIS_DEVICE_TOKENS = previous;
  });
  return store;
}

async function phone(store, id) {
  await store.upsertDevice({
    id,
    name: id,
    type: "android",
    online: true,
    telemetry: { battery: 80, unreadNotifications: 0, alarms: [] }
  });
}

function invoke(handler, { method = "GET", url, token = null, body = null }) {
  return new Promise((resolve, reject) => {
    const req = {
      method,
      url,
      headers: {
        "content-type": "application/json",
        ...(token ? { "x-jarvis-token": token } : {})
      },
      ...(body === null ? {} : { body })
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

test("chat sessions and requested device IDs are bound to the authenticated phone", async (t) => {
  const store = fixture(t);
  await phone(store, "android-a");
  await phone(store, "android-b");
  await store.createSession({ id: "chat-b", device_id: "android-b", title: "B", messages: [] });
  const handler = createApiHandler(() => store);

  const crossSession = await invoke(handler, {
    method: "POST",
    url: "/api/chat/session",
    token: TOKEN_A,
    body: { message: "hello", sessionId: "chat-b", deviceId: "android-a" }
  });
  assert.equal(crossSession.status, 403);
  assert.deepEqual((await store.getSession("chat-b")).messages, []);

  const mismatchedDevice = await invoke(handler, {
    method: "POST",
    url: "/api/chat/session",
    token: TOKEN_A,
    body: { message: "torch on", deviceId: "android-b" }
  });
  assert.equal(mismatchedDevice.status, 401);

  const legacyContextMismatch = await invoke(handler, {
    method: "POST",
    url: "/api/chat",
    token: TOKEN_A,
    body: { prompt: "hello", deviceId: "android-b" }
  });
  assert.equal(legacyContextMismatch.status, 401);
  assert.equal((await store.listCommands()).length, 0);
});

test("briefing requires identity and returns only that phone's real activity", async (t) => {
  const store = fixture(t);
  await phone(store, "android-a");
  await phone(store, "android-b");
  await store.createCommand({
    id: "cmd-a",
    device_id: "android-a",
    prompt: "Drink water",
    summary: "Water reminder",
    status: "queued",
    source: "schedule",
    result_message: "Waiting for this phone",
    created_at: "2026-12-19T08:00:00.000Z"
  });
  await store.createCommand({
    id: "cmd-b",
    device_id: "android-b",
    prompt: "Private B request",
    summary: "Private B activity",
    status: "completed",
    source: "device",
    created_at: "2026-12-19T09:00:00.000Z"
  });
  const handler = createApiHandler(() => store);

  assert.equal((await invoke(handler, { url: "/api/briefing?model=0" })).status, 401);
  const own = await invoke(handler, { url: "/api/briefing?model=0", token: TOKEN_A });
  assert.equal(own.status, 200);
  assert.equal(own.data.device, "android-a");
  assert.equal(own.data.activity.length, 1);
  assert.equal(own.data.activity[0].id, "cmd-a");
  assert.equal(own.data.activity[0].status, "queued");
  assert.equal(JSON.stringify(own.data).includes("Private B activity"), false);

  const cross = await invoke(handler, {
    url: "/api/briefing?model=0&deviceId=android-b",
    token: TOKEN_A
  });
  assert.equal(cross.status, 401);
});

test("automation routes enforce authentication and exact device ownership", async (t) => {
  const store = fixture(t);
  await phone(store, "android-a");
  await phone(store, "android-b");
  const handler = createApiHandler(() => store);

  assert.equal((await invoke(handler, { url: "/api/agent/automations" })).status, 401);
  const created = await invoke(handler, {
    method: "POST",
    url: "/api/agent/automations",
    token: TOKEN_A,
    body: { prompt: "Every day at 08:00 notify me to drink water" }
  });
  assert.equal(created.status, 200);
  const id = created.data.task.id;

  const ownList = await invoke(handler, { url: "/api/agent/automations", token: TOKEN_A });
  const otherList = await invoke(handler, { url: "/api/agent/automations", token: TOKEN_B });
  assert.equal(ownList.data.tasks.length, 1);
  assert.equal(otherList.data.tasks.length, 0);

  const crossToggle = await invoke(handler, {
    method: "POST",
    url: `/api/agent/automations/${encodeURIComponent(id)}/toggle?kind=task`,
    token: TOKEN_B,
    body: { enabled: false }
  });
  assert.equal(crossToggle.status, 404);
  assert.equal((await store.getTask(id)).enabled, true);

  const ownDelete = await invoke(handler, {
    method: "DELETE",
    url: `/api/agent/automations/${encodeURIComponent(id)}?kind=task`,
    token: TOKEN_A
  });
  assert.equal(ownDelete.status, 200);
  assert.equal(ownDelete.data.deleted, true);
});

test("sandbox status and setup errors require device identity and never expose provider keys", async (t) => {
  const store = fixture(t);
  const handler = createApiHandler(() => store, { sandboxEnv: {} });
  assert.equal((await invoke(handler, { url: "/api/sandbox/status" })).status, 401);

  const status = await invoke(handler, { url: "/api/sandbox/status", token: TOKEN_A });
  assert.equal(status.status, 200);
  assert.equal(status.data.status, "setup_required");
  assert.equal(status.data.configured, false);

  const missingConfirmation = await invoke(handler, {
    method: "POST", url: "/api/sandbox/terminal", token: TOKEN_A,
    body: { command: "pwd" }
  });
  assert.equal(missingConfirmation.status, 400);
  assert.equal(missingConfirmation.data.code, "CONFIRMATION_REQUIRED");

  const oversized = await invoke(handler, {
    method: "POST", url: "/api/sandbox/terminal", token: TOKEN_A,
    body: { command: "x".repeat(100_001), confirm: "RUN_SANDBOX" }
  });
  assert.equal(oversized.status, 413);
  assert.equal(oversized.data.code, "BODY_TOO_LARGE");

  const setup = await invoke(handler, {
    method: "POST", url: "/api/sandbox/terminal", token: TOKEN_A,
    body: { command: "pwd", confirm: "RUN_SANDBOX" }
  });
  assert.equal(setup.status, 503);
  assert.equal(setup.data.code, "SANDBOX_SETUP_REQUIRED");

  const crossDevice = await invoke(handler, {
    method: "POST", url: "/api/sandbox/terminal", token: TOKEN_A,
    body: { command: "pwd", confirm: "RUN_SANDBOX", deviceId: "android-b" }
  });
  assert.equal(crossDevice.status, 401);
});

test("configured sandbox route executes only for its authenticated owner with a fake runtime", async (t) => {
  const store = fixture(t);
  const calls = { create: 0, run: 0, destroy: 0, owner: null, env: null };
  const runtime = {
    async create({ session }) {
      calls.create += 1;
      calls.owner = session.owner;
      return { id: "fake-runtime" };
    },
    async run({ env, onStdout }) {
      calls.run += 1;
      calls.env = env;
      await onStdout("/tmp\n");
      return { exitCode: 0, stdout: "", stderr: "" };
    },
    async destroy() { calls.destroy += 1; return true; }
  };
  const handler = createApiHandler(() => store, {
    sandboxEnv: {
      JARVIS_SANDBOX_PROVIDER: "docker",
      JARVIS_DOCKER_ALLOW_SANDBOX: "true",
      JARVIS_DOCKER_SOCKET: "/tmp/private-test.sock",
      PRIVATE_TEST_KEY: "private-test-key"
    },
    sandboxRuntimeFactory: () => runtime,
    sandboxNow: () => 1_000_000
  });

  const status = await invoke(handler, { url: "/api/sandbox/status", token: TOKEN_A });
  assert.equal(status.data.status, "configured_unverified");
  assert.equal(JSON.stringify(status.data).includes("private-test-key"), false);

  const crossDevice = await invoke(handler, {
    method: "POST", url: "/api/sandbox/terminal", token: TOKEN_A,
    body: { command: "pwd", confirm: "RUN_SANDBOX", deviceId: "android-b" }
  });
  assert.equal(crossDevice.status, 401);
  assert.equal(calls.create, 0);

  const own = await invoke(handler, {
    method: "POST", url: "/api/sandbox/terminal", token: TOKEN_A,
    body: { command: "pwd", confirm: "RUN_SANDBOX", deviceId: "android-a" }
  });
  assert.equal(own.status, 200);
  assert.equal(own.data.ok, true);
  assert.equal(own.data.cleanup, "destroyed");
  assert.equal(calls.create, 1);
  assert.equal(calls.run, 1);
  assert.equal(calls.destroy, 1);
  assert.equal(calls.owner, "device:android-a");
  assert.equal(calls.env.PRIVATE_TEST_KEY, undefined);
  assert.equal(JSON.stringify(own.data).includes("private-test-key"), false);
});
