import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { DockerEngine, DockerStreamDemux } from "../src/sandbox/docker-engine.mjs";
import { DockerTerminalAdapter, dockerContainerConfig } from "../src/terminal/docker-adapter.mjs";
import { createTerminalAdapter } from "../src/terminal/index.mjs";

const env = Object.freeze({
  JARVIS_DOCKER_SOCKET: "/tmp/jarvis-fake-docker.sock",
  JARVIS_DOCKER_IMAGE: "debian:bookworm-slim",
  JARVIS_DOCKER_ALLOW_SANDBOX: "true",
  BRAIN_SECRET: "must-not-reach-guest"
});

function session(extra = {}) {
  return {
    id: "session-1",
    owner: "device:phone-a",
    cols: 80,
    rows: 24,
    ttlMs: 60_000,
    sandboxId: "container-1",
    pid: 1,
    processId: null,
    ...extra
  };
}

class FakeEngine {
  constructor() {
    this.calls = [];
    this.containers = new Map();
    this.attachments = [];
    this.startError = null;
  }

  async json(method, requestPath, body = undefined) {
    this.calls.push({ method, path: requestPath, body });
    const url = new URL(requestPath, "http://docker.invalid");
    if (method === "POST" && url.pathname === "/containers/create") {
      const id = `container-${this.containers.size + 1}`;
      this.containers.set(id, { id, config: body, running: false });
      return { status: 201, data: { Id: id } };
    }
    const match = url.pathname.match(/^\/containers\/(?!json$)([^/]+)(?:\/(start|json|resize))?$/);
    if (match) {
      const id = decodeURIComponent(match[1]);
      const container = this.containers.get(id);
      if (!container) throw Object.assign(new Error("missing"), { status: 404 });
      if (match[2] === "start") {
        if (this.startError) throw this.startError;
        container.running = true;
        return { status: 204, data: null };
      }
      if (match[2] === "json") {
        return { status: 200, data: { Config: { Labels: container.config.Labels }, State: { Running: container.running } } };
      }
      if (match[2] === "resize") return { status: 200, data: null };
    }
    if (method === "GET" && url.pathname === "/containers/json") {
      return {
        status: 200,
        data: [...this.containers.values()].map((container) => ({ Id: container.id, Labels: container.config.Labels }))
      };
    }
    if (method === "DELETE") {
      const id = decodeURIComponent(url.pathname.split("/")[2]);
      if (!this.containers.delete(id)) throw Object.assign(new Error("missing"), { status: 404 });
      return { status: 204, data: null };
    }
    throw new Error(`Unexpected fake Docker route: ${method} ${requestPath}`);
  }

  async attach(id, { logs, onData }) {
    const container = this.containers.get(id);
    assert.ok(container, `missing container ${id}`);
    const attachment = {
      id,
      logs,
      onData,
      writes: [],
      closed: false,
      async write(data) { this.writes.push(Buffer.from(data)); },
      async close() { this.closed = true; }
    };
    this.attachments.push(attachment);
    return attachment;
  }
}

test("provider factory accepts only docker/daytona and Docker status is configuration, not live proof", () => {
  assert.equal(createTerminalAdapter({ env: { ...env, JARVIS_TERMINAL_PROVIDER: "docker" } }).status().provider, "docker");
  assert.equal(createTerminalAdapter({ env: { ...env, JARVIS_TERMINAL_PROVIDER: "daytona", DAYTONA_API_URL: "https://daytona.example/api", DAYTONA_API_KEY: "secret" } }).status().maintenance, "legacy_oss_core_archived_current_core_private");
  assert.throws(() => createTerminalAdapter({ env: { JARVIS_TERMINAL_PROVIDER: "e2b" } }), /docker and daytona/);
  const adapter = new DockerTerminalAdapter({ env, engine: new FakeEngine() });
  const status = adapter.status();
  assert.equal(status.status, "configured_unverified");
  assert.equal(status.liveVerified, false);
  assert.equal(status.networkBlockAllConfigured, true);
  assert.equal(JSON.stringify(status).includes("must-not-reach-guest"), false);
  assert.equal(new DockerTerminalAdapter({ env: { DOCKER_HOST: "tcp://remote.example:2375" } }).status().configured, false);
});

test("Docker container config is non-root, network-none, read-only, resource-bounded and secret-free", () => {
  const config = dockerContainerConfig(session(), { image: "debian:bookworm-slim" });
  assert.deepEqual(config.Entrypoint, ["/bin/bash"]);
  assert.deepEqual(config.Cmd, ["--noprofile", "--norc", "-i"]);
  assert.equal(config.User, "65534:65534");
  assert.equal(config.Tty, true);
  assert.equal(config.OpenStdin, true);
  assert.equal(config.StdinOnce, false);
  assert.equal(config.HostConfig.NetworkMode, "none");
  assert.equal(config.HostConfig.ReadonlyRootfs, true);
  assert.deepEqual(config.HostConfig.CapDrop, ["ALL"]);
  assert.equal(config.HostConfig.Memory > 0, true);
  assert.equal(config.HostConfig.NanoCpus > 0, true);
  assert.equal(config.HostConfig.PidsLimit > 0, true);
  assert.deepEqual(Object.keys(config.HostConfig.Tmpfs), ["/tmp"]);
  assert.equal("Binds" in config.HostConfig, false);
  assert.equal("Mounts" in config.HostConfig, false);
  assert.equal(config.Env.some((entry) => entry.includes("BRAIN_SECRET")), false);
  assert.equal(Object.values(config.Labels).includes(session().owner), false);
});

