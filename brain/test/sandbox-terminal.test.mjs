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
  assert.deepEqual(validateTerminalRequest(request()), { command: "pwd && ls -la", timeoutMs: 5_000, pipPackages: [], npmPackages: [] });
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


test("package install requests validate registry-only specs and widen the timeout cap", () => {
  const withPip = validateTerminalRequest({ ...request("python3 -c 'import requests; print(requests.get)'"), pipPackages: ["requests", "pandas>=2.0"], timeoutMs: 90_000 });
  assert.deepEqual(withPip.pipPackages, ["requests", "pandas>=2.0"]);
  assert.deepEqual(withPip.npmPackages, []);
  assert.equal(withPip.timeoutMs, 90_000);

  const withNpm = validateTerminalRequest({ ...request(), npmPackages: ["lodash", "@scope/pkg@1.2.3"] });
  assert.deepEqual(withNpm.npmPackages, ["lodash", "@scope/pkg@1.2.3"]);

  // Injection / URL specs are rejected, never shell-quoted into execution.
  assert.throws(() => validateTerminalRequest({ ...request(), pipPackages: ["requests; rm -rf /"] }), /Invalid pip package/);
  assert.throws(() => validateTerminalRequest({ ...request(), pipPackages: ["https://evil.example/pkg.tar.gz"] }), /Invalid pip package/);
  assert.throws(() => validateTerminalRequest({ ...request(), pipPackages: ["../traversal"] }), /Invalid pip package/);
  assert.throws(() => validateTerminalRequest({ ...request(), npmPackages: ["lodash && id"] }), /Invalid npm package/);
  assert.throws(() => validateTerminalRequest({ ...request(), pipPackages: "requests" }), /must be an array/);
  assert.throws(() => validateTerminalRequest({ ...request(), pipPackages: Array.from({ length: 11 }, (_, i) => `pkg${i}`) }), /At most 10 pip packages/);

  // Longer timeouts only when installing; plain runs stay capped at 30s.
  assert.throws(() => validateTerminalRequest({ ...request(), timeoutMs: 60_000 }), /1000 to 30000/);
  assert.throws(() => validateTerminalRequest({ ...request(), pipPackages: ["requests"], timeoutMs: 120_001 }), /1000 to 120000/);
  assert.equal(validateTerminalRequest({ ...request(), pipPackages: ["requests"], timeoutMs: 120_000 }).timeoutMs, 120_000);
});

test("buildTerminalCommand installs into the run-local prefix before the user command", () => {
  const plain = buildTerminalCommand("pwd");
  assert.equal(plain.includes("pip install"), false);
  assert.equal(plain.includes("npm install"), false);

  const wrapped = buildTerminalCommand("python3 -c 'import requests; print(1)'", {
    pipPackages: ["requests"],
    npmPackages: ["lodash"]
  });
  assert.match(wrapped, /pip install --quiet --no-cache-dir --target \/tmp\/marcus-pylib/);
  assert.match(wrapped, /requests/);
  assert.match(wrapped, /PYTHONPATH="\/tmp\/marcus-pylib/);
  assert.match(wrapped, /npm install --prefix \/tmp\/marcus-app --no-audit --no-fund/);
  assert.match(wrapped, /lodash/);
  assert.match(wrapped, /NODE_PATH="\/tmp\/marcus-app\/node_modules/);
  assert.match(wrapped, /exit 86/);
  assert.match(wrapped, /import requests/);
  // Installs run before the user command inside the same inner script.
  assert.ok(wrapped.indexOf("pip install") < wrapped.indexOf("import requests"));
});

test("install runs enable network for create and report it on the receipt; plain runs stay offline", async () => {
  const install = await execute({}, { ...request("echo ok"), pipPackages: ["requests"], timeoutMs: 60_000 });
  assert.equal(install.receipt.ok, true);
  assert.equal(install.runtime.calls.create[0].network, "bridge");
  assert.equal(install.receipt.network, "install_enabled");
  assert.deepEqual(install.receipt.pipPackages, ["requests"]);
  assert.deepEqual(install.receipt.npmPackages, []);

  const plain = await execute({}, request("echo ok"));
  assert.equal(plain.runtime.calls.create[0].network, "none");
  assert.equal(plain.receipt.network, "none");
  assert.deepEqual(plain.receipt.pipPackages, []);
});

test("provider status advertises package_install with install limits", () => {
  const configured = sandboxProviderStatus(configuredEnv);
  assert.ok(configured.capabilities.includes("package_install"));
  assert.equal(configured.limits.maxInstallTimeoutMs, 120_000);
  assert.equal(configured.limits.maxPipPackages, 10);
  assert.equal(configured.limits.maxNpmPackages, 10);
  assert.match(configured.network.installNetwork, /only for runs that request/);
});

test("run_sandbox_command tool carries validated install packages into the action", async () => {
  const { validateToolCall } = await import("../src/agent/tools.mjs");
  const action = validateToolCall("run_sandbox_command", {
    command: "python3 -c 'import requests; print(requests.__version__)'",
    pipPackages: ["requests"],
    timeoutMs: 90_000
  });
  assert.equal(action.type, "run_sandbox_command");
  assert.deepEqual(action.pipPackages, ["requests"]);
  assert.equal(action.timeoutMs, 90_000);
  assert.match(action.label, /install pip:requests/);

  assert.throws(
    () => validateToolCall("run_sandbox_command", { command: "id", pipPackages: ["x; rm -rf /"] }),
    /Invalid pip package/
  );
  const plain = validateToolCall("run_sandbox_command", { command: "pwd" });
  assert.equal(plain.pipPackages, undefined);
  assert.equal(plain.timeoutMs, 20_000);
});
