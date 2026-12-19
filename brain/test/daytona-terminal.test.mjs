import test from "node:test";
import assert from "node:assert/strict";
import { DaytonaTerminalAdapter } from "../src/terminal/daytona-adapter.mjs";
import { DaytonaEphemeralRuntime } from "../src/sandbox/runtime.mjs";
import { runEphemeralTerminal, SANDBOX_CONFIRMATION } from "../src/sandbox/terminal.mjs";

const env = Object.freeze({
  JARVIS_SANDBOX_PROVIDER: "daytona",
  DAYTONA_API_URL: "https://daytona.example.test/api",
  DAYTONA_API_KEY: "daytona-test-secret",
  JARVIS_DAYTONA_IMAGE: "debian:bookworm-slim",
  BRAIN_SECRET: "must-not-reach-guest"
});

function session(extra = {}) {
  return {
    id: "session-1",
    owner: "device:phone-a",
    cols: 80,
    rows: 24,
    ttlMs: 60_000,
    sandboxId: "sandbox-1",
    pid: null,
    processId: "session-1",
    ...extra
  };
}

class FakePty {
  constructor(id, options) {
    this.sessionId = id;
    this.options = options;
    this.sent = [];
    this.resizes = [];
    this.connected = false;
    this.disconnected = false;
  }
  async waitForConnection() { this.connected = true; }
  async sendInput(data) { this.sent.push(Buffer.from(data)); }
  async resize(cols, rows) { this.resizes.push({ cols, rows }); }
  async disconnect() { this.disconnected = true; this.connected = false; }
}

class FakeSandbox {
  constructor(params, id) {
    this.id = id;
    this.labels = { ...params.labels };
    this.networkBlockAll = params.networkBlockAll;
    this.params = params;
    this.ptys = [];
    this.sessionCommands = [];
    const sandbox = this;
    this.process = {
      async createPty(options) {
        const pty = new FakePty(options.id, options);
        sandbox.ptys.push(pty);
        return pty;
      },
      async connectPty(id, options) {
        const pty = new FakePty(id, options);
        sandbox.ptys.push(pty);
        return pty;
      },
      async createSession(id) { sandbox.createdSession = id; },
      async executeSessionCommand(id, request, timeout) {
        sandbox.sessionCommands.push({ id, request, timeout });
        if (sandbox.commandError) throw sandbox.commandError;
        return sandbox.commandResult || { stdout: "out\n", stderr: "err\n", exitCode: 0 };
      }
    };
  }
}

class FakeDaytona {
  static reset() {
    this.client = null;
    this.sequence = 0;
    this.deleteError = null;
  }
  constructor(config) {
    this.config = config;
    this.sandboxes = new Map();
    this.createCalls = [];
    this.deleteCalls = [];
    FakeDaytona.client = this;
  }
  async create(params, options) {
    this.createCalls.push({ params, options });
    const id = `sandbox-${++FakeDaytona.sequence}`;
    const sandbox = new FakeSandbox(params, id);
    this.sandboxes.set(id, sandbox);
    return sandbox;
  }
  async get(id) {
    const sandbox = this.sandboxes.get(id);
    if (!sandbox) throw Object.assign(new Error("missing"), { status: 404 });
    return sandbox;
  }
  async delete(sandbox) {
    this.deleteCalls.push(sandbox.id);
    if (FakeDaytona.deleteError) throw FakeDaytona.deleteError;
    if (!this.sandboxes.delete(sandbox.id)) throw Object.assign(new Error("missing"), { status: 404 });
  }
  async *list({ labels }) {
    for (const sandbox of this.sandboxes.values()) {
      if (Object.entries(labels).every(([key, value]) => sandbox.labels[key] === value)) yield sandbox;
    }
  }
}

function loadSdk() {
  return async () => ({ Daytona: FakeDaytona });
}

function setup(t) {
  FakeDaytona.reset();
  const adapter = new DaytonaTerminalAdapter({ env, loadSdk: loadSdk() });
  t.after(() => adapter.disconnectAll());
  return adapter;
}

test("Daytona status is legacy configuration, never current free/OSS or live proof", async (t) => {
  const adapter = setup(t);
  const status = adapter.status();
  assert.equal(status.status, "configured_unverified_legacy");
  assert.equal(status.maintenance, "legacy_oss_core_archived_current_core_private");
  assert.equal(status.liveVerified, false);
  assert.equal(status.guestEnvironmentIsolationVerified, false);
  assert.equal(JSON.stringify(status).includes("daytona-test-secret"), false);
  assert.equal(new DaytonaTerminalAdapter({ env: {} }).status().configured, false);
  await adapter.preflight();
  assert.equal(FakeDaytona.client.config.otelEnabled, false);
  assert.equal(FakeDaytona.client.config.apiUrl, env.DAYTONA_API_URL);
});