test("mocked Docker PTY create/input/output/reconnect/resize/disconnect/destroy contract", async () => {
  const engine = new FakeEngine();
  const adapter = new DockerTerminalAdapter({ env, engine });
  const output = [];
  const created = await adapter.create({ session: session(), onOutput: (text) => output.push(text) });
  assert.deepEqual(created, { sandboxId: "container-1", pid: 1, processId: null, provider: "docker" });
  assert.equal(engine.attachments[0].logs, 0);
  assert.equal(adapter.hasConnection("session-1"), true);

  await adapter.sendInput({ session: session(), data: "printf 'one'\n\u0003" });
  assert.equal(new TextDecoder().decode(engine.attachments[0].writes[0]), "printf 'one'\n\u0003");
  const bytes = new TextEncoder().encode("A🙂B");
  await engine.attachments[0].onData(bytes.slice(0, 2));
  await engine.attachments[0].onData(bytes.slice(2, 5));
  await engine.attachments[0].onData(bytes.slice(5));
  assert.equal(output.join(""), "A🙂B");

  await adapter.resize({ session: session(), cols: 120, rows: 40 });
  assert.match(engine.calls.at(-1).path, /resize\?h=40&w=120/);
  await adapter.disconnectAll();
  assert.equal(engine.attachments[0].closed, true);
  assert.equal(engine.containers.has("container-1"), true, "disconnect must not kill the container");
  assert.equal(adapter.hasConnection("session-1"), false);

  const reconnected = await adapter.connect({ session: session(), force: true, onOutput: () => {} });
  assert.equal(reconnected.sandboxId, "container-1");
  assert.equal(engine.attachments[1].logs, 0);
  await adapter.sendInput({ session: session(), data: "echo two\n" });
  assert.equal(new TextDecoder().decode(engine.attachments[1].writes[0]), "echo two\n");
  assert.deepEqual(await adapter.destroy({ session: session() }), { cleanupStatus: "destroyed" });
  assert.equal(engine.containers.size, 0);
});

test("cached connections and cleanup reject cross-owner reuse before provider mutation", async () => {
  const engine = new FakeEngine();
  const adapter = new DockerTerminalAdapter({ env, engine });
  await adapter.create({ session: session(), onOutput: () => {} });
  const other = session({ owner: "device:phone-b" });
  await assert.rejects(adapter.connect({ session: other, onOutput: () => {} }), (error) => error.code === "PROVIDER_SESSION_MISMATCH");
  await assert.rejects(adapter.sendInput({ session: other, data: "echo no\n" }), (error) => error.code === "PROVIDER_SESSION_MISMATCH");
  await assert.rejects(adapter.destroy({ session: other }), (error) => error.code === "PROVIDER_SESSION_MISMATCH");
  assert.equal(engine.containers.has("container-1"), true);
  assert.equal(engine.attachments.length, 1);

  await adapter.disconnectAll();
  await assert.rejects(adapter.destroy({ session: other }), (error) => error.code === "PROVIDER_SESSION_MISMATCH");
  assert.equal(engine.containers.has("container-1"), true);
});

test("Docker creation failure returns an internal cleanup receipt without raw provider details", async () => {
  const engine = new FakeEngine();
  engine.startError = new Error("raw secret and internal host");
  const adapter = new DockerTerminalAdapter({ env, engine });
  await assert.rejects(adapter.create({ session: session(), onOutput: () => {} }), (error) => {
    assert.equal(error.code, "TERMINAL_CREATE_FAILED");
    assert.equal(error.message.includes("raw secret"), false);
    assert.equal(error.providerReceipt.sandboxId, "container-1");
    assert.equal(error.cleanupStatus, "destroyed");
    return true;
  });
  assert.equal(engine.containers.size, 0);
});

test("Docker recovery matches exact labels and marks multiple matches ambiguous", async () => {
  const engine = new FakeEngine();
  const adapter = new DockerTerminalAdapter({ env, engine });
  await adapter.create({ session: session(), onOutput: () => {} });
  assert.deepEqual(await adapter.findSessionResources(session()), { status: "unique", sandboxIds: ["container-1"] });
  const duplicate = dockerContainerConfig(session({ id: "session-1" }), { image: "debian:bookworm-slim" });
  engine.containers.set("container-2", { id: "container-2", config: duplicate, running: true });
  assert.deepEqual(await adapter.findSessionResources(session()), { status: "ambiguous", sandboxIds: ["container-1", "container-2"] });
});

