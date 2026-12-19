import test from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import {
  SANDBOX_CONFIRMATION,
  buildTerminalCommand,
  runEphemeralTerminal,
  sandboxProviderStatus,
  validateTerminalRequest
} from "../src/sandbox/terminal.mjs";
import { DockerEphemeralRuntime } from "../src/sandbox/runtime.mjs";

const configuredEnv = Object.freeze({
  JARVIS_SANDBOX_PROVIDER: "docker",
  JARVIS_DOCKER_ALLOW_SANDBOX: "true",
  JARVIS_DOCKER_SOCKET: "/tmp/jarvis-test-docker.sock",
  JARVIS_DOCKER_IMAGE: "debian:bookworm-slim",
  BRAIN_SECRET: "must_not_reach_guest"
});

function request(command = "pwd && ls -la") {
  return { command, timeoutMs: 5_000, confirm: SANDBOX_CONFIRMATION };
}

function fakeRuntime(behavior = {}) {
  const calls = { create: [], run: [], destroy: [] };
  const handle = { id: "runtime-1" };
  return {
    calls,
    handle,
    async create(args) {
      calls.create.push(args);
      if (behavior.createError) throw behavior.createError;
      return handle;
    },
    async run(args) {
      calls.run.push(args);
      if (behavior.emitStdout) await args.onStdout(behavior.emitStdout);
      if (behavior.emitStderr) await args.onStderr(behavior.emitStderr);
      if (behavior.runError) throw behavior.runError;
      return behavior.result || { exitCode: 0, stdout: "/tmp\n", stderr: "" };
    },
    async destroy(args) {
      calls.destroy.push(args);
      if (behavior.destroyError) throw behavior.destroyError;
      return behavior.destroyed ?? true;
    }
  };
}

async function execute(behavior = {}, body = request(), owner = `device:test-${crypto.randomUUID()}`, env = configuredEnv) {
  const runtime = fakeRuntime(behavior);
  const receipt = await runEphemeralTerminal({ body, owner, env, runtime, now: 1_000_000 });
  return { receipt, runtime };
}

test("provider status requires explicit Docker opt-in and never claims live enforcement", () => {
  const conflict = sandboxProviderStatus({
    JARVIS_SANDBOX_PROVIDER: "docker",
    JARVIS_TERMINAL_PROVIDER: "daytona"
  });
  assert.equal(conflict.status, "configuration_error");
  assert.equal(conflict.errorCode, "PROVIDER_CONFIG_CONFLICT");
  assert.equal(conflict.configured, false);
  const missing = sandboxProviderStatus({});
  assert.equal(missing.status, "setup_required");
  assert.equal(missing.configured, false);
  const configured = sandboxProviderStatus(configuredEnv);
  assert.equal(configured.status, "configured_unverified");
  assert.equal(configured.configured, true);
  assert.equal(configured.liveVerified, false);
  assert.equal(configured.network.publicInternetAllowedByPolicy, false);
  assert.equal(configured.network.networkBlockAllConfigured, true);
  assert.equal(configured.network.providerEnforcementVerified, false);
  assert.equal(JSON.stringify(configured).includes("must_not_reach_guest"), false);
  assert.equal(sandboxProviderStatus({ JARVIS_SANDBOX_PROVIDER: "e2b" }).status, "unsupported_provider");
  assert.equal(sandboxProviderStatus({ JARVIS_SANDBOX_PROVIDER: "daytona" }).status, "setup_required");
});

test("terminal input requires explicit confirmation and enforces size/time bounds", () => {
  assert.throws(() => validateTerminalRequest({ command: "pwd" }), /confirmation/i);
  assert.throws(() => validateTerminalRequest({ ...request(), command: "" }), /Enter a terminal command/i);
  assert.throws(() => validateTerminalRequest({ ...request(), command: "x".repeat(20_001) }), /under 20000/i);
  assert.throws(() => validateTerminalRequest({ ...request(), command: "bad\u0000command" }), /NUL/);
  assert.throws(() => validateTerminalRequest({ ...request(), timeoutMs: 999 }), /1000 to 30000/);
  assert.throws(() => validateTerminalRequest({ ...request(), timeoutMs: 30_001 }), /1000 to 30000/);
  assert.throws(() => validateTerminalRequest({ ...request(), timeoutMs: 1.5 }), /integer/);
  assert.deepEqual(validateTerminalRequest(request()), { command: "pwd && ls -la", timeoutMs: 5_000 });
});