test("mocked Daytona PTY create/input/output/reconnect/resize/disconnect/destroy contract", async (t) => {
  const adapter = setup(t);
  const output = [];
  const created = await adapter.create({ session: session(), onOutput: (text) => output.push(text) });
  assert.deepEqual(created, { sandboxId: "sandbox-1", pid: null, processId: "session-1", provider: "daytona" });
  const client = FakeDaytona.client;
  const params = client.createCalls[0].params;
  assert.equal(params.networkBlockAll, true);
  assert.equal(params.public, false);
  assert.equal(params.ephemeral, false);
  assert.equal(params.autoStopInterval, 6);
  assert.equal(params.autoDeleteInterval, -1);
  assert.equal(params.envVars.BRAIN_SECRET, undefined);
  assert.equal(params.envVars.DAYTONA_API_KEY, undefined);
  assert.deepEqual(params.resources, { cpu: 1, memory: 1, disk: 2 });
  const sandbox = client.sandboxes.get("sandbox-1");
  const pty = sandbox.ptys[0];
  assert.equal(pty.connected, true);
  assert.equal(pty.options.cwd, "/tmp");
  assert.equal(pty.options.envs.BRAIN_SECRET, undefined);

  await adapter.sendInput({ session: session(), data: "echo one\n\u0003" });
  assert.equal(new TextDecoder().decode(pty.sent[0]), "echo one\n\u0003");
  const bytes = new TextEncoder().encode("A🙂B");
  await pty.options.onData(bytes.slice(0, 2));
  await pty.options.onData(bytes.slice(2, 5));
  await pty.options.onData(bytes.slice(5));
  assert.equal(output.join(""), "A🙂B");
  await adapter.resize({ session: session(), cols: 120, rows: 40 });
  assert.deepEqual(pty.resizes[0], { cols: 120, rows: 40 });

  await adapter.disconnectAll();
  assert.equal(pty.disconnected, true);
  assert.equal(client.sandboxes.has("sandbox-1"), true);
  const reconnected = await adapter.connect({ session: session(), force: true, onOutput: () => {} });
  assert.equal(reconnected.processId, "session-1");
  assert.equal(sandbox.ptys.length, 2);
  assert.deepEqual(await adapter.destroy({ session: session() }), { cleanupStatus: "destroyed" });
  assert.equal(client.sandboxes.size, 0);
});

test("Daytona cached transport and cleanup reject cross-owner reuse", async (t) => {
  const adapter = setup(t);
  await adapter.create({ session: session(), onOutput: () => {} });
  const other = session({ owner: "device:phone-b" });
  await assert.rejects(adapter.connect({ session: other, onOutput: () => {} }), (error) => error.code === "PROVIDER_SESSION_MISMATCH");
  await assert.rejects(adapter.sendInput({ session: other, data: "echo no\n" }), (error) => error.code === "PROVIDER_SESSION_MISMATCH");
  await assert.rejects(adapter.destroy({ session: other }), (error) => error.code === "PROVIDER_SESSION_MISMATCH");
  assert.equal(FakeDaytona.client.sandboxes.has("sandbox-1"), true);
  await adapter.disconnectAll();
  await assert.rejects(adapter.destroy({ session: other }), (error) => error.code === "PROVIDER_SESSION_MISMATCH");
  assert.equal(FakeDaytona.client.sandboxes.has("sandbox-1"), true);
});

test("Daytona recovery is exact and ambiguous matches are not auto-cleaned", async (t) => {
  const adapter = setup(t);
  await adapter.create({ session: session(), onOutput: () => {} });
  assert.deepEqual(await adapter.findSessionResources(session()), { status: "unique", sandboxIds: ["sandbox-1"] });
  const client = FakeDaytona.client;
  const duplicate = await client.create(client.createCalls[0].params, { timeout: 60 });
  assert.equal(duplicate.id, "sandbox-2");
  assert.deepEqual(await adapter.findSessionResources(session()), { status: "ambiguous", sandboxIds: ["sandbox-1", "sandbox-2"] });
  assert.equal(client.deleteCalls.length, 0);
});

test("Daytona cleanup errors are sanitized and never reported as success", async (t) => {
  const adapter = setup(t);
  await adapter.create({ session: session(), onOutput: () => {} });
  FakeDaytona.deleteError = new Error("raw secret cleanup detail");
  await assert.rejects(adapter.destroy({ session: session() }), (error) => {
    assert.equal(error.code, "CLEANUP_UNCONFIRMED");
    assert.equal(error.message.includes("raw secret"), false);
    return true;
  });
});

test("Daytona one-shot runtime keeps stdout/stderr distinct and deletes ephemeral sandbox", async () => {
  FakeDaytona.reset();
  const runtime = new DaytonaEphemeralRuntime({ env, loadSdk: loadSdk() });
  const receipt = await runEphemeralTerminal({
    body: { command: "printf hello", timeoutMs: 5_000, confirm: SANDBOX_CONFIRMATION },
    owner: "device:phone-a",
    env,
    runtime
  });
  assert.equal(receipt.ok, true, JSON.stringify(receipt));
  assert.equal(receipt.provider, "daytona");
  assert.equal(receipt.stdout, "out\n");
  assert.equal(receipt.stderr, "err\n");
  assert.equal(receipt.cleanup, "destroyed");
  const client = FakeDaytona.client;
  const params = client.createCalls[0].params;
  assert.equal(params.ephemeral, true);
  assert.equal(params.labels.purpose, "marcus-ephemeral-terminal");
  assert.equal(params.networkBlockAll, true);
  assert.equal(params.autoStopInterval, 1);
  assert.equal(params.autoDeleteInterval, 0);
  const sandbox = client.sandboxes.get("sandbox-1") || null;
  assert.equal(sandbox, null, "deleted sandbox should be absent");
  assert.equal(client.deleteCalls.length, 1);
});