test("Docker Engine Unix-socket request and hijacked attach transport work without Docker CLI", async (t) => {
  const dir = mkdtempSync(path.join(tmpdir(), "jarvis-docker-engine-"));
  const socketPath = path.join(dir, "docker.sock");
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const receivedInput = [];
  let inputReady;
  const inputReceived = new Promise((resolve) => { inputReady = resolve; });
  let upgraded = null;
  const server = http.createServer((req, res) => {
    if (req.url === "/v1.41/_ping") {
      res.writeHead(200, { "Content-Type": "text/plain" });
      res.end("OK");
      return;
    }
    res.writeHead(404).end();
  });
  server.on("upgrade", (req, socket) => {
    upgraded = socket;
    socket.write("HTTP/1.1 101 UPGRADED\r\nConnection: Upgrade\r\nUpgrade: tcp\r\n\r\n");
    socket.on("data", (chunk) => {
      receivedInput.push(Buffer.from(chunk));
      if (Buffer.concat(receivedInput).toString("utf8").includes("echo hello")) inputReady();
    });
    socket.on("end", () => socket.end());
  });
  await new Promise((resolve) => server.listen(socketPath, resolve));
  t.after(() => new Promise((resolve) => {
    upgraded?.destroy();
    server.close(resolve);
  }));

  const engine = new DockerEngine({ socketPath, requestTimeoutMs: 2_000 });
  const ping = await engine.request("GET", "/_ping");
  assert.equal(ping.status, 200);
  assert.equal(ping.text, "OK");
  const output = [];
  let outputReady;
  const receivedOutput = new Promise((resolve) => { outputReady = resolve; });
  const attachment = await engine.attach("container-1", {
    onData: (chunk) => {
      output.push(Buffer.from(chunk).toString("utf8"));
      if (output.join("").includes("hello")) outputReady();
    }
  });
  try {
    await attachment.write("echo hello\n");
    upgraded.write("hello\n");
    await Promise.race([
      Promise.all([receivedOutput, inputReceived]),
      new Promise((_, reject) => setTimeout(() => reject(new Error("Timed out waiting for fake Docker I/O")), 1_000))
    ]);
    assert.equal(Buffer.concat(receivedInput).toString("utf8"), "echo hello\n");
    assert.equal(output.join(""), "hello\n");
  } finally {
    await attachment.close();
    upgraded?.destroy();
  }
});

test("Docker request AbortSignal destroys a pending Unix-socket request", async (t) => {
  const dir = mkdtempSync(path.join(tmpdir(), "jarvis-docker-abort-"));
  const socketPath = path.join(dir, "docker.sock");
  const sockets = new Set();
  const server = http.createServer(() => {
    // Intentionally leave the response pending until the client aborts.
  });
  server.on("connection", (socket) => {
    sockets.add(socket);
    socket.on("close", () => sockets.delete(socket));
  });
  await new Promise((resolve) => server.listen(socketPath, resolve));
  t.after(async () => {
    for (const socket of sockets) socket.destroy();
    await new Promise((resolve) => server.close(resolve));
    rmSync(dir, { recursive: true, force: true });
  });
  const engine = new DockerEngine({ socketPath, requestTimeoutMs: 10_000 });
  const controller = new AbortController();
  const received = new Promise((resolve) => server.once("request", resolve));
  const pending = engine.request("GET", "/hold", { signal: controller.signal });
  await received;
  controller.abort();
  await assert.rejects(pending, (error) => error.code === "DOCKER_REQUEST_ABORTED" && error.status === 499);

  const alreadyAborted = new AbortController();
  alreadyAborted.abort();
  await assert.rejects(
    engine.request("GET", "/never-sent", { signal: alreadyAborted.signal }),
    (error) => error.code === "DOCKER_REQUEST_ABORTED"
  );
});

test("Docker non-TTY demux handles split frames and rejects truncation", async () => {
  const stdout = [];
  const stderr = [];
  const demux = new DockerStreamDemux({ onStdout: async (data) => stdout.push(Buffer.from(data).toString()), onStderr: async (data) => stderr.push(Buffer.from(data).toString()) });
  const frame = (kind, text) => {
    const payload = Buffer.from(text);
    const header = Buffer.alloc(8);
    header[0] = kind;
    header.writeUInt32BE(payload.length, 4);
    return Buffer.concat([header, payload]);
  };
  const bytes = Buffer.concat([frame(1, "out"), frame(2, "err")]);
  for (const byte of bytes) await demux.push(Buffer.from([byte]));
  await demux.end();
  assert.equal(stdout.join(""), "out");
  assert.equal(stderr.join(""), "err");
  const truncated = new DockerStreamDemux({ onStdout: () => {}, onStderr: () => {} });
  await truncated.push(frame(1, "abc").subarray(0, 9));
  await assert.rejects(truncated.end(), /Docker Engine/);
});
