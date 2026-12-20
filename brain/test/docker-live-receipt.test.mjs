// Live-receipt harness contract tests. These run the real verifier code path
// against a *fake* Docker Engine so CI protects the receipt logic without
// claiming a live daemon was exercised. A real verification receipt can only
// be produced on a host with a real Docker socket + guest image.
import test from "node:test";
import assert from "node:assert/strict";
import { verifyDockerTerminal } from "../scripts/verify-docker-terminal.mjs";

const env = Object.freeze({
  JARVIS_DOCKER_SOCKET: "/tmp/jarvis-fake-docker.sock",
  JARVIS_DOCKER_IMAGE: "debian:bookworm-slim",
  JARVIS_DOCKER_ALLOW_SANDBOX: "true"
});

// Scripted PTY shell: the harness sends whole command lines; this shell
// responds the way a bash PTY inside the declared restrictive container would.
class FakeShell {
  constructor() {
    this.tmp = new Map();
    this.buffer = "";
  }

  handle(data) {
    this.buffer += data;
    let output = "";
    while (this.buffer.includes("\n")) {
      const index = this.buffer.indexOf("\n");
      const line = this.buffer.slice(0, index).replace(/\r/g, "").trim();
      this.buffer = this.buffer.slice(index + 1);
      if (!line) continue;
      output += this.run(line);
    }
    return output;
  }

  run(line) {
    if (line.includes("MARCUS_UID=")) {
      return "MARCUS_UID=65534\r\nMARCUS_USER=nobody\r\nMARCUS_HOSTNAME=deadbeef\r\nMARCUS_ID_DONE=1\r\n";
    }
    if (line.includes("marcus-should-fail")) {
      return "touch: cannot touch '/etc/marcus-should-fail': Read-only file system\r\nMARCUS_WRITE_DONE=1\r\n";
    }
    if (line.includes("/dev/tcp/1.1.1.1/80")) {
      return "bash: connect: Network is unreachable\r\nbash: /dev/tcp/1.1.1.1/80: Network is unreachable\r\nMARCUS_NET_DONE=1\r\n";
    }
    if (line.includes("hello-from-marcus") && line.includes("probe.txt") && line.includes("MARCUS_TMP_DONE")) {
      this.tmp.set("probe.txt", "hello-from-marcus");
      return "hello-from-marcus\r\nMARCUS_TMP_DONE=1\r\n";
    }
    if (line.includes("MARCUS_PERSIST_DONE")) {
      const value = this.tmp.get("probe.txt");
      return value ? `${value}\r\nMARCUS_PERSIST_DONE=1\r\n` : "MARCUS_PERSIST_DONE=1\r\n";
    }
    return "";
  }
}

class FakeLiveDockerEngine {
  constructor() {
    this.containers = new Map();
    this.attachments = new Map();
    this.nextId = 1;
  }