test("successful run uses a fresh runtime, clean guest env, bounded command and confirmed cleanup", async () => {
  const { receipt, runtime } = await execute({}, request("printf '%s' \"a'b\""));
  assert.equal(receipt.ok, true);
  assert.equal(receipt.exitCode, 0);
  assert.equal(receipt.cleanup, "destroyed");
  assert.equal(receipt.provider, "docker");
  assert.equal(runtime.calls.create.length, 1);
  assert.equal(runtime.calls.run.length, 1);
  assert.equal(runtime.calls.destroy.length, 1);
  const created = runtime.calls.create[0];
  assert.equal(created.session.owner.startsWith("device:test-"), true);
  assert.match(created.session.id, /^[a-f0-9-]{36}$/);
  assert.equal(created.session.ttlMs <= 75_000, true);
  const run = runtime.calls.run[0];
  assert.equal(run.timeoutMs, 5_000);
  assert.equal(run.env.BRAIN_SECRET, undefined);
  assert.equal(run.env.MARCUS_SANDBOX, "ephemeral");
  assert.match(run.command, /env -i/);
  assert.match(run.command, /head -c 11900/);
  assert.match(run.command, /head -c 3900/);
  assert.match(run.command, /a'"'"'b/);
  assert.equal(JSON.stringify(run).includes("must_not_reach_guest"), false);
});

test("callback output forms receipts and nonzero exit still destroys the runtime", async () => {
  const success = await execute({ emitStdout: "/tmp\n", emitStderr: "warning\n", result: { exitCode: 0 } });
  assert.equal(success.receipt.ok, true);
  assert.equal(success.receipt.stdout, "/tmp\n");
  assert.equal(success.receipt.stderr, "warning\n");
  const error = Object.assign(new Error("raw provider details must not leak"), { exitCode: 7, stdout: "partial", stderr: "failed" });
  const failed = await execute({ runError: error });
  assert.equal(failed.receipt.ok, false);
  assert.equal(failed.receipt.exitCode, 7);
  assert.equal(failed.receipt.stdout, "partial");
  assert.equal(failed.receipt.stderr, "failed");
  assert.equal(failed.receipt.error.includes("raw provider"), false);
  assert.equal(failed.receipt.cleanup, "destroyed");
  assert.equal(failed.runtime.calls.destroy.length, 1);
});

test("provider errors are sanitized and cleanup is attempted only after a handle exists", async () => {
  const created = await execute({ runError: new Error("secret at internal-host") });
  assert.equal(created.receipt.errorKind, "provider");
  assert.equal(created.receipt.error.includes("secret"), false);
  assert.equal(created.receipt.error.includes("internal-host"), false);
  assert.equal(created.receipt.cleanup, "destroyed");
  const createFailure = await execute({ createError: new Error("secret create failure") });
  assert.equal(createFailure.receipt.cleanup, "unconfirmed");
  assert.equal(createFailure.runtime.calls.destroy.length, 0);
  assert.equal(createFailure.receipt.error.includes("secret create"), false);
});

test("unconfirmed cleanup never leaves a success receipt", async () => {
  const { receipt } = await execute({ destroyError: new Error("kill failed") });
  assert.equal(receipt.ok, false);
  assert.equal(receipt.cleanup, "unconfirmed");
  assert.equal(receipt.errorKind, "cleanup");
  assert.match(receipt.error, /cleanup could not be confirmed/i);
});

test("receipt clipping is a final defense against huge runtime results", async () => {
  const { receipt } = await execute({ result: { exitCode: 0, stdout: "x".repeat(30_000), stderr: "y".repeat(10_000) } });
  assert.equal(receipt.stdout.length, 12_000);
  assert.equal(receipt.stderr.length, 4_000);
  assert.match(receipt.stdout, /Output truncated by Marcus/);
  assert.match(receipt.stderr, /Output truncated by Marcus/);
});

test("stream guard and timeout receipts remain distinct", async () => {
  const limited = await execute({ emitStdout: "x".repeat(12_001) });
  assert.equal(limited.receipt.errorKind, "output_limit");
  assert.equal(limited.receipt.cleanup, "destroyed");
  const timeout = await execute({ runError: Object.assign(new Error("raw timeout"), { code: "DOCKER_TIMEOUT" }) });
  assert.equal(timeout.receipt.errorKind, "timeout");
  assert.match(timeout.receipt.error, /timed out/);
  assert.equal(timeout.receipt.error.includes("raw timeout"), false);
});

test("setup, owner and runtime validation fail before provider execution", async () => {
  const runtime = fakeRuntime();
  await assert.rejects(runEphemeralTerminal({ body: request(), owner: "device:setup-test", env: {}, runtime }), (error) => error.code === "SANDBOX_SETUP_REQUIRED");
  await assert.rejects(runEphemeralTerminal({ body: request(), env: configuredEnv, runtime }), (error) => error.status === 401);
  await assert.rejects(runEphemeralTerminal({ body: request(), owner: "not-scoped", env: configuredEnv, runtime }), (error) => error.status === 401);
  await assert.rejects(runEphemeralTerminal({
    body: request(), owner: "device:image-test", runtime,
    env: { ...configuredEnv, JARVIS_DOCKER_IMAGE: "bad image;env" }
  }), (error) => error.code === "SANDBOX_SETUP_REQUIRED");
  await assert.rejects(runEphemeralTerminal({ body: request(), owner: "device:runtime-test", env: configuredEnv, runtime: {} }), (error) => error.code === "INVALID_SANDBOX_CONFIG");
  assert.equal(runtime.calls.create.length, 0);
});

test("per-owner rate backstop is limited and does not block another owner", async () => {
  const owner = `device:rate-${crypto.randomUUID()}`;
  for (let index = 0; index < 3; index += 1) {
    const { receipt } = await execute({}, request(), owner);
    assert.equal(receipt.ok, true);
  }
  const runtime = fakeRuntime();
  await assert.rejects(runEphemeralTerminal({ body: request(), owner, env: configuredEnv, runtime, now: 1_000_000 }), (error) => error.code === "SANDBOX_RATE_LIMITED");
  assert.equal(runtime.calls.create.length, 0);
  const other = await execute({}, request(), `${owner}-other`);
  assert.equal(other.receipt.ok, true);
});

test("local wrapper drains excess output without changing the user exit code", () => {
  const wrapped = buildTerminalCommand("printf 'x%.0s' {1..20000}; printf 'y%.0s' {1..10000} >&2; exit 7");
  const result = spawnSync("/bin/bash", ["--noprofile", "--norc", "-c", wrapped], {
    encoding: "utf8", timeout: 10_000, env: { PATH: process.env.PATH || "/usr/bin:/bin" }
  });
  assert.equal(result.error, undefined);
  assert.equal(result.status, 7, result.stderr);
  assert.equal(result.stdout, `${"x".repeat(11_900)}\n[Output truncated by Marcus]`);
  assert.equal(result.stderr, `${"y".repeat(3_900)}\n[Output truncated by Marcus]`);
});

test("shell quoting wraps the complete command as one guest bash argument", () => {
  const wrapped = buildTerminalCommand("printf '%s\\n' \"$HOME\"; echo 'quoted'");
  assert.match(wrapped, /'"'"'/);
  assert.equal(wrapped.includes("retainOutput"), false);
  assert.equal(wrapped.includes("ulimit"), false);
  assert.match(wrapped, /> >\(head -c 11900/);
});

class FakeDockerEngine {
  constructor() {
    this.calls = [];
    this.deleted = false;
    this.emitted = false;
  }
  async json(method, path, body) {
    this.calls.push({ method, path, body });
    if (path.startsWith("/containers/create")) return { data: { Id: "container-1" } };
    if (path.endsWith("/start")) return { data: null };
    if (path.endsWith("/wait")) {
      while (!this.emitted) await new Promise((resolve) => setImmediate(resolve));
      return { data: { StatusCode: 0 } };
    }
    if (method === "DELETE") { this.deleted = true; return { data: null }; }
    return { data: null };
  }
  async attach(_id, { onData }) {
    const frame = (kind, text) => {
      const payload = Buffer.from(text);
      const header = Buffer.alloc(8);
      header[0] = kind;
      header.writeUInt32BE(payload.length, 4);
      return Buffer.concat([header, payload]);
    };
    queueMicrotask(async () => {
      await onData(frame(1, "hello\n"));
      await onData(frame(2, "warning\n"));
      this.emitted = true;
    });
    return {
      failure: new Promise(() => {}),
      done: Promise.resolve(),
      async close() {}
    };
  }
}

test("Docker one-shot runtime streams demuxed output through the wrapper and deletes the container", async () => {
  const engine = new FakeDockerEngine();
  const runtime = new DockerEphemeralRuntime({ env: configuredEnv, engine });
  const receipt = await runEphemeralTerminal({ body: request("printf hello"), owner: "device:docker-runtime-test", env: configuredEnv, runtime });
  assert.equal(receipt.ok, true, JSON.stringify(receipt));
  assert.equal(receipt.stdout, "hello\n");
  assert.equal(receipt.stderr, "warning\n");
  assert.equal(receipt.cleanup, "destroyed");
  assert.equal(engine.deleted, true);
  const created = engine.calls.find((call) => call.path.startsWith("/containers/create"));
  assert.equal(created.body.HostConfig.NetworkMode, "none");
  assert.equal(created.body.HostConfig.ReadonlyRootfs, true);
  assert.equal(created.body.OpenStdin, false);
  assert.equal(created.body.Tty, false);
});

test("Docker stream failure aborts the pending wait and still destroys the container", async () => {
  let rejectStream;
  let resolveDone;
  let markWaitStarted;
  const waitStarted = new Promise((resolve) => { markWaitStarted = resolve; });
  const failure = new Promise((_, reject) => { rejectStream = reject; });
  const done = new Promise((resolve) => { resolveDone = resolve; });
  let waitSignal = null;
  let abortObserved = false;
  let closed = false;
  let deleted = false;
  const engine = {
    async json(method, requestPath, _body, options = {}) {
      if (requestPath.startsWith("/containers/create")) return { data: { Id: "container-abort" } };
      if (requestPath.endsWith("/start")) return { data: null };
      if (requestPath.endsWith("/wait")) {
        waitSignal = options.signal;
        markWaitStarted();
        return new Promise((resolve, reject) => {
          options.signal.addEventListener("abort", () => {
            abortObserved = true;
            reject(Object.assign(new Error("aborted"), { code: "DOCKER_REQUEST_ABORTED", status: 499 }));
          }, { once: true });
        });
      }
      if (method === "DELETE") { deleted = true; return { data: null }; }
      throw new Error(`Unexpected request ${method} ${requestPath}`);
    },
    async attach() {
      return {
        failure,
        done,
        async close() { closed = true; resolveDone(); }
      };
    }
  };
  const runtime = new DockerEphemeralRuntime({ env: configuredEnv, engine });
  const pending = runEphemeralTerminal({
    body: request("printf hello"), owner: `device:abort-${crypto.randomUUID()}`, env: configuredEnv, runtime
  });
  await waitStarted;
  rejectStream(Object.assign(new Error("raw stream detail"), { code: "DOCKER_STREAM_ERROR" }));
  const receipt = await pending;
  assert.equal(receipt.ok, false);
  assert.equal(receipt.errorKind, "provider");
  assert.equal(receipt.error.includes("raw stream"), false);
  assert.equal(receipt.cleanup, "destroyed");
  assert.equal(abortObserved, true);
  assert.equal(waitSignal.aborted, true);
  assert.equal(closed, true);
  assert.equal(deleted, true);
});

test("Docker wait completion drains a delayed final frame before demux end", async () => {
  let resolveDone;
  const done = new Promise((resolve) => { resolveDone = resolve; });
  let deleted = false;
  const engine = {
    async json(method, requestPath) {
      if (requestPath.startsWith("/containers/create")) return { data: { Id: "container-final" } };
      if (requestPath.endsWith("/start")) return { data: null };
      if (requestPath.endsWith("/wait")) return { data: { StatusCode: 0 } };
      if (method === "DELETE") { deleted = true; return { data: null }; }
      throw new Error(`Unexpected request ${method} ${requestPath}`);
    },
    async attach(_id, { onData }) {
      const timer = setTimeout(async () => {
        const payload = Buffer.from("final-frame\n");
        const header = Buffer.alloc(8);
        header[0] = 1;
        header.writeUInt32BE(payload.length, 4);
        await onData(Buffer.concat([header, payload]));
        resolveDone();
      }, 20);
      return { failure: new Promise(() => {}), done, async close() { clearTimeout(timer); resolveDone(); } };
    }
  };
  const runtime = new DockerEphemeralRuntime({ env: configuredEnv, engine });
  const receipt = await runEphemeralTerminal({
    body: request("printf final"), owner: `device:final-${crypto.randomUUID()}`, env: configuredEnv, runtime
  });
  assert.equal(receipt.ok, true, JSON.stringify(receipt));
  assert.equal(receipt.stdout, "final-frame\n");
  assert.equal(receipt.cleanup, "destroyed");
  assert.equal(deleted, true);
});