  async json(method, requestPath, body = undefined) {
    const url = new URL(requestPath, "http://docker.invalid");
    if (method === "GET" && url.pathname === "/version") {
      return { status: 200, data: { ApiVersion: "1.41", Version: "24.0.0-fake", Os: "linux", Arch: "amd64" } };
    }
    if (method === "GET" && /^\/images\/.+\/json$/.test(url.pathname)) {
      return { status: 200, data: { Id: "sha256:fakeimage" } };
    }
    if (method === "POST" && url.pathname === "/containers/create") {
      const id = `fakecontainer${this.nextId++}`;
      this.containers.set(id, {
        id,
        config: body,
        running: false,
        shell: new FakeShell()
      });
      return { status: 201, data: { Id: id } };
    }
    const match = url.pathname.match(/^\/containers\/(?!json$)([^/]+)(?:\/(start|json|resize))?$/);
    if (match) {
      const id = decodeURIComponent(match[1]);
      const container = this.containers.get(id);
      if (!container) throw Object.assign(new Error("not found"), { status: 404 });
      if (match[2] === "start") {
        container.running = true;
        return { status: 204, data: null };
      }
      if (match[2] === "json") {
        return {
          status: 200,
          data: {
            Config: { Labels: container.config.Labels, User: container.config.User },
            HostConfig: container.config.HostConfig,
            State: { Running: container.running }
          }
        };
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
      const container = this.containers.get(id);
      if (!container) throw Object.assign(new Error("not found"), { status: 404 });
      this.attachments.delete(id);
      this.containers.delete(id);
      return { status: 204, data: null };
    }
    throw new Error(`Unexpected fake Docker route: ${method} ${requestPath}`);
  }

  async attach(id, { onData }) {
    const container = this.containers.get(id);
    if (!container) throw Object.assign(new Error("not found"), { status: 404 });
    const attachment = {
      id,
      closed: false,
      async write(data) {
        const text = new TextDecoder().decode(data);
        const output = container.shell.handle(text);
        if (output) await onData(new TextEncoder().encode(output));
      },
      async close() { this.closed = true; }
    };
    this.attachments.set(id, attachment);
    return attachment;
  }
}

test("live verifier refuses to claim anything when Docker sandbox opt-in is missing", async () => {
  const receipt = await verifyDockerTerminal({
    env: { ...env, JARVIS_DOCKER_ALLOW_SANDBOX: "false" },
    engine: new FakeLiveDockerEngine()
  });
  assert.equal(receipt.ok, false);
  assert.equal(receipt.liveVerified, false);
  assert.equal(receipt.reason, "sandbox_disabled");
  assert.equal(receipt.summary, undefined);
});

test("live verifier reports daemon_unreachable without inventing a receipt", async () => {
  const unreachable = {
    async json() {
      throw Object.assign(new Error("connect ENOENT"), { code: "ENOENT" });
    }
  };
  const receipt = await verifyDockerTerminal({ env, engine: unreachable });
  assert.equal(receipt.ok, false);
  assert.equal(receipt.liveVerified, false);
  assert.equal(receipt.reason, "daemon_unreachable");
  assert.equal(receipt.checks.some((check) => check.id === "docker_daemon_reachable" && check.ok === false), true);
});

test("live verifier stops at image_missing and does not create a container", async () => {
  const engine = new FakeLiveDockerEngine();
  const originalJson = engine.json.bind(engine);
  engine.json = async (method, requestPath, body) => {
    if (method === "GET" && /^\/images\/.+\/json$/.test(requestPath)) {
      throw Object.assign(new Error("missing"), { status: 404, code: "DOCKER_HTTP_ERROR" });
    }
    return originalJson(method, requestPath, body);
  };
  const receipt = await verifyDockerTerminal({ env, engine });
  assert.equal(receipt.ok, false);
  assert.equal(receipt.reason, "image_missing");
  assert.equal(engine.containers.size, 0);
});

test("live verifier produces a full passing receipt against a compliant engine and cleans up", async () => {
  const engine = new FakeLiveDockerEngine();
  const receipt = await verifyDockerTerminal({ env, engine });
  assert.equal(receipt.ok, true, JSON.stringify(receipt.summary, null, 2));
  assert.equal(receipt.liveVerified, true);
  for (const id of [
    "docker_daemon_reachable",
    "docker_image_present",
    "terminal_session_created",
    "terminal_provider_receipt_valid",
    "container_running",
    "container_non_root_user",
    "container_readonly_rootfs",
    "container_network_none",
    "container_capabilities_dropped",
    "container_no_new_privileges",
    "container_no_host_binds",
    "guest_uid_65534",
    "guest_rootfs_write_denied",
    "guest_network_unreachable",
    "guest_tmp_writable",
    "terminal_ptyless_reconnect_succeeds",
    "guest_files_persist_across_reconnect",
    "terminal_session_destroyed",
    "container_cleanup_confirmed"
  ]) {
    assert.equal(
      receipt.checks.some((check) => check.id === id && check.ok === true),
      true,
      `missing passing check: ${id}`
    );
  }
  // Raw sandbox container IDs must not leak into the portable receipt.
  assert.equal(typeof receipt.session.sandboxIdHash, "string");
  assert.match(receipt.session.sandboxIdHash, /^sha256:[0-9a-f]{16}$/);
  assert.equal(JSON.stringify(receipt).includes("fakecontainer1"), false);
  // Destroy must have deleted the container (no orphan left behind).
  assert.equal(engine.containers.size, 0);
});

test("live verifier fails isolation checks honestly when the engine violates them", async () => {
  const engine = new FakeLiveDockerEngine();
  const originalJson = engine.json.bind(engine);
  engine.json = async (method, requestPath, body) => {
    const response = await originalJson(method, requestPath, body);
    if (method === "GET" && /\/containers\/[^/]+\/json$/.test(requestPath)) {
      // Simulate a host where network-none was NOT actually applied.
      response.data.HostConfig = { ...response.data.HostConfig, NetworkMode: "bridge" };
    }
    return response;
  };
  const receipt = await verifyDockerTerminal({ env, engine });
  assert.equal(receipt.ok, false);
  assert.equal(receipt.liveVerified, false);
  assert.equal(receipt.checks.some((check) => check.id === "container_network_none" && check.ok === false), true);
  assert.equal(receipt.summary.failed.includes("container_network_none"), true);
});
